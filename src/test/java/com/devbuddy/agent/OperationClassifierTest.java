package com.devbuddy.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class OperationClassifierTest {

    private final OperationClassifier classifier = new OperationClassifier(new ObjectMapper());

    @Test
    void classifiesAllCoreToolsWithHumanSummaries() {
        var listDir = classifier.classifyTool("list_dir", "{\"path\":\"src\"}");
        assertThat(listDir.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(listDir.summary()).isEqualTo("Listando diretório src");

        var readFile = classifier.classifyTool("read_file", "{\"path\":\"pom.xml\",\"start_line\":1,\"end_line\":50}");
        assertThat(readFile.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(readFile.summary()).isEqualTo("Lendo pom.xml (linhas 1-50)");

        var search = classifier.classifyTool("search_files", "{\"query\":\"@SpringBootApplication\"}");
        assertThat(search.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(search.summary()).contains("@SpringBootApplication");

        var writeFile = classifier.classifyTool("write_file", "{\"path\":\"src/App.java\",\"content\":\"...\"}");
        assertThat(writeFile.category()).isEqualTo(OperationCategory.EDITING);
        assertThat(writeFile.summary()).isEqualTo("Gravando src/App.java");

        var editFile = classifier.classifyTool("edit_file", "{\"path\":\"pom.xml\"}");
        assertThat(editFile.category()).isEqualTo(OperationCategory.EDITING);
        assertThat(editFile.summary()).isEqualTo("Editando pom.xml");

        var runCmd = classifier.classifyTool("run_command", "{\"command\":\"mvn test\"}");
        assertThat(runCmd.category()).isEqualTo(OperationCategory.EXECUTING);
        assertThat(runCmd.summary()).isEqualTo("Executando: mvn test");

        var plan = classifier.classifyTool("update_plan", "{\"steps\":[{\"title\":\"a\",\"status\":\"done\"},{\"title\":\"b\",\"status\":\"pending\"}]}");
        assertThat(plan.category()).isEqualTo(OperationCategory.PLANNING);
        assertThat(plan.summary()).isEqualTo("Atualizando plano (2 etapas)");

        var subagent = classifier.classifyTool("delegate_subagent", "{\"role\":\"researcher\",\"task\":\"Analisar pom.xml\"}");
        assertThat(subagent.category()).isEqualTo(OperationCategory.DELEGATING);
        assertThat(subagent.summary()).isEqualTo("Subagente researcher: Analisar pom.xml");

        var bgRun = classifier.classifyTool("run_command", "{\"command\":\"mvn spring-boot:run\",\"background\":true}");
        assertThat(bgRun.category()).isEqualTo(OperationCategory.EXECUTING);
        assertThat(bgRun.summary()).isEqualTo("Executando (background): mvn spring-boot:run");

        var manageBg = classifier.classifyTool("manage_background_process", "{\"action\":\"logs\",\"process_id\":\"bg-1\"}");
        assertThat(manageBg.category()).isEqualTo(OperationCategory.EXECUTING);
        assertThat(manageBg.summary()).isEqualTo("Gerenciando processo bg-1: logs");

        var inspect = classifier.classifyTool("inspect_web_page", "{\"url\":\"http://localhost:8081/\"}");
        assertThat(inspect.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(inspect.summary()).isEqualTo("Inspecionando página/layout: http://localhost:8081/");

        var httpReq = classifier.classifyTool("local_http_request", "{\"method\":\"POST\",\"url\":\"http://localhost:8081/api/items\"}");
        assertThat(httpReq.category()).isEqualTo(OperationCategory.INSPECTING);
        assertThat(httpReq.summary()).isEqualTo("Testando endpoint local: POST http://localhost:8081/api/items");
    }

    @Test
    void handlesMalformedJsonWithoutThrowing() {
        var broken = classifier.classifyTool("write_file", "{broken");
        assertThat(broken.category()).isEqualTo(OperationCategory.EDITING);
        assertThat(broken.summary()).isEqualTo("Gravando arquivo");
    }
}
