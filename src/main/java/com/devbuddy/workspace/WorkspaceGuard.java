package com.devbuddy.workspace;

import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * Enforces strict path boundaries so agent tools can only inspect or modify
 * files inside the configured workspace root.
 */
@Component
public class WorkspaceGuard {

    /**
     * Resolves a relative or absolute path against {@code workspaceRoot} and verifies
     * it stays inside the workspace root directory.
     */
    public Path resolveSafe(Path workspaceRoot, String requestedPath) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("Workspace root cannot be null.");
        }
        Path normalizedRoot = workspaceRoot.toAbsolutePath().normalize();

        if (requestedPath == null || requestedPath.isBlank() || ".".equals(requestedPath.trim())) {
            return normalizedRoot;
        }

        Path candidate = Path.of(requestedPath.trim());
        Path resolved = candidate.isAbsolute()
                ? candidate.normalize()
                : normalizedRoot.resolve(candidate).normalize();

        if (!resolved.startsWith(normalizedRoot)) {
            throw new SecurityException(
                    "Acesso negado: o caminho '" + requestedPath + "' sai do workspace permitido (" + normalizedRoot + ")."
            );
        }
        return resolved;
    }

    /**
     * Returns a forward-slash relative display path inside the workspace.
     */
    public String relativize(Path workspaceRoot, Path target) {
        Path normalizedRoot = workspaceRoot.toAbsolutePath().normalize();
        Path normalizedTarget = target.toAbsolutePath().normalize();
        if (normalizedRoot.equals(normalizedTarget)) {
            return ".";
        }
        return normalizedRoot.relativize(normalizedTarget).toString().replace('\\', '/');
    }
}
