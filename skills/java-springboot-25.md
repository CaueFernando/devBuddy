# Padrões Java 25 + Spring Boot 4.2.1 + Maven

Use este padrão ao criar ou refatorar projetos Java modernos com Spring Boot:

## Versões e `pom.xml`
- Sempre herde `org.springframework.boot:spring-boot-starter-parent:4.2.1` (nunca use Spring Boot 3.1.x com JDK 25).
- Defina `<java.version>25</java.version>` e `<lombok.version>1.18.48</lombok.version>`.
- No Spring Boot 4, use os starters modulares:
  - Web MVC: `spring-boot-starter-webmvc` (não `spring-boot-starter-web`).
  - Testes: `spring-boot-starter-test` + `spring-boot-starter-webmvc-test` (`<scope>test</scope>`).
- Declare Lombok com `<scope>provided</scope>` E em `maven-compiler-plugin` `<annotationProcessorPaths>` com `<release>25</release>` e `<parameters>true</parameters>`.
- Exclua Lombok no `spring-boot-maven-plugin`.

## Jackson 3 (Spring Boot 4)
- `ObjectMapper`, `JsonNode`, `ObjectNode`, `JacksonException` ficam em `tools.jackson.databind.*` / `tools.jackson.core.*`.
- Anotações gerais (`@JsonProperty`, `@JsonInclude`, `@JsonIgnoreProperties`) continuam em `com.fasterxml.jackson.annotation.*`.

## Arquitetura Limpa
- Separe responsabilidades em pacotes claros: `controller`, `service`, `dto`, `exception`.
- Valide entradas e trate erros de domínio (ex.: divisão por zero, parâmetros inválidos) via `@RestControllerAdvice` retornando HTTP 400/404 com JSON estruturado.
- Mantenha controllers finos (apenas contrato HTTP) e lógica de negócio em classes `@Service`.

## Testes Obrigatórios
- Sempre crie ao menos:
  1. Testes unitários para a camada `service` (incluindo casos de borda e erros).
  2. Testes de integração/HTTP com `@SpringBootTest` + `@AutoConfigureMockMvc` (`org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`) verificando status HTTP e JSON de sucesso e erro.
- Nunca considere a etapa concluída se `mvn test` exibir `No tests to run` ou `Tests run: 0`.
