package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Provides SSRF-protected web search and bounded HTML-to-text fetching for local LLM agents
 * without requiring paid API keys or extra dependencies.
 */
@Slf4j
@Service
public class WebResearchService {

    private static final int MAX_REDIRECTS = 4;
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final String USER_AGENT =
            "Mozilla/5.0 (compatible; DevBuddy/1.0; +http://localhost:8080)";

    private static final Pattern TITLE_PATTERN =
            Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern STRIP_BLOCKS_PATTERN =
            Pattern.compile("(?is)<(script|style|noscript|svg|nav|footer|iframe|object|embed)[^>]*>.*?</\\1>");
    private static final Pattern COMMENT_PATTERN =
            Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern BLOCK_TAGS_PATTERN =
            Pattern.compile("(?i)<\\s*/?\\s*(p|div|br|li|ul|ol|h[1-6]|tr|td|th|pre|code|section|article|header|blockquote|hr)\\b[^>]*>");
    private static final Pattern ANY_TAG_PATTERN =
            Pattern.compile("(?s)<[^>]+>");
    private static final Pattern NUMERIC_ENTITY_PATTERN =
            Pattern.compile("&#(x?[0-9a-fA-F]+);");

    private static final Pattern DDG_RESULT_LINK_PATTERN =
            Pattern.compile("(?is)<a\\b[^>]*class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>");
    private static final Pattern DDG_SNIPPET_PATTERN =
            Pattern.compile("(?is)<(?:a|div|span)\\b[^>]*class=\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</(?:a|div|span)>");

    private final DevBuddyProperties properties;
    private final HttpClient httpClient;

    public WebResearchService(DevBuddyProperties properties) {
        this.properties = properties;
        int timeoutSeconds = Math.max(3, properties.getWeb().getTimeoutSeconds());
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
    }

    public record SearchHit(String title, String url, String snippet) {
    }

    public record FetchOutcome(
            String finalUrl,
            int statusCode,
            String contentType,
            String title,
            String text,
            boolean truncated
    ) {
    }

    private record RawHttpResult(String finalUrl, int statusCode, String contentType, String body) {
    }

