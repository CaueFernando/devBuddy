package com.devbuddy.tool.impl;

import com.devbuddy.skills.SkillService;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Read-only tool that lets the model load full skill guides and companion reference files
 * on demand using Progressive Disclosure.
 */
@Component
@RequiredArgsConstructor
public class ReadSkillTool implements AgentTool {

    private final SkillService skillService;

    @Override
    public String getName() {
        return "read_skill";
    }

    @Override
    public String getDescription() {
        return "Carrega as instruções completas de uma skill do catálogo (ou um arquivo auxiliar dela, como REFERENCE.md) sob demanda quando relevante para a tarefa.";
    }

    @Override
    public boolean isReadOnly() {
        return true;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "skill_id", Map.of(
                                "type", "string",
                                "description", "ID exato da skill listada no catálogo (ex.: frontend-design, webapp-testing, pdf)."
                        ),
                        "file", Map.of(
                                "type", "string",
                                "description", "Caminho relativo opcional de um arquivo auxiliar dentro da pasta da skill (ex.: REFERENCE.md)."
                        )
                ),
                "required", List.of("skill_id")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String skillId = arguments.path("skill_id").asString("").trim();
        if (skillId.isEmpty()) {
            return ToolResult.error("Parâmetro obrigatório 'skill_id' não informado.");
        }
        String file = arguments.path("file").asString("").trim();
        SkillService.SkillReadResult result = skillService.readSkill(skillId, file);
        if (!result.success()) {
            return ToolResult.error(result.error());
        }
        return ToolResult.ok(result.content());
    }
}
