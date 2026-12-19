package com.devbuddy.tool.impl;

import com.devbuddy.agent.EventBusService;
import com.devbuddy.agent.PlanStep;
import com.devbuddy.tool.AgentTool;
import com.devbuddy.tool.ToolContext;
import com.devbuddy.tool.ToolResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Updates the session's live task checklist and notifies the UI over SSE.
 */
@Component
@RequiredArgsConstructor
public class UpdatePlanTool implements AgentTool {

    private final EventBusService eventBusService;

    @Override
    public String getName() {
        return "update_plan";
    }

    @Override
    public String getDescription() {
        return "Atualiza a lista de passos (checklist) do plano atual na interface. Use status: 'pending', 'in_progress', 'done', 'failed' ou 'skipped'.";
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "steps", Map.of(
                                "type", "array",
                                "description", "Lista ordenada de etapas do plano.",
                                "items", Map.of(
                                        "type", "object",
                                        "properties", Map.of(
                                                "title", Map.of("type", "string"),
                                                "status", Map.of(
                                                        "type", "string",
                                                        "enum", List.of("pending", "in_progress", "done", "failed", "skipped")
                                                )
                                        ),
                                        "required", List.of("title", "status")
                                )
                        )
                ),
                "required", List.of("steps")
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        JsonNode stepsNode = arguments.get("steps");
        if (stepsNode == null || !stepsNode.isArray()) {
            return ToolResult.error("Parâmetro 'steps' deve ser um array de objetos {title, status}.");
        }

        List<PlanStep> plan = new ArrayList<>();
        for (JsonNode node : stepsNode) {
            String title = node.path("title").asString("").trim();
            String status = node.path("status").asString("pending").trim();
            if (!title.isEmpty()) {
                plan.add(PlanStep.builder().title(title).status(status).build());
            }
        }

        if (context.getSession() != null) {
            context.getSession().setPlan(plan);
            eventBusService.emit(
                    context.getSession().getId(),
                    context.getAgentName(),
                    "plan_updated",
                    Map.of("steps", plan)
            );
        }

        return ToolResult.ok("Plano atualizado com " + plan.size() + " etapa(s).");
    }
}
