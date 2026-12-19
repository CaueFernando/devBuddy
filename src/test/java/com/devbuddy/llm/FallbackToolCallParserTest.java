package com.devbuddy.llm;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FallbackToolCallParserTest {

    private final FallbackToolCallParser parser = new FallbackToolCallParser(new ObjectMapper());

    @Test
    void extractsThinkBlockAndToolCallTag() {
        String raw = """
                <think>Preciso ler o arquivo pom.xml primeiro.</think>
                <tool_call>
                {"name": "read_file", "arguments": {"path": "pom.xml", "start_line": 1}}
                </tool_call>
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("read_file", "list_dir")
        );

        assertThat(parsed.reasoning()).isEqualTo("Preciso ler o arquivo pom.xml primeiro.");
        assertThat(parsed.content()).isEmpty();
        assertThat(parsed.toolCalls()).hasSize(1);
        assertThat(parsed.toolCalls().getFirst().getFunction().getName()).isEqualTo("read_file");
        assertThat(parsed.toolCalls().getFirst().getFunction().getArguments()).contains("pom.xml");
    }

    @Test
    void ignoresUnknownToolNamesInFencedJson() {
        String raw = """
                Veja este exemplo JSON:
                ```json
                {"name": "not_a_tool", "arguments": {"x": 1}}
                ```
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("read_file")
        );

        assertThat(parsed.toolCalls()).isEmpty();
        assertThat(parsed.content()).contains("not_a_tool");
    }

    @Test
    void generatesUniqueIdsAcrossSuccessiveCalls() {
        String raw = """
                <tool_call>
                {"name": "list_dir", "arguments": {"path": "."}}
                </tool_call>
                """;

        FallbackToolCallParser.ParsedOutput first = parser.parse(raw, "", List.of(), Set.of("list_dir"));
        FallbackToolCallParser.ParsedOutput second = parser.parse(raw, "", List.of(), Set.of("list_dir"));

        assertThat(first.toolCalls()).hasSize(1);
        assertThat(second.toolCalls()).hasSize(1);
        assertThat(first.toolCalls().getFirst().getId())
                .isNotEqualTo(second.toolCalls().getFirst().getId());
    }

    @Test
    void extractsEmbeddedBareJsonToolCallPrecededByProse() throws Exception {
        String raw = """
                Vamos começar com a criação do `pom.xml`.

                {"name": "write_file", "arguments": {"path": "pom.xml", "content": "<project xmlns=\\"http://maven.apache.org/POM/4.0.0\\">\\n  <name>jcalc</name>\\n</project>"}}
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("write_file", "read_file")
        );

        assertThat(parsed.toolCalls()).hasSize(1);
        assertThat(parsed.toolCalls().getFirst().getFunction().getName()).isEqualTo("write_file");
        assertThat(parsed.content()).isEqualTo("Vamos começar com a criação do `pom.xml`.");

        JsonNode args = new ObjectMapper().readTree(parsed.toolCalls().getFirst().getFunction().getArguments());
        assertThat(args.get("path").asString()).isEqualTo("pom.xml");
        assertThat(args.get("content").asString()).contains("xmlns=\"http://maven.apache.org/POM/4.0.0\"");
    }

    @Test
    void leavesNonToolEmbeddedJsonUntouchedInProse() {
        String raw = """
                Exemplo sem argumentos: {"name": "write_file"}
                Exemplo ferramenta desconhecida: {"name": "other_tool", "arguments": {"a": 1}}
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("write_file")
        );

        assertThat(parsed.toolCalls()).isEmpty();
        assertThat(parsed.content()).contains("other_tool").contains("Exemplo sem argumentos");
    }

    @Test
    void extractsFencedJsonWithStringConcatenationLikeScreenshot() throws Exception {
        String raw = """
                ### Passo 3: Criar a Estrutura de Pacotes
                Vou criar os pacotes necessários para o projeto.

                ```json
                {
                  "name": "write_file",
                  "arguments": {
                    "path": "src/main/java/com/example/jcalc/CalculatorApplication.java",
                    "content": "package com.example.jcalc;\\n\\n" +
                      "import org.springframework.boot.SpringApplication;\\n" +
                      "import org.springframework.boot.autoconfigure.SpringBootApplication;\\n\\n" +
                      "@SpringBootApplication\\n" +
                      "public class CalculatorApplication {\\n" +
                      "\\n" +
                      "    public static void main(String[] args) {\\n" +
                      "        SpringApplication.run(CalculatorApplication.class, args);\\n" +
                      "    }\\n" +
                      "}\\n"
                  }
                }
                ```

                ### Passo 4: Compilar o Projeto
                Vou executar `mvn compile`.
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("write_file", "run_command")
        );

        assertThat(parsed.toolCalls()).hasSize(1);
        assertThat(parsed.toolCalls().getFirst().getFunction().getName()).isEqualTo("write_file");
        assertThat(parsed.content()).doesNotContain("\"write_file\"").contains("Passo 3").contains("Passo 4");

        JsonNode args = new ObjectMapper().readTree(parsed.toolCalls().getFirst().getFunction().getArguments());
        assertThat(args.get("path").asString())
                .isEqualTo("src/main/java/com/example/jcalc/CalculatorApplication.java");
        assertThat(args.get("content").asString())
                .startsWith("package com.example.jcalc;")
                .contains("SpringApplication.run(CalculatorApplication.class, args);");
    }

    @Test
    void repairsTrailingCommasAndRawMultilineStrings() throws Exception {
        String raw = """
                ```json
                {
                  "name": "write_file",
                  "arguments": {
                    "path": "hello.txt",
                    "content": "linha 1
                linha 2",
                  },
                }
                ```
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(raw, "", List.of(), Set.of("write_file"));

        assertThat(parsed.toolCalls()).hasSize(1);
        JsonNode args = new ObjectMapper().readTree(parsed.toolCalls().getFirst().getFunction().getArguments());
        assertThat(args.get("path").asString()).isEqualTo("hello.txt");
        assertThat(args.get("content").asString()).isEqualTo("linha 1\nlinha 2");
    }

    @Test
    void extractsBothFencedAndInlineToolCallsInSameResponse() {
        String raw = """
                Criando arquivos:

                ```json
                {"name": "write_file", "arguments": {"path": "a.txt", "content": "A"}}
                ```

                Agora listando:
                {"name": "list_dir", "arguments": {"path": "."}}
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("write_file", "list_dir")
        );

        assertThat(parsed.toolCalls()).hasSize(2);
        assertThat(parsed.toolCalls().get(0).getFunction().getName()).isEqualTo("write_file");
        assertThat(parsed.toolCalls().get(1).getFunction().getName()).isEqualTo("list_dir");
        assertThat(parsed.content()).doesNotContain("write_file").doesNotContain("list_dir");
    }

    @Test
    void emitsKnownToolCallForAutoRecoveryWhenJsonIsUnrecoverable() {
        String raw = """
                Vou tentar gravar:
                ```json
                {"name": "write_file", "arguments": { path: broken_unquoted }}
                ```
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("write_file")
        );

        assertThat(parsed.toolCalls()).hasSize(1);
        assertThat(parsed.toolCalls().getFirst().getFunction().getName()).isEqualTo("write_file");
        assertThat(parsed.content()).isEqualTo("Vou tentar gravar:");
    }

    @Test
    void extractsQwen3CoderXmlFunctionAndParameterToolCalls() throws Exception {
        String raw = """
                Vou corrigir o HTML e conferir o pom.xml.

                <tool_call>
                <function=edit_file>
                <parameter=path>
                src/main/resources/static/index.html
                </parameter>
                <parameter=target>
                <div class="old-box">
                </parameter>
                <parameter=replacement>
                <div class="container mx-auto">
                </parameter>
                </function>
                </tool_call>

                <function=read_file>
                <parameter=path>
                pom.xml
                </parameter>
                <parameter=start_line>
                1
                </parameter>
                </function>
                """;

        FallbackToolCallParser.ParsedOutput parsed = parser.parse(
                raw,
                "",
                List.of(),
                Set.of("edit_file", "read_file")
        );

        assertThat(parsed.toolCalls()).hasSize(2);
        assertThat(parsed.content()).isEqualTo("Vou corrigir o HTML e conferir o pom.xml.");

        ObjectMapper mapper = new ObjectMapper();
        JsonNode editArgs = mapper.readTree(parsed.toolCalls().get(0).getFunction().getArguments());
        assertThat(parsed.toolCalls().get(0).getFunction().getName()).isEqualTo("edit_file");
        assertThat(editArgs.path("path").asString()).isEqualTo("src/main/resources/static/index.html");
        assertThat(editArgs.path("target").asString()).isEqualTo("<div class=\"old-box\">");
        assertThat(editArgs.path("replacement").asString()).isEqualTo("<div class=\"container mx-auto\">");

        JsonNode readArgs = mapper.readTree(parsed.toolCalls().get(1).getFunction().getArguments());
        assertThat(parsed.toolCalls().get(1).getFunction().getName()).isEqualTo("read_file");
        assertThat(readArgs.path("path").asString()).isEqualTo("pom.xml");
        assertThat(readArgs.path("start_line").isInt()).isTrue();
        assertThat(readArgs.path("start_line").asInt()).isEqualTo(1);
    }
}
