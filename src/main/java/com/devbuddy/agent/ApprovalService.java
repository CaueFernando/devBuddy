package com.devbuddy.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

/**
 * Coordinates human-in-the-loop approval gates for sensitive tool calls such as shell commands.
 */
@Service
@RequiredArgsConstructor
public class ApprovalService {

    private final EventBusService eventBusService;
    private final Map<String, PendingApproval> pendingApprovals = new ConcurrentHashMap<>();

    private record PendingApproval(String sessionId, CompletableFuture<ApprovalDecision> future) {
    }

    /**
     * Emits an {@code approval_required} event and blocks the calling virtual thread
     * until the user approves, rejects, or cancels the run.
     */
    public ApprovalDecision requestApproval(
            String sessionId,
            String agentName,
            String toolName,
            String description,
            String argumentsJson,
            CancellationToken cancel
    ) {
        String approvalId = UUID.randomUUID().toString();
        CompletableFuture<ApprovalDecision> future = new CompletableFuture<>();
        pendingApprovals.put(approvalId, new PendingApproval(sessionId, future));

        if (cancel != null) {
            cancel.onCancel(() -> {
                PendingApproval removed = pendingApprovals.remove(approvalId);
                if (removed != null) {
                    removed.future().complete(new ApprovalDecision(false, "Execução cancelada pelo usuário."));
                }
            });
        }

        eventBusService.emit(sessionId, agentName, "approval_required", Map.of(
                "approvalId", approvalId,
                "toolName", toolName,
                "description", description == null ? "" : description,
                "arguments", argumentsJson == null ? "{}" : argumentsJson
        ));

        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pendingApprovals.remove(approvalId);
            return new ApprovalDecision(false, "Aguardando aprovação foi interrompido.");
        } catch (ExecutionException e) {
            pendingApprovals.remove(approvalId);
            return new ApprovalDecision(false, "Erro ao processar aprovação: " + e.getMessage());
        }
    }

    public boolean resolve(String sessionId, String approvalId, boolean approved, String reason) {
        PendingApproval pending = pendingApprovals.get(approvalId);
        if (pending == null || !pending.sessionId().equals(sessionId)) {
            return false;
        }
        pendingApprovals.remove(approvalId);
        pending.future().complete(new ApprovalDecision(approved, reason));
        eventBusService.emit(sessionId, "main", "approval_resolved", Map.of(
                "approvalId", approvalId,
                "approved", approved,
                "reason", reason == null ? "" : reason
        ));
        return true;
    }

    public void cancelAllForSession(String sessionId) {
        pendingApprovals.entrySet().removeIf(entry -> {
            if (entry.getValue().sessionId().equals(sessionId)) {
                entry.getValue().future().complete(new ApprovalDecision(false, "Sessão cancelada."));
                return true;
            }
            return false;
        });
    }
}
