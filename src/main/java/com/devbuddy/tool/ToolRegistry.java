package com.devbuddy.tool;

import com.devbuddy.llm.dto.ToolSpec;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Registry of all available {@link AgentTool} beans, with filtering for subagent roles.
 */
@Component
public class ToolRegistry {

    private final Map<String, AgentTool> toolsByName = new LinkedHashMap<>();

    public ToolRegistry(List<AgentTool> tools) {
        for (AgentTool tool : tools) {
            toolsByName.put(tool.getName(), tool);
        }
    }

    public Optional<AgentTool> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(toolsByName.get(name.trim()));
    }

    public Collection<AgentTool> allTools() {
        return toolsByName.values();
    }

    public List<ToolSpec> getToolSpecs(boolean readOnlyOnly, boolean allowDelegation) {
        return getToolSpecs(readOnlyOnly, allowDelegation, true);
    }

    public List<ToolSpec> getToolSpecs(boolean readOnlyOnly, boolean allowDelegation, boolean allowWeb) {
        return getToolSpecs(readOnlyOnly, allowDelegation, allowWeb, !readOnlyOnly);
    }

    public List<ToolSpec> getToolSpecs(
            boolean readOnlyOnly,
            boolean allowDelegation,
            boolean allowWeb,
            boolean allowPlanUpdates
    ) {
        return toolsByName.values().stream()
                .filter(tool -> !readOnlyOnly || tool.isReadOnly())
                .filter(tool -> allowDelegation || !"delegate_subagent".equals(tool.getName()))
                .filter(tool -> (allowPlanUpdates && !readOnlyOnly) || !"update_plan".equals(tool.getName()))
                .filter(tool -> allowWeb || !tool.isWebTool())
                .map(AgentTool::toToolSpec)
                .toList();
    }

    public Set<String> getToolNames(boolean readOnlyOnly, boolean allowDelegation) {
        return getToolNames(readOnlyOnly, allowDelegation, true);
    }

    public Set<String> getToolNames(boolean readOnlyOnly, boolean allowDelegation, boolean allowWeb) {
        return getToolNames(readOnlyOnly, allowDelegation, allowWeb, !readOnlyOnly);
    }

    public Set<String> getToolNames(
            boolean readOnlyOnly,
            boolean allowDelegation,
            boolean allowWeb,
            boolean allowPlanUpdates
    ) {
        return toolsByName.values().stream()
                .filter(tool -> !readOnlyOnly || tool.isReadOnly())
                .filter(tool -> allowDelegation || !"delegate_subagent".equals(tool.getName()))
                .filter(tool -> (allowPlanUpdates && !readOnlyOnly) || !"update_plan".equals(tool.getName()))
                .filter(tool -> allowWeb || !tool.isWebTool())
                .map(AgentTool::getName)
                .collect(Collectors.toSet());
    }
}
