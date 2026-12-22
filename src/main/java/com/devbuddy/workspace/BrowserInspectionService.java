package com.devbuddy.workspace;

import com.devbuddy.config.DevBuddyProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Pure-Java headless Chromium/Edge inspector using the Chrome DevTools Protocol (CDP)
 * to collect console errors, JS exceptions, failed HTTP requests, DOM/layout metrics,
 * and rendered JPEG screenshots for local web apps and workspace HTML files.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BrowserInspectionService {

    private static final DateTimeFormatter FILE_TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);

    private static final int MOBILE_WIDTH = 390;
    private static final int MOBILE_HEIGHT = 844;
    private static final int MAX_LISTED_ERRORS = 12;

    private static final String DOM_AUDIT_JS = """
            (() => {
              const docEl = document.documentElement;
              const body = document.body;
              const vw = window.innerWidth || 0;
              const vh = window.innerHeight || 0;
              const sw = Math.max(docEl ? docEl.scrollWidth : 0, body ? body.scrollWidth : 0);
              const sh = Math.max(docEl ? docEl.scrollHeight : 0, body ? body.scrollHeight : 0);
              const hasHorizontalOverflow = sw > vw + 2;
              const imgs = Array.from(document.querySelectorAll('img'));
              const brokenImages = imgs
                .filter(img => !img.complete || img.naturalWidth === 0)
                .map(img => img.getAttribute('src') || '(sem src)')
                .slice(0, 8);
              const overflowElements = [];
              if (hasHorizontalOverflow) {
                for (const el of Array.from(document.querySelectorAll('body *')).slice(0, 400)) {
                  const r = el.getBoundingClientRect();
                  if (r.width > 0 && r.height > 0 && r.right > vw + 4) {
                    const tag = el.tagName.toLowerCase();
                    const id = el.id ? '#' + el.id : '';
                    const cls = (typeof el.className === 'string' && el.className.trim())
                      ? '.' + el.className.trim().split(/\\s+/).slice(0, 2).join('.')
                      : '';
                    overflowElements.push(tag + id + cls + ' (right=' + Math.round(r.right) + 'px > ' + vw + 'px)');
                    if (overflowElements.length >= 6) break;
                  }
                }
              }
              const headings = Array.from(document.querySelectorAll('h1, h2, h3'))
                .map(h => (h.innerText || '').trim().replace(/\\s+/g, ' '))
                .filter(Boolean)
                .slice(0, 10);
              const buttons = document.querySelectorAll('button, input[type="button"], input[type="submit"], [role="button"]').length;
              const links = document.querySelectorAll('a[href]').length;
              const inputs = document.querySelectorAll('input, textarea, select').length;
              const forms = document.querySelectorAll('form').length;
              const canvases = document.querySelectorAll('canvas').length;
              let visibleCanvases = Array.from(document.querySelectorAll('canvas')).filter(c => {
                const r = c.getBoundingClientRect();
                const s = window.getComputedStyle(c);
                return c.width > 0 && c.height > 0 && r.width > 0 && r.height > 0 && s.display !== 'none' && s.visibility !== 'hidden' && parseFloat(s.opacity || '1') > 0;
              }).length;
              for (const ifr of Array.from(document.querySelectorAll('iframe'))) {
                try {
                  const idoc = ifr.contentDocument;
                  if (!idoc) continue;
                  for (const c of Array.from(idoc.querySelectorAll('canvas'))) {
                    const r = c.getBoundingClientRect();
                    const s = ifr.contentWindow.getComputedStyle(c);
                    if (c.width > 0 && c.height > 0 && r.width > 0 && r.height > 0 && s.display !== 'none' && s.visibility !== 'hidden' && parseFloat(s.opacity || '1') > 0) {
                      visibleCanvases++;
                    }
                  }
                } catch {}
              }
              const visibleInteractive = Array.from(document.querySelectorAll('button, a[href], input, textarea, select, [role="button"]'))
                .filter(el => {
                  const r = el.getBoundingClientRect();
                  const s = window.getComputedStyle(el);
                  return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
                }).length;
              const rawText = body ? (body.innerText || '').trim().replace(/\\n{3,}/g, '\\n\\n') : '';
              const textSample = rawText.length > 1200 ? rawText.slice(0, 1200) + '...' : rawText;
              const layoutIssues = [];
              if (!body || rawText.length === 0 && visibleInteractive === 0) {
                layoutIssues.push('Corpo da página vazio ou sem elementos visíveis.');
              }
              if (hasHorizontalOverflow) {
                layoutIssues.push('Overflow horizontal detectado: scrollWidth=' + sw + 'px > viewport=' + vw + 'px.');
              }
              if (brokenImages.length > 0) {
                layoutIssues.push('Imagens quebradas (' + brokenImages.length + '): ' + brokenImages.join(', '));
              }
              return JSON.stringify({
                title: document.title || '',
                url: location.href,
                readyState: document.readyState,
                viewportWidth: vw,
                viewportHeight: vh,
                scrollWidth: sw,
                scrollHeight: sh,
                hasHorizontalOverflow,
                overflowElements,
                headings,
                counts: { buttons, links, inputs, forms, canvases, visibleCanvases, images: imgs.length, brokenImages: brokenImages.length, visibleInteractive },
                layoutIssues,
                textSample
              });
            })()
            """;

    private static final int MAX_ACTIONS_PER_INSPECTION = 15;

    private final DevBuddyProperties properties;
    private final WorkspaceGuard workspaceGuard;
    private final ObjectMapper objectMapper;

    public record BrowserAction(String type, String selector, String value, int waitMs) {
    }

    public record ActionOutcome(int step, String type, String target, boolean ok, String detail) {
    }

    public record InspectionRequest(
            String url,
            Path workspaceRoot,
            int viewportWidth,
            int viewportHeight,
            boolean includeMobile,
            int waitMs,
            String waitSelector,
            List<BrowserAction> actions
    ) {
        public InspectionRequest(
                String url,
                Path workspaceRoot,
                int viewportWidth,
                int viewportHeight,
                boolean includeMobile,
                int waitMs,
                String waitSelector
        ) {
            this(url, workspaceRoot, viewportWidth, viewportHeight, includeMobile, waitMs, waitSelector, List.of());
        }
    }

    public record ViewportResult(
            String label,
            int width,
            int height,
            JsonNode audit,
            Path screenshotPath,
            String dataUrl
    ) {
    }

    public record InspectionResult(
            boolean success,
            String report,
            List<String> imageDataUrls,
            List<Path> screenshotPaths,
            List<String> consoleErrors,
            List<String> jsExceptions,
            List<String> networkErrors
    ) {
    }

    public Optional<Path> findBrowserExecutable() {
        String configured = properties.getBrowser().getExecutablePath();
        if (configured != null && !configured.isBlank()) {
            Path p = Path.of(configured.trim());
            if (Files.isRegularFile(p)) {
                return Optional.of(p);
            }
            log.warn("Configured browser executable not found: {}", configured);
        }

        List<Path> candidates = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            addIfEnv(candidates, "ProgramFiles", "Google/Chrome/Application/chrome.exe");
            addIfEnv(candidates, "ProgramFiles(x86)", "Google/Chrome/Application/chrome.exe");
            addIfEnv(candidates, "LocalAppData", "Google/Chrome/Application/chrome.exe");
            addIfEnv(candidates, "ProgramFiles(x86)", "Microsoft/Edge/Application/msedge.exe");
            addIfEnv(candidates, "ProgramFiles", "Microsoft/Edge/Application/msedge.exe");
        } else if (os.contains("mac")) {
            candidates.add(Path.of("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"));
            candidates.add(Path.of("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"));
            candidates.add(Path.of("/Applications/Chromium.app/Contents/MacOS/Chromium"));
        } else {
            candidates.add(Path.of("/usr/bin/google-chrome"));
            candidates.add(Path.of("/usr/bin/chromium"));
            candidates.add(Path.of("/usr/bin/chromium-browser"));
            candidates.add(Path.of("/usr/bin/microsoft-edge"));
        }

        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    public URI validateTargetUrl(String rawUrl, Path workspaceRoot) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Parâmetro obrigatório 'url' não informado.");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("URL inválida: " + rawUrl);
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("file".equals(scheme)) {
            Path filePath = Path.of(uri).toAbsolutePath().normalize();
            if (workspaceRoot == null) {
                throw new IllegalArgumentException("Workspace não definido para validar arquivo local.");
            }
            workspaceGuard.resolveSafe(workspaceRoot, filePath.toString());
            if (!Files.exists(filePath)) {
                throw new IllegalArgumentException("Arquivo HTML não encontrado no workspace: " + filePath);
            }
            return filePath.toUri();
        }

        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Esquema não permitido em inspect_web_page: '" + scheme + "'. Use http://localhost, http://127.0.0.1 ou file:// dentro do workspace.");
        }

        String host = uri.getHost();
        if (!isLoopbackHost(host)) {
            throw new IllegalArgumentException("inspect_web_page permite apenas URLs locais (localhost / 127.0.0.1 / ::1) ou file:// dentro do workspace. Host rejeitado: " + host);
        }
        return uri;
    }

    public static boolean isLoopbackHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if ("localhost".equals(normalized) || "127.0.0.1".equals(normalized) || "::1".equals(normalized)) {
            return true;
        }
        try {
            return InetAddress.getByName(normalized).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    public InspectionResult inspect(InspectionRequest request) {
        URI targetUri = validateTargetUrl(request.url(), request.workspaceRoot());
        Path browserExe = findBrowserExecutable().orElseThrow(() ->
                new IllegalStateException("Nenhum navegador Chrome/Edge headless encontrado nesta máquina. Configure devbuddy.browser.executable-path."));

        int defaultW = Math.clamp(properties.getBrowser().getDefaultViewportWidth(), 320, 2560);
        int defaultH = Math.clamp(properties.getBrowser().getDefaultViewportHeight(), 320, 2160);
        int width = request.viewportWidth() > 0 ? Math.clamp(request.viewportWidth(), 320, 2560) : defaultW;
        int height = request.viewportHeight() > 0 ? Math.clamp(request.viewportHeight(), 320, 2160) : defaultH;
        int waitMs = Math.clamp(request.waitMs(), 200, 15000);
        int timeoutSeconds = Math.clamp(properties.getBrowser().getInspectionTimeoutSeconds(), 5, 90);

        Path userDataDir = null;
        Process browserProcess = null;
        CdpSession cdp = null;

        try {
            int port = findFreePort();
            userDataDir = Files.createTempDirectory("devbuddy-cdp-");

            List<String> cmd = List.of(
                    browserExe.toString(),
                    "--headless=new",
                    "--use-gl=angle",
                    "--use-angle=swiftshader-webgl",
                    "--enable-unsafe-swiftshader",
                    "--enable-webgl",
                    "--ignore-gpu-blocklist",
                    "--no-first-run",
                    "--no-default-browser-check",
                    "--disable-extensions",
                    "--disable-background-networking",
                    "--disable-sync",
                    "--mute-audio",
                    "--remote-debugging-port=" + port,
                    "--remote-allow-origins=*",
                    "--user-data-dir=" + userDataDir,
                    "--window-size=" + width + "," + height,
                    "about:blank"
            );

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            browserProcess = pb.start();

            String wsUrl = waitForPageWebSocketUrl(port, Duration.ofSeconds(8));
            cdp = CdpSession.connect(wsUrl, objectMapper, Duration.ofSeconds(timeoutSeconds));

            cdp.send("Page.enable", Map.of());
            cdp.send("Runtime.enable", Map.of());
            cdp.send("Log.enable", Map.of());
            cdp.send("Network.enable", Map.of());
            cdp.send("DOM.enable", Map.of());

            Path screenshotsDir = request.workspaceRoot().toAbsolutePath().normalize()
                    .resolve(".devbuddy").resolve("screenshots");
            Files.createDirectories(screenshotsDir);
            String ts = FILE_TS_FORMAT.format(Instant.now());

            List<ActionOutcome> actionOutcomes = new ArrayList<>();
            List<ViewportResult> viewports = new ArrayList<>();
            ViewportResult desktop = captureViewport(
                    cdp, targetUri.toString(), "desktop", width, height, false,
                    waitMs, request.waitSelector(), timeoutSeconds, screenshotsDir, ts, true,
                    request.actions(), request.workspaceRoot(), actionOutcomes
            );
            viewports.add(desktop);

            if (request.includeMobile()) {
                ViewportResult mobile = captureViewport(
                        cdp, targetUri.toString(), "mobile", MOBILE_WIDTH, MOBILE_HEIGHT, true,
                        Math.min(waitMs, 1500), request.waitSelector(), timeoutSeconds, screenshotsDir, ts, false,
                        List.of(), request.workspaceRoot(), null
                );
                viewports.add(mobile);
            }

            List<String> consoleErrors = List.copyOf(cdp.consoleErrors);
            List<String> jsExceptions = List.copyOf(cdp.jsExceptions);
            List<String> networkErrors = List.copyOf(cdp.networkErrors);
            List<String> dataUrls = viewports.stream().map(ViewportResult::dataUrl).toList();
            List<Path> shotPaths = viewports.stream().map(ViewportResult::screenshotPath).toList();

            String report = buildReport(
                    targetUri.toString(),
                    cdp.mainDocumentStatus.get(),
                    viewports,
                    actionOutcomes,
                    consoleErrors,
                    cdp.consoleWarnings,
                    cdp.consoleLogs,
                    jsExceptions,
                    networkErrors,
                    cdp.networkResources
            );

            return new InspectionResult(
                    true,
                    report,
                    dataUrls,
                    shotPaths,
                    consoleErrors,
                    jsExceptions,
                    networkErrors
            );
        } catch (Exception e) {
            throw new IllegalStateException("Falha ao inspecionar página via navegador headless: " + e.getMessage(), e);
        } finally {
            if (cdp != null) {
                cdp.close();
            }
            if (browserProcess != null) {
                BackgroundProcessManager.destroyTree(browserProcess);
                try {
                    browserProcess.waitFor(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (userDataDir != null) {
                deleteDirectoryQuietly(userDataDir);
            }
        }
    }

    private ViewportResult captureViewport(
            CdpSession cdp,
            String url,
            String label,
            int width,
            int height,
            boolean isMobile,
            int waitMs,
            String waitSelector,
            int timeoutSeconds,
            Path screenshotsDir,
            String timestamp,
            boolean navigate,
            List<BrowserAction> actions,
            Path workspaceRoot,
            List<ActionOutcome> actionOutcomesOut
    ) throws Exception {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("width", width);
        metrics.put("height", height);
        metrics.put("deviceScaleFactor", 1);
        metrics.put("mobile", isMobile);
        cdp.send("Emulation.setDeviceMetricsOverride", metrics);

        CompletableFuture<Void> loadFuture = cdp.resetLoadFuture();
        if (navigate) {
            cdp.send("Page.navigate", Map.of("url", url));
        } else {
            cdp.send("Page.reload", Map.of("ignoreCache", false));
        }

        try {
            loadFuture.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // Still capture DOM and screenshot if loadEventFired is slow (e.g., open SSE/font).
        }

        if (waitSelector != null && !waitSelector.isBlank()) {
            waitForSelector(cdp, waitSelector.trim(), 5000);
        }
        Thread.sleep(waitMs);

        if (actions != null && !actions.isEmpty() && actionOutcomesOut != null) {
            executeActions(cdp, actions, workspaceRoot, actionOutcomesOut);
        }

        JsonNode evalResult = cdp.send("Runtime.evaluate", Map.of(
                "expression", DOM_AUDIT_JS,
                "returnByValue", true
        ));
        String auditJson = evalResult.path("result").path("value").asString("{}");
        JsonNode auditNode = objectMapper.readTree(auditJson);

        JsonNode shotResult = cdp.send("Page.captureScreenshot", Map.of(
                "format", "jpeg",
                "quality", 82,
                "fromSurface", true
        ));
        String base64 = shotResult.path("data").asString("");
        if (base64.isBlank()) {
            throw new IllegalStateException("Navegador não retornou dados de screenshot para " + label + ".");
        }
        byte[] bytes = Base64.getDecoder().decode(base64);
        Path shotPath = screenshotsDir.resolve(timestamp + "-" + label + ".jpg");
        Files.write(shotPath, bytes);
        String dataUrl = "data:image/jpeg;base64," + base64;

        return new ViewportResult(label, width, height, auditNode, shotPath, dataUrl);
    }

    private void waitForSelector(CdpSession cdp, String selector, long maxWaitMs) {
        awaitSelectorFound(cdp, selector, maxWaitMs);
    }

    private boolean awaitSelectorFound(CdpSession cdp, String selector, long maxWaitMs) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        String escaped;
        try {
            escaped = objectMapper.writeValueAsString(selector);
        } catch (Exception e) {
            return false;
        }
        String js = "Boolean(document.querySelector(" + escaped + "))";
        while (System.currentTimeMillis() < deadline) {
            try {
                JsonNode res = cdp.send("Runtime.evaluate", Map.of("expression", js, "returnByValue", true));
                if (res.path("result").path("value").asBoolean(false)) {
                    return true;
                }
                Thread.sleep(200);
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }

    private void executeActions(
            CdpSession cdp,
            List<BrowserAction> actions,
            Path workspaceRoot,
            List<ActionOutcome> outcomes
    ) {
        int limit = Math.min(actions.size(), MAX_ACTIONS_PER_INSPECTION);
        for (int i = 0; i < limit; i++) {
            BrowserAction action = actions.get(i);
            int step = i + 1;
            String type = action.type() == null ? "" : action.type().trim().toLowerCase(Locale.ROOT);
            String selector = action.selector() == null ? "" : action.selector().trim();
            String value = action.value() == null ? "" : action.value();
            String target = !selector.isEmpty() ? selector : value;
            boolean shouldSettle = true;

            try {
                switch (type) {
                    case "click" -> outcomes.add(runJsAction(cdp, step, type, selector, """
                            (() => {
                              const el = document.querySelector(%s);
                              if (!el) return { ok: false, detail: 'Elemento não encontrado' };
                              el.scrollIntoView({ block: 'center', behavior: 'instant' });
                              el.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }));
                              el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
                              el.click();
                              el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
                              el.dispatchEvent(new PointerEvent('pointerup', { bubbles: true }));
                              return { ok: true, detail: 'Clique executado em ' + el.tagName.toLowerCase() };
                            })()
                            """.formatted(toJsString(selector))));
                    case "type" -> outcomes.add(runJsAction(cdp, step, type, selector, """
                            (() => {
                              const el = document.querySelector(%s);
                              if (!el) return { ok: false, detail: 'Elemento não encontrado' };
                              el.focus();
                              const val = %s;
                              const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                              const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                              if (setter) setter.call(el, val); else el.value = val;
                              el.dispatchEvent(new Event('input', { bubbles: true }));
                              el.dispatchEvent(new Event('change', { bubbles: true }));
                              return { ok: true, detail: 'Texto preenchido (' + val.length + ' chars)' };
                            })()
                            """.formatted(toJsString(selector), toJsString(value))));
                    case "select" -> outcomes.add(runJsAction(cdp, step, type, selector, """
                            (() => {
                              const el = document.querySelector(%s);
                              if (!el) return { ok: false, detail: 'Select não encontrado' };
                              el.value = %s;
                              el.dispatchEvent(new Event('change', { bubbles: true }));
                              return { ok: true, detail: 'Valor selecionado: ' + el.value };
                            })()
                            """.formatted(toJsString(selector), toJsString(value))));
                    case "upload_file" -> outcomes.add(runUploadFileAction(cdp, step, selector, value, workspaceRoot));
                    case "press_key" -> outcomes.add(runJsAction(cdp, step, type, target, """
                            (() => {
                              const key = %s;
                              const target = document.activeElement || window;
                              target.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
                              target.dispatchEvent(new KeyboardEvent('keyup', { key, bubbles: true, cancelable: true }));
                              return { ok: true, detail: 'Tecla enviada: ' + key };
                            })()
                            """.formatted(toJsString(value))));
                    case "wait_ms" -> {
                        shouldSettle = false;
                        int ms = Math.clamp(action.waitMs() > 0 ? action.waitMs() : parseIntOrDefault(value, 500), 50, 15000);
                        Thread.sleep(ms);
                        outcomes.add(new ActionOutcome(step, type, ms + "ms", true, "Aguardado " + ms + "ms"));
                    }
                    case "wait_selector" -> {
                        shouldSettle = false;
                        int maxMs = Math.clamp(action.waitMs() > 0 ? action.waitMs() : 5000, 200, 15000);
                        boolean found = awaitSelectorFound(cdp, selector, maxMs);
                        outcomes.add(new ActionOutcome(step, type, selector, found,
                                found ? "Seletor encontrado" : "Timeout aguardando seletor (" + maxMs + "ms)"));
                    }
                    case "assert_text" -> {
                        shouldSettle = false;
                        String targetSelector = selector.isEmpty() ? "body" : selector;
                        outcomes.add(runJsAction(cdp, step, type, targetSelector, """
                                (() => {
                                  const el = document.querySelector(%s);
                                  if (!el) return { ok: false, detail: 'Elemento não encontrado' };
                                  const expected = %s;
                                  const actual = (el.innerText || el.textContent || '');
                                  const found = actual.toLowerCase().includes(expected.toLowerCase());
                                  return { ok: found, detail: found ? 'Texto encontrado: ' + expected : 'Texto não encontrado: ' + expected };
                                })()
                                """.formatted(toJsString(targetSelector), toJsString(value))));
                    }
                    case "eval_js" -> {
                        shouldSettle = false;
                        outcomes.add(runEvalJsAction(cdp, step, value.isBlank() ? selector : value));
                    }
                    case "check_canvas" -> {
                        shouldSettle = false;
                        String canvasSelector = selector.isEmpty() ? "canvas" : selector;
                        outcomes.add(runCheckCanvasAction(cdp, step, canvasSelector, value, action.waitMs()));
                    }
                    default -> {
                        shouldSettle = false;
                        outcomes.add(new ActionOutcome(step, type, target, false, "Tipo de ação inválido: " + type));
                    }
                }

                if (shouldSettle) {
                    int settleMs = Math.clamp(action.waitMs() > 0 ? action.waitMs() : 250, 50, 3000);
                    Thread.sleep(settleMs);
                }
            } catch (Exception e) {
                outcomes.add(new ActionOutcome(step, type, target, false, "Erro: " + e.getMessage()));
            }
        }
    }

    private ActionOutcome runEvalJsAction(CdpSession cdp, int step, String expression) throws Exception {
        if (expression == null || expression.isBlank()) {
            return new ActionOutcome(step, "eval_js", "", false, "Expressão JS não informada em 'value'.");
        }
        String wrapped = """
                (async () => {
                  try {
                    const result = await (%s);
                    if (result === undefined) return { ok: true, detail: 'undefined' };
                    if (typeof result === 'string') return { ok: true, detail: result };
                    return { ok: true, detail: JSON.stringify(result) };
                  } catch (e) {
                    return { ok: false, detail: (e && e.message) ? e.message : String(e) };
                  }
                })()
                """.formatted(expression);
        JsonNode eval = cdp.send("Runtime.evaluate", Map.of(
                "expression", wrapped,
                "awaitPromise", true,
                "returnByValue", true
        ));
        if (eval.has("exceptionDetails")) {
            String err = eval.path("exceptionDetails").path("text").asString("JS error");
            return new ActionOutcome(step, "eval_js", truncateForDetail(expression, 80), false, err);
        }
        JsonNode val = eval.path("result").path("value");
        boolean ok = val.path("ok").asBoolean(false);
        String detail = truncateForDetail(val.path("detail").asString(ok ? "OK" : "Falhou"), 1500);
        return new ActionOutcome(step, "eval_js", truncateForDetail(expression, 80), ok, detail);
    }

    private ActionOutcome runCheckCanvasAction(
            CdpSession cdp,
            int step,
            String selector,
            String value,
            int waitMs
    ) throws Exception {
        boolean explicitSelector = selector != null && !selector.isBlank() && !"canvas".equalsIgnoreCase(selector.trim());
        String locatorJs = """
                (() => {
                  const explicit = %s;
                  const targetSel = %s;
                  const all = [];
                  const collectFrom = (doc, win, offsetX, offsetY, frameLabel) => {
                    const list = explicit ? Array.from(doc.querySelectorAll(targetSel)) : Array.from(doc.querySelectorAll('canvas'));
                    for (const c of list) {
                      const r = c.getBoundingClientRect();
                      const s = win.getComputedStyle(c);
                      const visible = c.width > 0 && c.height > 0 && r.width > 0 && r.height > 0
                        && s.display !== 'none' && s.visibility !== 'hidden' && parseFloat(s.opacity || '1') > 0;
                      const is2d = (() => {
                        try { return Boolean(c.getContext('2d')); } catch { return false; }
                      })();
                      all.push({
                        id: c.id || '(sem id)',
                        frame: frameLabel,
                        w: c.width,
                        h: c.height,
                        x: Math.max(0, r.left + offsetX),
                        y: Math.max(0, r.top + offsetY),
                        rw: r.width,
                        rh: r.height,
                        display: s.display,
                        visibility: s.visibility,
                        visible,
                        is2d,
                        area: visible ? (r.width * r.height) : 0
                      });
                    }
                  };
                  collectFrom(document, window, 0, 0, 'main');
                  for (const ifr of Array.from(document.querySelectorAll('iframe'))) {
                    try {
                      if (!ifr.contentDocument || !ifr.contentWindow) continue;
                      const ir = ifr.getBoundingClientRect();
                      collectFrom(ifr.contentDocument, ifr.contentWindow, ir.left, ir.top, ifr.id || 'iframe');
                    } catch {}
                  }
                  const visibleList = all.filter(x => x.visible).sort((a, b) => b.area - a.area);
                  return JSON.stringify({
                    vw: window.innerWidth || 1280,
                    vh: window.innerHeight || 800,
                    total: all.length,
                    visibleCount: visibleList.length,
                    chosen: visibleList.length > 0 ? visibleList[0] : null,
                    all: all.slice(0, 8)
                  });
                })()
                """.formatted(explicitSelector ? "true" : "false", toJsString(selector == null ? "canvas" : selector.trim()));

        JsonNode locateEval = cdp.send("Runtime.evaluate", Map.of(
                "expression", locatorJs,
                "returnByValue", true
        ));
        JsonNode info = objectMapper.readTree(locateEval.path("result").path("value").asString("{}"));
        int total = info.path("total").asInt(0);
        int visibleCount = info.path("visibleCount").asInt(0);
        JsonNode chosen = info.path("chosen");

        if (chosen == null || chosen.isMissingNode() || chosen.isNull()) {
            StringBuilder diag = new StringBuilder();
            diag.append("Nenhum canvas visível encontrado (total=").append(total).append(")");
            JsonNode all = info.path("all");
            if (all.isArray() && !all.isEmpty()) {
                diag.append(": ");
                List<String> items = new ArrayList<>();
                for (JsonNode c : all) {
                    items.add(c.path("id").asString("?") + " [" + c.path("frame").asString("main") + "] "
                            + c.path("w").asInt() + "x" + c.path("h").asInt()
                            + " display=" + c.path("display").asString("?")
                            + " visibility=" + c.path("visibility").asString("?"));
                }
                diag.append(String.join("; ", items));
            }
            return new ActionOutcome(step, "check_canvas", selector, false, diag.toString());
        }

        double vw = Math.max(1.0, info.path("vw").asDouble(1280));
        double vh = Math.max(1.0, info.path("vh").asDouble(800));
        double clipX = Math.clamp(chosen.path("x").asDouble(0), 0, vw - 1);
        double clipY = Math.clamp(chosen.path("y").asDouble(0), 0, vh - 1);
        double clipW = Math.clamp(chosen.path("rw").asDouble(1), 1, vw - clipX);
        double clipH = Math.clamp(chosen.path("rh").asDouble(1), 1, vh - clipY);

        BufferedImage frame1 = captureClipImage(cdp, clipX, clipY, clipW, clipH);
        if (frame1 == null) {
            return new ActionOutcome(step, "check_canvas", selector, false, "Falha ao capturar pixels do compositor para o canvas.");
        }

        CanvasPixelStats stats = analyzeCanvasPixels(frame1);
        boolean is2d = chosen.path("is2d").asBoolean(true);
        boolean shouldSampleSecondFrame = waitMs > 0
                || (value != null && value.toLowerCase(Locale.ROOT).contains("animate"))
                || !is2d;
        Double frameDeltaPct = null;
        if (shouldSampleSecondFrame) {
            int gapMs = Math.clamp(waitMs > 0 ? waitMs : 450, 150, 2000);
            Thread.sleep(gapMs);
            BufferedImage frame2 = captureClipImage(cdp, clipX, clipY, clipW, clipH);
            if (frame2 != null) {
                frameDeltaPct = computeFrameDeltaPct(frame1, frame2);
            }
        }

        String id = chosen.path("id").asString("(sem id)");
        String frameLabel = chosen.path("frame").asString("main");
        int w = chosen.path("w").asInt(0);
        int h = chosen.path("h").asInt(0);
        StringBuilder detail = new StringBuilder();
        detail.append("id=").append(id)
                .append(" [").append(frameLabel).append("] ")
                .append(w).append("x").append(h)
                .append(" (rect ").append(Math.round(clipW)).append("x").append(Math.round(clipH)).append(")")
                .append(", ").append(is2d ? "2D" : "WebGL/non-2D")
                .append(", visibleCanvases=").append(visibleCount).append("/").append(total)
                .append(", hasNonUniformPixels=").append(stats.hasNonUniformPixels())
                .append(", distinctColors=").append(stats.distinctColors())
                .append(", nonBlackPct=").append(String.format(Locale.ROOT, "%.1f%%", stats.nonBlackPct()));
        if (frameDeltaPct != null) {
            detail.append(", frameDeltaPct=").append(String.format(Locale.ROOT, "%.1f%%", frameDeltaPct));
        }
        return new ActionOutcome(step, "check_canvas", selector, stats.hasNonUniformPixels(), detail.toString());
    }

    private record CanvasPixelStats(boolean hasNonUniformPixels, int distinctColors, double nonBlackPct) {
    }

    private BufferedImage captureClipImage(CdpSession cdp, double x, double y, double width, double height) throws Exception {
        Map<String, Object> clip = new LinkedHashMap<>();
        clip.put("x", x);
        clip.put("y", y);
        clip.put("width", width);
        clip.put("height", height);
        clip.put("scale", 1);
        JsonNode shot = cdp.send("Page.captureScreenshot", Map.of(
                "format", "png",
                "fromSurface", true,
                "clip", clip
        ));
        String base64 = shot.path("data").asString("");
        if (base64.isBlank()) {
            return null;
        }
        byte[] bytes = Base64.getDecoder().decode(base64);
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    private CanvasPixelStats analyzeCanvasPixels(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int gridX = Math.min(24, w);
        int gridY = Math.min(24, h);
        java.util.Set<Integer> distinct = new java.util.HashSet<>();
        int nonBlack = 0;
        int samples = 0;
        for (int gx = 0; gx < gridX; gx++) {
            for (int gy = 0; gy < gridY; gy++) {
                int px = Math.min(w - 1, (int) ((gx + 0.5) * w / gridX));
                int py = Math.min(h - 1, (int) ((gy + 0.5) * h / gridY));
                int rgb = img.getRGB(px, py);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                int qr = r / 8;
                int qg = g / 8;
                int qb = b / 8;
                distinct.add((qr << 10) | (qg << 5) | qb);
                if (r > 12 || g > 12 || b > 12) {
                    nonBlack++;
                }
                samples++;
            }
        }
        double pct = samples == 0 ? 0.0 : (nonBlack * 100.0 / samples);
        return new CanvasPixelStats(distinct.size() > 1, distinct.size(), pct);
    }

    private double computeFrameDeltaPct(BufferedImage f1, BufferedImage f2) {
        int w = Math.min(f1.getWidth(), f2.getWidth());
        int h = Math.min(f1.getHeight(), f2.getHeight());
        int gridX = Math.min(24, w);
        int gridY = Math.min(24, h);
        int changed = 0;
        int samples = 0;
        for (int gx = 0; gx < gridX; gx++) {
            for (int gy = 0; gy < gridY; gy++) {
                int px = Math.min(w - 1, (int) ((gx + 0.5) * w / gridX));
                int py = Math.min(h - 1, (int) ((gy + 0.5) * h / gridY));
                int c1 = f1.getRGB(px, py);
                int c2 = f2.getRGB(px, py);
                int dr = Math.abs(((c1 >> 16) & 0xFF) - ((c2 >> 16) & 0xFF));
                int dg = Math.abs(((c1 >> 8) & 0xFF) - ((c2 >> 8) & 0xFF));
                int db = Math.abs((c1 & 0xFF) - (c2 & 0xFF));
                if (dr + dg + db > 15) {
                    changed++;
                }
                samples++;
            }
        }
        return samples == 0 ? 0.0 : (changed * 100.0 / samples);
    }

    private String truncateForDetail(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        return text.length() > maxChars ? text.substring(0, maxChars) + "..." : text;
    }

    private ActionOutcome runJsAction(CdpSession cdp, int step, String type, String target, String js) throws Exception {
        JsonNode eval = cdp.send("Runtime.evaluate", Map.of(
                "expression", js,
                "returnByValue", true
        ));
        if (eval.has("exceptionDetails")) {
            String err = eval.path("exceptionDetails").path("text").asString("JS error");
            return new ActionOutcome(step, type, target, false, err);
        }
        JsonNode val = eval.path("result").path("value");
        boolean ok = val.path("ok").asBoolean(false);
        String detail = val.path("detail").asString(ok ? "OK" : "Falhou");
        return new ActionOutcome(step, type, target, ok, detail);
    }

    private ActionOutcome runUploadFileAction(
            CdpSession cdp,
            int step,
            String selector,
            String fileArg,
            Path workspaceRoot
    ) throws Exception {
        if (selector == null || selector.isBlank()) {
            return new ActionOutcome(step, "upload_file", fileArg, false, "Seletor do <input type=\"file\"> não informado");
        }
        if (fileArg == null || fileArg.isBlank()) {
            return new ActionOutcome(step, "upload_file", selector, false, "Caminho do arquivo ('value') não informado");
        }
        if (workspaceRoot == null) {
            return new ActionOutcome(step, "upload_file", selector, false, "Workspace não definido para upload seguro");
        }
        Path safeFile;
        try {
            safeFile = workspaceGuard.resolveSafe(workspaceRoot, fileArg.trim());
        } catch (SecurityException e) {
            return new ActionOutcome(step, "upload_file", selector, false, e.getMessage());
        }
        if (!Files.isRegularFile(safeFile)) {
            return new ActionOutcome(step, "upload_file", selector, false, "Arquivo não encontrado no workspace: " + fileArg);
        }

        JsonNode doc = cdp.send("DOM.getDocument", Map.of("depth", 1));
        int rootNodeId = doc.path("root").path("nodeId").asInt(0);
        if (rootNodeId <= 0) {
            return new ActionOutcome(step, "upload_file", selector, false, "Não foi possível obter o nó raiz do DOM");
        }
        JsonNode q = cdp.send("DOM.querySelector", Map.of(
                "nodeId", rootNodeId,
                "selector", selector
        ));
        int nodeId = q.path("nodeId").asInt(0);
        if (nodeId <= 0) {
            return new ActionOutcome(step, "upload_file", selector, false, "Input file não encontrado: " + selector);
        }

        cdp.send("DOM.setFileInputFiles", Map.of(
                "files", List.of(safeFile.toAbsolutePath().normalize().toString()),
                "nodeId", nodeId
        ));
        cdp.send("Runtime.evaluate", Map.of(
                "expression", "(() => { const el = document.querySelector(" + toJsString(selector)
                        + "); if (el) el.dispatchEvent(new Event('change', { bubbles: true })); })()",
                "returnByValue", true
        ));
        return new ActionOutcome(step, "upload_file", selector, true,
                "Arquivo anexado: " + workspaceGuard.relativize(workspaceRoot, safeFile));
    }

    private String toJsString(String raw) {
        try {
            return objectMapper.writeValueAsString(raw == null ? "" : raw);
        } catch (Exception e) {
            return "\"\"";
        }
    }

    private int parseIntOrDefault(String raw, int fallback) {
        try {
            return Integer.parseInt(raw == null ? "" : raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String buildReport(
            String targetUrl,
            Integer mainStatus,
            List<ViewportResult> viewports,
            List<ActionOutcome> actionOutcomes,
            List<String> consoleErrors,
            List<String> consoleWarnings,
            List<String> consoleLogs,
            List<String> jsExceptions,
            List<String> networkErrors,
            List<String> networkResources
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("### Inspeção Web Headless\n");
        sb.append("- URL: ").append(targetUrl).append("\n");
        if (mainStatus != null) {
            sb.append("- HTTP Status (documento principal): ").append(mainStatus).append("\n");
        }
        sb.append("- Erros no console: ").append(consoleErrors.size()).append("\n");
        sb.append("- Exceções JS não tratadas: ").append(jsExceptions.size()).append("\n");
        sb.append("- Falhas de rede / HTTP >= 400: ").append(networkErrors.size()).append("\n");

        if (!consoleErrors.isEmpty()) {
            sb.append("\n#### Console Errors\n");
            for (String err : consoleErrors.stream().limit(MAX_LISTED_ERRORS).toList()) {
                sb.append("- ").append(err).append("\n");
            }
        }
        if (!jsExceptions.isEmpty()) {
            sb.append("\n#### JS Exceptions\n");
            for (String ex : jsExceptions.stream().limit(MAX_LISTED_ERRORS).toList()) {
                sb.append("- ").append(ex).append("\n");
            }
        }
        if (!networkErrors.isEmpty()) {
            sb.append("\n#### Network Errors\n");
            for (String err : networkErrors.stream().limit(MAX_LISTED_ERRORS).toList()) {
                sb.append("- ").append(err).append("\n");
            }
        }
        if (!consoleWarnings.isEmpty()) {
            sb.append("\n#### Console Warnings (").append(consoleWarnings.size()).append(")\n");
            for (String w : consoleWarnings.stream().limit(5).toList()) {
                sb.append("- ").append(w).append("\n");
            }
        }
        if (consoleLogs != null && !consoleLogs.isEmpty()) {
            sb.append("\n#### Console Logs (").append(consoleLogs.size()).append(")\n");
            for (String entry : consoleLogs.stream().limit(25).toList()) {
                sb.append("- ").append(entry).append("\n");
            }
        }
        if (networkResources != null && !networkResources.isEmpty()) {
            sb.append("\n#### Recursos de Rede Carregados (").append(networkResources.size()).append(")\n");
            for (String res : networkResources.stream().limit(25).toList()) {
                sb.append("- ").append(res).append("\n");
            }
        }

        if (actionOutcomes != null && !actionOutcomes.isEmpty()) {
            sb.append("\n#### Ações Interativas Executadas\n");
            for (ActionOutcome ao : actionOutcomes) {
                sb.append("- ").append(ao.step()).append(". [")
                        .append(ao.ok() ? "OK" : "FAIL").append("] `")
                        .append(ao.type()).append("`");
                if (ao.target() != null && !ao.target().isBlank()) {
                    sb.append(" (").append(ao.target()).append(")");
                }
                sb.append(": ").append(ao.detail()).append("\n");
            }
        }

        for (ViewportResult vp : viewports) {
            JsonNode a = vp.audit();
            sb.append("\n#### Viewport ").append(vp.label()).append(" (").append(vp.width()).append("x").append(vp.height()).append(")\n");
            sb.append("- Título: ").append(a.path("title").asString("")).append("\n");
            sb.append("- Dimensões reais (scroll): ")
                    .append(a.path("scrollWidth").asInt()).append("x")
                    .append(a.path("scrollHeight").asInt())
                    .append(" (overflow horizontal: ").append(a.path("hasHorizontalOverflow").asBoolean(false)).append(")\n");
            JsonNode counts = a.path("counts");
            sb.append("- Elementos: ")
                    .append("buttons=").append(counts.path("buttons").asInt())
                    .append(", links=").append(counts.path("links").asInt())
                    .append(", inputs=").append(counts.path("inputs").asInt())
                    .append(", forms=").append(counts.path("forms").asInt())
                    .append(", canvases=").append(counts.path("canvases").asInt())
                    .append(" (visible=").append(counts.path("visibleCanvases").asInt()).append(")")
                    .append(", images=").append(counts.path("images").asInt())
                    .append(", brokenImages=").append(counts.path("brokenImages").asInt())
                    .append(", visibleInteractive=").append(counts.path("visibleInteractive").asInt())
                    .append("\n");
            sb.append("- Screenshot salvo: ").append(vp.screenshotPath()).append("\n");

            JsonNode issues = a.path("layoutIssues");
            if (issues.isArray() && !issues.isEmpty()) {
                sb.append("- Problemas de layout detectados:\n");
                for (JsonNode issue : issues) {
                    sb.append("  * ").append(issue.asString("")).append("\n");
                }
            }
            JsonNode overflowEls = a.path("overflowElements");
            if (overflowEls.isArray() && !overflowEls.isEmpty()) {
                sb.append("- Elementos ultrapassando viewport:\n");
                for (JsonNode el : overflowEls) {
                    sb.append("  * ").append(el.asString("")).append("\n");
                }
            }
            JsonNode headings = a.path("headings");
            if (headings.isArray() && !headings.isEmpty() && "desktop".equals(vp.label())) {
                List<String> list = new ArrayList<>();
                for (JsonNode h : headings) {
                    list.add(h.asString(""));
                }
                sb.append("- Headings: ").append(String.join(" | ", list)).append("\n");
            }
            String sample = a.path("textSample").asString("");
            if (!sample.isBlank() && "desktop".equals(vp.label())) {
                sb.append("\n#### Amostra de Texto Renderizado\n").append(sample).append("\n");
            }
        }

        return sb.toString().trim();
    }

    private String waitForPageWebSocketUrl(int port, Duration timeout) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        long deadline = System.nanoTime() + timeout.toNanos();
        Exception lastError = null;

        while (System.nanoTime() < deadline) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + "/json/list"))
                        .timeout(Duration.ofSeconds(2))
                        .GET()
                        .build();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    JsonNode arr = objectMapper.readTree(resp.body());
                    if (arr.isArray()) {
                        for (JsonNode item : arr) {
                            if ("page".equals(item.path("type").asString(""))) {
                                String ws = item.path("webSocketDebuggerUrl").asString("");
                                if (!ws.isBlank()) {
                                    return ws;
                                }
                            }
                        }
                    }
                    HttpRequest newReq = HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/json/new?about:blank"))
                            .timeout(Duration.ofSeconds(2))
                            .PUT(HttpRequest.BodyPublishers.noBody())
                            .build();
                    HttpResponse<String> newResp = client.send(newReq, HttpResponse.BodyHandlers.ofString());
                    if (newResp.statusCode() == 200) {
                        JsonNode target = objectMapper.readTree(newResp.body());
                        String ws = target.path("webSocketDebuggerUrl").asString("");
                        if (!ws.isBlank()) {
                            return ws;
                        }
                    }
                }
            } catch (Exception e) {
                lastError = e;
            }
            Thread.sleep(150);
        }
        throw new IllegalStateException("Timeout aguardando porta CDP do navegador headless"
                + (lastError != null ? ": " + lastError.getMessage() : "."));
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static void addIfEnv(List<Path> candidates, String envVar, String relativePath) {
        String base = System.getenv(envVar);
        if (base != null && !base.isBlank()) {
            candidates.add(Path.of(base, relativePath));
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    private static final class CdpSession {
        private final WebSocket webSocket;
        private final ObjectMapper objectMapper;
        private final Duration defaultTimeout;
        private final AtomicInteger idSeq = new AtomicInteger(0);
        private final ConcurrentHashMap<Integer, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
        private final AtomicReference<CompletableFuture<Void>> loadFutureRef = new AtomicReference<>(new CompletableFuture<>());
        final AtomicReference<Integer> mainDocumentStatus = new AtomicReference<>();
        final List<String> consoleErrors = new CopyOnWriteArrayList<>();
        final List<String> consoleWarnings = new CopyOnWriteArrayList<>();
        final List<String> consoleLogs = new CopyOnWriteArrayList<>();
        final List<String> jsExceptions = new CopyOnWriteArrayList<>();
        final List<String> networkErrors = new CopyOnWriteArrayList<>();
        final List<String> networkResources = new CopyOnWriteArrayList<>();

        private CdpSession(WebSocket webSocket, ObjectMapper objectMapper, Duration defaultTimeout) {
            this.webSocket = webSocket;
            this.objectMapper = objectMapper;
            this.defaultTimeout = defaultTimeout;
        }

        static CdpSession connect(String wsUrl, ObjectMapper objectMapper, Duration timeout) throws Exception {
            AtomicReference<CdpSession> holder = new AtomicReference<>();
            StringBuilder buffer = new StringBuilder();
            WebSocket.Listener listener = new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket ws) {
                    ws.request(1);
                }

                @Override
                public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                    buffer.append(data);
                    if (last) {
                        String message = buffer.toString();
                        buffer.setLength(0);
                        CdpSession s = holder.get();
                        if (s != null) {
                            s.handleMessage(message);
                        }
                    }
                    ws.request(1);
                    return CompletableFuture.completedFuture(null);
                }

                @Override
                public void onError(WebSocket ws, Throwable error) {
                    CdpSession s = holder.get();
                    if (s != null) {
                        s.failAll(error);
                    }
                }

                @Override
                public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                    CdpSession s = holder.get();
                    if (s != null) {
                        s.failAll(new IllegalStateException("CDP fechado: " + statusCode + " " + reason));
                    }
                    return CompletableFuture.completedFuture(null);
                }
            };

            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            WebSocket ws = client.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(URI.create(wsUrl), listener)
                    .get(10, TimeUnit.SECONDS);

            CdpSession session = new CdpSession(ws, objectMapper, timeout);
            holder.set(session);
            return session;
        }

        CompletableFuture<Void> resetLoadFuture() {
            CompletableFuture<Void> next = new CompletableFuture<>();
            loadFutureRef.set(next);
            return next;
        }

        JsonNode send(String method, Map<String, Object> params) throws Exception {
            int id = idSeq.incrementAndGet();
            CompletableFuture<JsonNode> future = new CompletableFuture<>();
            pending.put(id, future);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("id", id);
            payload.put("method", method);
            if (params != null && !params.isEmpty()) {
                payload.put("params", params);
            }
            String json = objectMapper.writeValueAsString(payload);
            webSocket.sendText(json, true).get(5, TimeUnit.SECONDS);
            try {
                return future.get(defaultTimeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                pending.remove(id);
            }
        }

        private void handleMessage(String raw) {
            try {
                JsonNode msg = objectMapper.readTree(raw);
                if (msg.has("id")) {
                    int id = msg.get("id").asInt();
                    CompletableFuture<JsonNode> future = pending.remove(id);
                    if (future != null) {
                        if (msg.has("error")) {
                            future.completeExceptionally(new IllegalStateException(
                                    "CDP error: " + msg.path("error").path("message").asString(msg.get("error").toString())
                            ));
                        } else {
                            future.complete(msg.path("result"));
                        }
                    }
                    return;
                }

                String method = msg.path("method").asString("");
                JsonNode params = msg.path("params");
                switch (method) {
                    case "Page.loadEventFired" -> loadFutureRef.get().complete(null);
                    case "Runtime.consoleAPICalled" -> {
                        String type = params.path("type").asString("");
                        if ("error".equals(type) || "warning".equals(type) || "log".equals(type) || "info".equals(type) || "debug".equals(type)) {
                            String text = formatConsoleArgs(params.path("args"));
                            if (!text.isBlank()) {
                                if ("error".equals(type)) {
                                    consoleErrors.add(text);
                                } else if ("warning".equals(type)) {
                                    consoleWarnings.add(text);
                                } else if (consoleLogs.size() < 30) {
                                    consoleLogs.add("[" + type + "] " + (text.length() > 300 ? text.substring(0, 300) + "..." : text));
                                }
                            }
                        }
                    }
                    case "Runtime.exceptionThrown" -> {
                        JsonNode ex = params.path("exceptionDetails");
                        String text = ex.path("text").asString("JS Exception");
                        String desc = ex.path("exception").path("description").asString("");
                        jsExceptions.add(desc.isBlank() ? text : text + ": " + firstLine(desc));
                    }
                    case "Log.entryAdded" -> {
                        JsonNode entry = params.path("entry");
                        String level = entry.path("level").asString("");
                        String text = entry.path("text").asString("");
                        String url = entry.path("url").asString("");
                        if ("error".equals(level) && !text.isBlank()) {
                            consoleErrors.add(url.isBlank() ? text : text + " (" + url + ")");
                        }
                    }
                    case "Network.responseReceived" -> {
                        JsonNode resp = params.path("response");
                        int status = resp.path("status").asInt(0);
                        String type = params.path("type").asString("");
                        String url = resp.path("url").asString("");
                        if ("Document".equals(type) && mainDocumentStatus.get() == null) {
                            mainDocumentStatus.set(status);
                        }
                        if (status >= 400) {
                            networkErrors.add("HTTP " + status + " " + resp.path("statusText").asString("") + " — " + url);
                        }
                        if (networkResources.size() < 30 && isRelevantNetworkResource(type, url)) {
                            String mime = resp.path("mimeType").asString("?");
                            String shortUrl = url.length() > 140 ? url.substring(0, 140) + "..." : url;
                            networkResources.add("HTTP " + status + " [" + mime + "] " + shortUrl);
                        }
                    }
                    case "Network.loadingFailed" -> {
                        String errText = params.path("errorText").asString("loading failed");
                        boolean canceled = params.path("canceled").asBoolean(false);
                        if (!canceled) {
                            networkErrors.add(errText + " (" + params.path("type").asString("") + ")");
                        }
                    }
                    default -> {
                        // Ignore unrelated CDP events.
                    }
                }
            } catch (Exception ignored) {
                // Ignore malformed event frames.
            }
        }

        private String formatConsoleArgs(JsonNode args) {
            if (args == null || !args.isArray()) {
                return "";
            }
            List<String> parts = new ArrayList<>();
            for (JsonNode arg : args) {
                if (arg.hasNonNull("value")) {
                    parts.add(arg.get("value").asString(""));
                } else if (arg.hasNonNull("description")) {
                    parts.add(firstLine(arg.get("description").asString("")));
                } else {
                    parts.add(arg.path("type").asString(""));
                }
            }
            return String.join(" ", parts).trim();
        }

        private static boolean isRelevantNetworkResource(String type, String url) {
            if (url == null || url.isBlank() || url.startsWith("data:") || url.startsWith("blob:")) {
                return false;
            }
            if ("Script".equals(type) || "XHR".equals(type) || "Fetch".equals(type)) {
                return true;
            }
            String lower = url.toLowerCase(Locale.ROOT);
            return lower.contains(".js") || lower.contains(".mjs") || lower.contains(".wasm")
                    || lower.contains(".sfc") || lower.contains(".smc") || lower.contains(".zip")
                    || lower.contains(".bin") || lower.contains(".json") || lower.contains("/api/");
        }

        private static String firstLine(String text) {
            if (text == null) {
                return "";
            }
            int idx = text.indexOf('\n');
            return idx >= 0 ? text.substring(0, idx).trim() : text.trim();
        }

        private void failAll(Throwable error) {
            for (CompletableFuture<JsonNode> f : pending.values()) {
                f.completeExceptionally(error);
            }
            pending.clear();
            loadFutureRef.get().completeExceptionally(error);
        }

        void close() {
            try {
                webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done");
            } catch (Exception ignored) {
                // Best-effort close.
            }
            try {
                webSocket.abort();
            } catch (Exception ignored) {
                // Best-effort close.
            }
        }
    }
}
