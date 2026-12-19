package com.devbuddy;

import com.devbuddy.config.DevBuddyProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Entry point for the DevBuddy local-first agentic coding orchestrator.
 */
@SpringBootApplication
@EnableConfigurationProperties(DevBuddyProperties.class)
public class DevBuddyApplication {

    public static void main(String[] args) {
        SpringApplication.run(DevBuddyApplication.class, args);
    }
}
