package com.devbuddy.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.Executors;

/**
 * Configures the shared HTTP/1.1 client used to communicate with local LLM runtimes.
 */
@Configuration
@RequiredArgsConstructor
public class HttpClientConfig {

    private final DevBuddyProperties properties;

    /**
     * Uses HTTP/1.1 explicitly to prevent h2c upgrade failures on local inference servers.
     */
    @Bean
    public HttpClient llmHttpClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(properties.getLlm().getConnectTimeoutSeconds()))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }
}