    public List<SearchHit> search(String query, int requestedMaxResults) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Informe o termo de busca ('query').");
        }
        int defaultMax = Math.max(1, properties.getWeb().getMaxSearchResults());
        int maxResults = Math.clamp(requestedMaxResults > 0 ? requestedMaxResults : defaultMax, 1, 10);

        String endpoint = properties.getWeb().getSearchEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            endpoint = "https://html.duckduckgo.com/html/";
        }
        String sep = endpoint.contains("?") ? "&" : "?";
        String searchUrl = endpoint + sep + "q=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);

        RawHttpResult raw = executeGetWithRedirects(searchUrl);
        if (raw.statusCode() < 200 || raw.statusCode() >= 300) {
            throw new IllegalStateException("Busca na web retornou HTTP " + raw.statusCode() + ".");
        }

        return parseSearchResults(raw.body(), maxResults);
    }

    public FetchOutcome fetch(String rawUrl, int requestedMaxChars) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Informe a URL ('url').");
        }
        int configuredMax = Math.max(500, properties.getWeb().getMaxFetchChars());
        int maxChars = requestedMaxChars > 0
                ? Math.clamp(requestedMaxChars, 500, configuredMax)
                : configuredMax;

        RawHttpResult raw = executeGetWithRedirects(rawUrl.trim());
        String contentType = raw.contentType() == null ? "" : raw.contentType().toLowerCase(Locale.ROOT);

        if (isBinaryContentType(contentType)) {
            throw new IllegalArgumentException("Tipo de conteúdo binário não suportado para leitura: " + raw.contentType());
        }

        String title = "";
        String cleanText;
        if (contentType.contains("html") || looksLikeHtml(raw.body())) {
            title = extractTitle(raw.body());
            cleanText = htmlToText(raw.body());
        } else {
            cleanText = normalizeWhitespace(raw.body());
        }

        boolean truncated = cleanText.length() > maxChars;
        if (truncated) {
            cleanText = cleanText.substring(0, maxChars).trim();
        }

        return new FetchOutcome(raw.finalUrl(), raw.statusCode(), raw.contentType(), title, cleanText, truncated);
    }

    private RawHttpResult executeGetWithRedirects(String startUrl) {
        URI currentUri = parseAndValidateUri(startUrl);
        Duration timeout = Duration.ofSeconds(Math.max(3, properties.getWeb().getTimeoutSeconds()));

        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(currentUri)
                    .timeout(timeout)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.5")
                    .header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
                    .GET()
                    .build();

            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Requisição web interrompida.", e);
            } catch (IOException e) {
                throw new IllegalStateException("Erro ao acessar " + currentUri + ": " + e.getMessage(), e);
            }

            int status = response.statusCode();
            if (isRedirectStatus(status)) {
                closeQuietly(response.body());
                String location = response.headers().firstValue("location").orElse("").trim();
                if (location.isEmpty()) {
                    throw new IllegalStateException("Redirecionamento sem cabeçalho Location em " + currentUri);
                }
                if (hop == MAX_REDIRECTS) {
                    throw new IllegalStateException("Número máximo de redirecionamentos excedido ao acessar " + startUrl);
                }
                currentUri = parseAndValidateUri(currentUri.resolve(location).toString());
                continue;
            }

            String contentType = response.headers().firstValue("content-type").orElse("text/plain");
            Charset charset = extractCharset(contentType);
            String body = readBounded(response.body(), charset);
            return new RawHttpResult(currentUri.toString(), status, contentType, body);
        }

        throw new IllegalStateException("Falha ao concluir requisição para " + startUrl);
    }

    private URI parseAndValidateUri(String url) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("URL inválida: '" + url + "'.");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Apenas URLs http/https são permitidas (recebido: '" + scheme + "').");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Host inválido na URL: '" + url + "'.");
        }

        if (!properties.getWeb().isAllowLocalHosts()) {
            String lowerHost = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(lowerHost) || lowerHost.endsWith(".localhost") || lowerHost.endsWith(".local")) {
                throw new IllegalArgumentException("Acesso a hosts locais está bloqueado por segurança: " + host);
            }
            try {
                InetAddress[] addresses = InetAddress.getAllByName(host);
                for (InetAddress addr : addresses) {
                    if (addr.isAnyLocalAddress()
                            || addr.isLoopbackAddress()
                            || addr.isLinkLocalAddress()
                            || addr.isSiteLocalAddress()
                            || addr.isMulticastAddress()) {
                        throw new IllegalArgumentException(
                                "Acesso a endereço de rede local/privado bloqueado por segurança: " + host
                        );
                    }
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Não foi possível resolver o host: " + host);
            }
        }

        return uri;
    }

    List<SearchHit> parseSearchResults(String html, int maxResults) {
        if (html == null || html.isBlank()) {
            return List.of();
        }

        List<SearchHit> hits = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();

        Matcher linkMatcher = DDG_RESULT_LINK_PATTERN.matcher(html);
        List<int[]> linkRanges = new ArrayList<>();
        List<String> rawUrls = new ArrayList<>();
        List<String> rawTitles = new ArrayList<>();

        while (linkMatcher.find()) {
            linkRanges.add(new int[]{linkMatcher.start(), linkMatcher.end()});
            rawUrls.add(linkMatcher.group(1));
            rawTitles.add(linkMatcher.group(2));
        }

        for (int i = 0; i < linkRanges.size() && hits.size() < maxResults; i++) {
            String resolvedUrl = unwrapRedirectUrl(decodeEntities(rawUrls.get(i).trim()));
            String title = normalizeInline(stripAllTags(decodeEntities(rawTitles.get(i))));
            if (resolvedUrl.isBlank() || title.isBlank() || !seenUrls.add(resolvedUrl)) {
                continue;
            }

            int sliceStart = linkRanges.get(i)[1];
            int sliceEnd = (i + 1 < linkRanges.size())
                    ? linkRanges.get(i + 1)[0]
                    : Math.min(html.length(), sliceStart + 2500);
            String window = html.substring(sliceStart, Math.max(sliceStart, sliceEnd));

            String snippet = "";
            Matcher snippetMatcher = DDG_SNIPPET_PATTERN.matcher(window);
            if (snippetMatcher.find()) {
                snippet = normalizeInline(stripAllTags(decodeEntities(snippetMatcher.group(1))));
            }

            hits.add(new SearchHit(title, resolvedUrl, snippet));
        }

        return hits;
    }

    private String unwrapRedirectUrl(String href) {
        if (href == null || href.isBlank()) {
            return "";
        }
        String candidate = href.startsWith("//") ? "https:" + href : href;
        try {
            URI uri = URI.create(candidate);
            String query = uri.getRawQuery();
            if (query != null && query.contains("uddg=")) {
                for (String pair : query.split("&")) {
                    if (pair.startsWith("uddg=")) {
                        String encoded = pair.substring("uddg=".length());
                        return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
                    }
                }
            }
        } catch (Exception ignored) {
            // Keep candidate as-is.
        }
        return candidate;
    }

    static String extractTitle(String html) {
        if (html == null) {
            return "";
        }
        Matcher m = TITLE_PATTERN.matcher(html);
        if (m.find()) {
            return normalizeInline(stripAllTags(decodeEntities(m.group(1))));
        }
        return "";
    }

    static String htmlToText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String cleaned = COMMENT_PATTERN.matcher(html).replaceAll(" ");
        cleaned = STRIP_BLOCKS_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = BLOCK_TAGS_PATTERN.matcher(cleaned).replaceAll("\n");
        cleaned = ANY_TAG_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = decodeEntities(cleaned);
        return normalizeWhitespace(cleaned);
    }

    private static String stripAllTags(String html) {
        if (html == null) {
            return "";
        }
        return ANY_TAG_PATTERN.matcher(html).replaceAll(" ");
    }

    static String decodeEntities(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = input
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&mdash;", "—")
                .replace("&ndash;", "–")
                .replace("&hellip;", "...");

        Matcher m = NUMERIC_ENTITY_PATTERN.matcher(out);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String raw = m.group(1);
            try {
                int codePoint = raw.startsWith("x") || raw.startsWith("X")
                        ? Integer.parseInt(raw.substring(1), 16)
                        : Integer.parseInt(raw, 10);
                if (Character.isValidCodePoint(codePoint)) {
                    m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(codePoint))));
                    continue;
                }
            } catch (NumberFormatException ignored) {
                // Leave original entity untouched.
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String normalizeWhitespace(String text) {
        if (text == null) {
            return "";
        }
        String[] lines = text.replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder();
        int emptyStreak = 0;
        for (String line : lines) {
            String collapsed = line.replaceAll("[ \\t\\f]+", " ").trim();
            if (collapsed.isEmpty()) {
                emptyStreak++;
                if (emptyStreak == 1 && !sb.isEmpty()) {
                    sb.append("\n");
                }
            } else {
                emptyStreak = 0;
                sb.append(collapsed).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private static String normalizeInline(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").trim();
    }

    private static boolean isRedirectStatus(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean isBinaryContentType(String contentType) {
        return contentType.startsWith("image/")
                || contentType.startsWith("audio/")
                || contentType.startsWith("video/")
                || contentType.startsWith("font/")
                || contentType.contains("application/pdf")
                || contentType.contains("application/zip")
                || contentType.contains("application/octet-stream");
    }

    private static boolean looksLikeHtml(String body) {
        if (body == null) {
            return false;
        }
        String head = body.substring(0, Math.min(200, body.length())).toLowerCase(Locale.ROOT);
        return head.contains("<!doctype html") || head.contains("<html") || head.contains("<body");
    }

    private static Charset extractCharset(String contentType) {
        if (contentType != null) {
            String lower = contentType.toLowerCase(Locale.ROOT);
            int idx = lower.indexOf("charset=");
            if (idx >= 0) {
                String name = lower.substring(idx + "charset=".length()).split("[;\\s]")[0].trim()
                        .replace("\"", "");
                try {
                    return Charset.forName(name);
                } catch (Exception ignored) {
                    // Fall back to UTF-8.
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static String readBounded(InputStream is, Charset charset) {
        if (is == null) {
            return "";
        }
        try (is; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int remaining = MAX_RESPONSE_BYTES;
            int read;
            while (remaining > 0 && (read = is.read(buf, 0, Math.min(buf.length, remaining))) != -1) {
                out.write(buf, 0, read);
                remaining -= read;
            }
            return out.toString(charset);
        } catch (IOException e) {
            log.debug("Stream read terminated early: {}", e.getMessage());
            return "";
        }
    }

    private static void closeQuietly(InputStream is) {
        if (is != null) {
            try {
                is.close();
            } catch (IOException ignored) {
                // Best-effort close.
            }
        }
    }
}
