package com.devbuddy.tool;

import com.devbuddy.agent.AgentSession;
import com.devbuddy.agent.OperationCategory;
import com.devbuddy.agent.OperationClassifier;
import com.devbuddy.config.DevBuddyProperties;
import com.devbuddy.tool.impl.ListDirTool;
import com.devbuddy.tool.impl.WebFetchTool;
import com.devbuddy.tool.impl.WebSearchTool;
import com.devbuddy.workspace.WebResearchService;
import com.devbuddy.workspace.WorkspaceGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebToolsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void registryFiltersWebToolsByFlagAndKeepsThemForReadOnlyResearcher() {
        DevBuddyProperties props = new DevBuddyProperties();
        WebResearchService webService = new WebResearchService(props);
        ToolRegistry registry = new ToolRegistry(List.of(
                new ListDirTool(new WorkspaceGuard()),
                new WebSearchTool(webService),
                new WebFetchTool(webService)
        ));

        assertThat(registry.getToolNames(true, false, true))
                .containsExactlyInAnyOrder("list_dir", "web_search", "web_fetch");
        assertThat(registry.getToolNames(true, false, false))
                .containsExactly("list_dir");
        assertThat(registry.getToolSpecs(false, true, false))
                .extracting(spec -> spec.getFunction().getName())
                .containsExactly("list_dir");
    }

    @Test
    void toolsRejectExecutionWhenSessionDisablesWebAccess(@TempDir Path workspace) throws Exception {
        DevBuddyProperties props = new DevBuddyProperties();
        WebResearchService webService = new WebResearchService(props);
        WebSearchTool searchTool = new WebSearchTool(webService);
        WebFetchTool fetchTool = new WebFetchTool(webService);

        AgentSession session = new AgentSession("s-web", "No Web", workspace.toString());
        session.setWebAccessEnabled(false);

        ToolContext ctx = ToolContext.builder()
                .session(session)
                .workspaceRoot(workspace)
                .agentName("main")
                .build();

        ToolResult searchRes = searchTool.execute(objectMapper.readTree("{\"query\":\"java 25\"}"), ctx);
        ToolResult fetchRes = fetchTool.execute(objectMapper.readTree("{\"url\":\"https://example.com\"}"), ctx);

        assertThat(searchRes.success()).isFalse();
        assertThat(searchRes.output()).contains("desativado");
        assertThat(fetchRes.success()).isFalse();
        assertThat(fetchRes.output()).contains("desativado");
    }

    @Test
    void operationClassifierDescribesWebSearchAndFetch() {
        OperationClassifier classifier = new OperationClassifier(objectMapper);

        var searchInfo = classifier.classifyTool("web_search", "{\"query\":\"tailwind css v4\"}");
        assertThat(searchInfo.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(searchInfo.summary()).contains("Pesquisando na web").contains("tailwind css v4");

        var fetchInfo = classifier.classifyTool("web_fetch", "{\"url\":\"https://tailwindcss.com/docs\"}");
        assertThat(fetchInfo.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(fetchInfo.summary()).contains("Consultando URL").contains("tailwindcss.com/docs");
    }
}
