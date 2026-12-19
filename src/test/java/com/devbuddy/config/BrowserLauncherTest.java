package com.devbuddy.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.ConfigurableWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BrowserLauncherTest {

    private static class RecordingBrowserLauncher extends BrowserLauncher {
        private final List<String> opened = new ArrayList<>();

        RecordingBrowserLauncher(DevBuddyProperties properties) {
            super(properties);
        }

        @Override
        void openUrl(String url) {
            opened.add(url);
        }
    }

    @Test
    void opensBrowserOnlyWhenAutoOpenEnabledAndLiveWebServerPresent() {
        DevBuddyProperties props = new DevBuddyProperties();
        RecordingBrowserLauncher launcher = new RecordingBrowserLauncher(props);

        // Non-web context (e.g. MockMvc test) -> does not open
        ApplicationReadyEvent nonWebEvent = mock(ApplicationReadyEvent.class);
        when(nonWebEvent.getApplicationContext()).thenReturn(mock(ConfigurableApplicationContext.class));
        launcher.onApplicationReady(nonWebEvent);
        assertThat(launcher.opened).isEmpty();

        // Live WebServerApplicationContext with port 8080 -> opens http://localhost:8080
        WebServer webServer = mock(WebServer.class);
        when(webServer.getPort()).thenReturn(8080);
        ConfigurableWebServerApplicationContext wac = mock(ConfigurableWebServerApplicationContext.class);
        when(wac.getWebServer()).thenReturn(webServer);
        ApplicationReadyEvent webEvent = mock(ApplicationReadyEvent.class);
        when(webEvent.getApplicationContext()).thenReturn(wac);
        launcher.onApplicationReady(webEvent);
        assertThat(launcher.opened).containsExactly("http://localhost:8080");

        // Disabled autoOpen -> does not open again
        props.getBrowser().setAutoOpen(false);
        launcher.onApplicationReady(webEvent);
        assertThat(launcher.opened).hasSize(1);
    }
}
