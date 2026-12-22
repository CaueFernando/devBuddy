package com.devbuddy.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * Externalized configuration properties for DevBuddy under the {@code devbuddy} prefix.
 */
@Data
@ConfigurationProperties(prefix = "devbuddy")
public class DevBuddyProperties {

    private Llm llm = new Llm();
    private Agent agent = new Agent();
    private Goal goal = new Goal();
    private Storage storage = new Storage();
    private Workspace workspace = new Workspace();
    private GitHub github = new GitHub();
    private Web web = new Web();
    private Browser browser = new Browser();

    /**
     * Settings for the local OpenAI-compatible inference server (LM Studio, llama-server, Ollama).
     */
    @Data
    public static class Llm {
        private String baseUrl = "http://localhost:11434/v1";
        private String plannerBaseUrl = "";
        private String apiKey = "ollama";
        private String defaultModel = "";
        private String plannerModel = "";
        private String reviewerModel = "";
        private String workerModel = "";
        private double temperature = 0.85;
        private double reviewerTemperature = 0.2;
        private double topP = 0.95;
        private int maxOutputTokens = 4096;
        private int contextWindowTokens = 32768;
        private int connectTimeoutSeconds = 15;
        private int requestTimeoutSeconds = 600;
    }

    /**
     * Settings governing the agent loop, circuit breakers, subagents, and context compaction.
     */
    @Data
    public static class Agent {
        private int maxIterations = 60;
        private int maxConsecutiveErrors = 3;
        private int maxSubagentDepth = 1;
        private int maxConcurrentGpuCalls = 1;
        private double compactThresholdRatio = 0.75;
    }

    /**
     * Settings governing long-running autonomous milestone execution.
     */
    @Data
    public static class Goal {
        private int maxIterationsPerMilestone = 0;
        private int maxAttemptsPerMilestone = 2;
        private int maxReviewRounds = 1;
        private int maxFinalReplanCycles = 2;
        private int orchestratorCheckInInterval = 0;
        private boolean reviewOnlyAtEnd = false;
        private boolean autoGitCheckpoints = true;
        private boolean autoRollbackOnFailure = false;
        private boolean autoApproveInGoalMode = true;
        private int userInteractionTimeoutSeconds = -1;
        private boolean enablePrePlanClarification = false;
        private boolean enableDesignerReview = false;
        private boolean enableIntentRouting = false;
        private boolean enableSpecApprovalGate = false;
        private boolean strictArchitectJson = false;
        private int defaultTaskMaxIterations = 0;
        private boolean enableMultiStageSpec = false;
        private boolean enableGlobalFinalReview = false;
        private boolean enableAutoSkillDiscovery = false;
    }

    /**
     * Paths used for session disk persistence and local skill definitions.
     */
    @Data
    public static class Storage {
        private String sessionsDir = "data/sessions";
        private String skillsDir = "skills";
        private java.util.List<String> extraSkillsDirs = new java.util.ArrayList<>();
        private String settingsFile = "data/settings.json";
    }

    /**
     * Settings governing workspace bounds, file reads, command execution, and approvals.
     */
    @Data
    public static class Workspace {
        private String defaultPath = System.getProperty("user.dir");
        private String projectsRoot = Path.of(System.getProperty("user.home"), "DevBuddyProjects").toString();
        private int maxFileReadLines = 400;
        private int maxToolOutputChars = 16000;
        private int commandTimeoutSeconds = 120;
        private boolean requireApprovalForCommands = true;
        private boolean requireApprovalForWrites = false;
    }

    /**
     * Settings for optional GitHub repository creation and push integration.
     */
    @Data
    public static class GitHub {
        private String apiBaseUrl = "https://api.github.com";
        private String oauthBaseUrl = "https://github.com";
        private String oauthClientId = "";
        private boolean defaultPrivateRepos = true;
    }

    /**
     * Settings for controlled web search and URL fetching tools.
     */
    @Data
    public static class Web {
        private boolean enabledByDefault = true;
        private String searchEndpoint = "https://html.duckduckgo.com/html/";
        private int timeoutSeconds = 15;
        private int maxFetchChars = 8000;
        private int maxSearchResults = 6;
        private boolean allowLocalHosts = false;
    }

    /**
     * Settings controlling automatic browser launch and headless visual/DOM inspection.
     */
    @Data
    public static class Browser {
        private boolean autoOpen = true;
        private String executablePath = "";
        private int inspectionTimeoutSeconds = 35;
        private int defaultViewportWidth = 1280;
        private int defaultViewportHeight = 800;
    }
}
