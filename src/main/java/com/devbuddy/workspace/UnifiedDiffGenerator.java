package com.devbuddy.workspace;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Generates concise unified diff snippets for file edits and writes shown in the UI.
 */
@Component
public class UnifiedDiffGenerator {

    private static final int CONTEXT_LINES = 3;
    private static final int MAX_DIFF_LINES = 250;

    /**
     * Computes a compact unified diff between {@code before} and {@code after} text.
     */
    public String generate(String displayPath, String before, String after) {
        String[] oldLines = splitLines(before);
        String[] newLines = splitLines(after);

        int m = oldLines.length;
        int n = newLines.length;

        // Guard against huge files blowing up LCS memory; fall back to compact summary diff.
        if ((long) m * n > 4_000_000L) {
            return fallbackSummaryDiff(displayPath, oldLines, newLines);
        }

        int[][] lcs = new int[m + 1][n + 1];
        for (int i = m - 1; i >= 0; i--) {
            for (int j = n - 1; j >= 0; j--) {
                if (oldLines[i].equals(newLines[j])) {
                    lcs[i][j] = lcs[i + 1][j + 1] + 1;
                } else {
                    lcs[i][j] = Math.max(lcs[i + 1][j], lcs[i][j + 1]);
                }
            }
        }

        List<DiffLine> diffLines = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < m && j < n) {
            if (oldLines[i].equals(newLines[j])) {
                diffLines.add(new DiffLine(' ', i + 1, j + 1, oldLines[i]));
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                diffLines.add(new DiffLine('-', i + 1, j + 1, oldLines[i]));
                i++;
            } else {
                diffLines.add(new DiffLine('+', i + 1, j + 1, newLines[j]));
                j++;
            }
        }
        while (i < m) {
            diffLines.add(new DiffLine('-', i + 1, j + 1, oldLines[i]));
            i++;
        }
        while (j < n) {
            diffLines.add(new DiffLine('+', i + 1, j + 1, newLines[j]));
            j++;
        }

        boolean hasChanges = diffLines.stream().anyMatch(dl -> dl.op != ' ');
        if (!hasChanges) {
            return "";
        }

        return formatHunks(displayPath, diffLines);
    }

    private String formatHunks(String displayPath, List<DiffLine> diffLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("--- a/").append(displayPath).append("\n");
        sb.append("+++ b/").append(displayPath).append("\n");

        int total = diffLines.size();
        int idx = 0;
        int emitted = 0;

        while (idx < total && emitted < MAX_DIFF_LINES) {
            while (idx < total && diffLines.get(idx).op == ' ') {
                idx++;
            }
            if (idx >= total) {
                break;
            }

            int hunkStart = Math.max(0, idx - CONTEXT_LINES);
            int lastChange = idx;
            int scan = idx;
            while (scan < total) {
                if (diffLines.get(scan).op != ' ') {
                    lastChange = scan;
                } else if (scan - lastChange > CONTEXT_LINES * 2) {
                    break;
                }
                scan++;
            }
            int hunkEnd = Math.min(total - 1, lastChange + CONTEXT_LINES);

            int oldStart = diffLines.get(hunkStart).oldLine;
            int newStart = diffLines.get(hunkStart).newLine;
            int oldCount = 0;
            int newCount = 0;
            for (int k = hunkStart; k <= hunkEnd; k++) {
                char op = diffLines.get(k).op;
                if (op == ' ' || op == '-') {
                    oldCount++;
                }
                if (op == ' ' || op == '+') {
                    newCount++;
                }
            }

            sb.append("@@ -").append(oldStart).append(",").append(oldCount)
                    .append(" +").append(newStart).append(",").append(newCount).append(" @@\n");

            for (int k = hunkStart; k <= hunkEnd; k++) {
                DiffLine dl = diffLines.get(k);
                sb.append(dl.op).append(dl.text).append("\n");
                emitted++;
                if (emitted >= MAX_DIFF_LINES) {
                    sb.append("... (diff truncated)\n");
                    break;
                }
            }
            idx = hunkEnd + 1;
        }

        return sb.toString().trim();
    }

    private String fallbackSummaryDiff(String displayPath, String[] oldLines, String[] newLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("--- a/").append(displayPath).append("\n");
        sb.append("+++ b/").append(displayPath).append("\n");
        sb.append("@@ -1,").append(oldLines.length).append(" +1,").append(newLines.length).append(" @@\n");
        int limit = Math.min(20, newLines.length);
        for (int i = 0; i < limit; i++) {
            sb.append("+").append(newLines[i]).append("\n");
        }
        if (newLines.length > limit) {
            sb.append("... (").append(newLines.length - limit).append(" more lines)\n");
        }
        return sb.toString().trim();
    }

    private String[] splitLines(String text) {
        if (text == null || text.isEmpty()) {
            return new String[0];
        }
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        return Arrays.stream(normalized.split("\n", -1)).toArray(String[]::new);
    }

    private record DiffLine(char op, int oldLine, int newLine, String text) {
    }
}
