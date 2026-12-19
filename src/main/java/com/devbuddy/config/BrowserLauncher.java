package com.devbuddy.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Opens the default system browser on the DevBuddy Web UI once the real embedded web server
 * is ready. Safely skipped during MockMvc tests where no {@link WebServerApplicationContext}
 * or live port exists.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BrowserLauncher {

    private final DevBuddyProperties properties;

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady(ApplicationReadyEvent event) {
        if (!properties.getBrowser().isAutoOpen()) {
            return;
        }
        if (!(event.getApplicationContext() instanceof WebServerApplicationContext wac)
                || wac.getWebServer() == null) {
            return;
        }
        int port = wac.getWebServer().getPort();
        if (port <= 0) {
            return;
        }
        String url = "http://localhost:" + port;
        openUrl(url);
    }

    void openUrl(String url) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        ProcessBuilder pb;
        if (os.contains("win")) {
            pb = new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url);
        } else if (os.contains("mac")) {
            pb = new ProcessBuilder("open", url);
        } else {
            pb = new ProcessBuilder("xdg-open", url);
        }
        try {
            pb.start();
            log.info("Opened DevBuddy UI in default browser: {}", url);
        } catch (Exception e) {
            log.warn("Could not automatically open browser at {}: {}", url, e.getMessage());
        }
    }
}
