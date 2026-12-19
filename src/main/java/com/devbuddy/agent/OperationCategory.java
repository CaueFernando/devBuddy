package com.devbuddy.agent;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * High-level operation categories displayed in the live focus bar and tool timeline cards.
 */
@Getter
@RequiredArgsConstructor
public enum OperationCategory {
    INFERENCE("Inferência", "⚡"),
    PLANNING("Planejamento", "📋"),
    INSPECTING("Investigação", "🔍"),
    EDITING("Edição de Código", "✏️"),
    EXECUTING("Execução", "⚙️"),
    DELEGATING("Subagente", "🤖"),
    COMPACTING("Compactação", "🗜️"),
    APPROVAL("Aprovação", "⚠️"),
    RECOVERY("Recuperação", "🔄");

    private final String label;
    private final String icon;
}
