package com.devbuddy.agent;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Centralized Human-in-the-Loop interaction service with configurable timeout fallback
 * to the recommended option so autonomous runs never hang indefinitely.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserInteractionService {

    public record InteractionOption(String id, String label, String impact, boolean recommended) {
    }

    public record InteractionRequest(
            String stage,
            String title,
            String context,
            String question,
            List<InteractionOption> options,
            String recommendationReason,
            List<String> images,
            String defaultOptionId,
            int timeoutSeconds,
            Map<String, Object> metadata
    ) {
        public InteractionRequest(
                String stage,
                String title,
                String context,
                String question,
                List<InteractionOption> options,
                String recommendationReason,
                List<String> images,
                String defaultOptionId,
                int timeoutSeconds
        ) {
            this(stage, title, context, question, options, recommendationReason, images, defaultOptionId, timeoutSeconds, Map.of());
        }
    }

    public record InteractionResponse(
            String interactionId,
            String selectedOptionId,
            String selectedLabel,
            String customText,
            boolean timedOut,
            boolean cancelled
    ) {
    }

    private static final class PendingInteraction {
        final String sessionId;
        final List<InteractionOption> options;
        final InteractionOption defaultOption;
        final CompletableFuture<InteractionResponse> future;
        final AtomicBoolean timerPaused = new AtomicBoolean(false);
        volatile ScheduledFuture<?> timeoutTask;

        PendingInteraction(
                String sessionId,
                List<InteractionOption> options,
                InteractionOption defaultOption,
                CompletableFuture<InteractionResponse> future
        ) {
            this.sessionId = sessionId;
            this.options = options;
            this.defaultOption = defaultOption;
            this.future = future;
        }

        void cancelTimeout() {
            ScheduledFuture<?> task = timeoutTask;
            if (task != null) {
                task.cancel(false);
            }
        }
    }

    private final EventBusService eventBusService;
    private final Map<String, PendingInteraction> pendingInteractions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "devbuddy-hitl-timer");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }

    public InteractionResponse requestInteraction(
            String sessionId,
            String agentName,
            InteractionRequest request,
            CancellationToken cancel
    ) {
        List<InteractionOption> safeOptions = (request.options() == null || request.options().isEmpty())
                ? List.of(new InteractionOption("continue", "Continuar (Recomendada)", "", true))
                : List.copyOf(request.options());
        InteractionOption defaultOpt = resolveDefaultOption(safeOptions, request.defaultOptionId());

        if (request.timeoutSeconds() < 0) {
            return new InteractionResponse(
                    "auto-disabled",
                    defaultOpt.id(),
                    defaultOpt.label(),
                    "",
                    true,
                    false
            );
        }

        String interactionId = UUID.randomUUID().toString();
        CompletableFuture<InteractionResponse> future = new CompletableFuture<>();
        PendingInteraction pending = new PendingInteraction(sessionId, safeOptions, defaultOpt, future);
        pendingInteractions.put(interactionId, pending);

        if (cancel != null) {
            cancel.onCancel(() -> {
                PendingInteraction removed = pendingInteractions.remove(interactionId);
                if (removed != null) {
                    removed.cancelTimeout();
                    removed.future.complete(new InteractionResponse(
                            interactionId,
                            removed.defaultOption.id(),
                            removed.defaultOption.label(),
                            "",
                            false,
                            true
                    ));
                }
            });
        }

        int timeoutSeconds = request.timeoutSeconds();
        long expiresAtEpochMs = timeoutSeconds > 0
                ? System.currentTimeMillis() + (timeoutSeconds * 1000L)
                : 0L;

        if (timeoutSeconds > 0) {
            pending.timeoutTask = scheduler.schedule(() -> {
                if (pending.timerPaused.get()) {
                    return;
                }
                PendingInteraction removed = pendingInteractions.remove(interactionId);
                if (removed == null) {
                    return;
                }
                InteractionResponse timeoutResponse = new InteractionResponse(
                        interactionId,
                        removed.defaultOption.id(),
                        removed.defaultOption.label(),
                        "",
                        true,
                        false
                );
                if (removed.future.complete(timeoutResponse)) {
                    emitResolved(sessionId, timeoutResponse);
                }
            }, timeoutSeconds, TimeUnit.SECONDS);
        }

        List<Map<String, Object>> wireOptions = new ArrayList<>(safeOptions.size());
        for (InteractionOption opt : safeOptions) {
            Map<String, Object> optMap = new LinkedHashMap<>();
            optMap.put("id", opt.id() == null ? "" : opt.id());
            optMap.put("label", opt.label() == null ? "" : opt.label());
            optMap.put("impact", opt.impact() == null ? "" : opt.impact());
            optMap.put("recommended", opt.recommended());
            wireOptions.add(optMap);
        }

        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("interactionId", interactionId);
        eventData.put("stage", request.stage() == null ? "" : request.stage());
        eventData.put("title", request.title() == null ? "Decisão necessária" : request.title());
        eventData.put("context", request.context() == null ? "" : request.context());
        eventData.put("question", request.question() == null ? "" : request.question());
        eventData.put("options", wireOptions);
        eventData.put("recommendationReason", request.recommendationReason() == null ? "" : request.recommendationReason());
        if (request.images() != null && !request.images().isEmpty()) {
            eventData.put("images", List.copyOf(request.images()));
        }
        if (request.metadata() != null && !request.metadata().isEmpty()) {
            eventData.put("metadata", new LinkedHashMap<>(request.metadata()));
        }
        eventData.put("defaultOptionId", defaultOpt.id());
        eventData.put("timeoutSeconds", timeoutSeconds);
        eventData.put("expiresAtEpochMs", expiresAtEpochMs);

        eventBusService.emit(sessionId, agentName == null ? "main" : agentName, "interaction_required", eventData);

        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pending.cancelTimeout();
            pendingInteractions.remove(interactionId);
            return new InteractionResponse(interactionId, defaultOpt.id(), defaultOpt.label(), "", false, true);
        } catch (ExecutionException e) {
            pending.cancelTimeout();
            pendingInteractions.remove(interactionId);
            log.warn("Error awaiting user interaction {}: {}", interactionId, e.getMessage());
            return new InteractionResponse(interactionId, defaultOpt.id(), defaultOpt.label(), "", true, false);
        }
    }

    public boolean pauseTimer(String sessionId, String interactionId) {
        PendingInteraction pending = pendingInteractions.get(interactionId);
        if (pending == null || !pending.sessionId.equals(sessionId)) {
            return false;
        }
        if (pending.timerPaused.compareAndSet(false, true)) {
            pending.cancelTimeout();
            eventBusService.emit(sessionId, "main", "interaction_timer_paused", Map.of(
                    "interactionId", interactionId
            ));
        }
        return true;
    }

    public boolean resolve(String sessionId, String interactionId, String selectedOptionId, String customText) {
        PendingInteraction pending = pendingInteractions.get(interactionId);
        if (pending == null || !pending.sessionId.equals(sessionId)) {
            return false;
        }
        if (!pendingInteractions.remove(interactionId, pending)) {
            return false;
        }
        pending.cancelTimeout();

        String safeCustom = customText == null ? "" : customText.trim();
        String safeOptionId = selectedOptionId == null ? "" : selectedOptionId.trim();
        InteractionOption matched = null;
        if (!safeOptionId.isEmpty()) {
            for (InteractionOption opt : pending.options) {
                if (safeOptionId.equals(opt.id())) {
                    matched = opt;
                    break;
                }
            }
        }

        String resolvedId;
        String resolvedLabel;
        if (matched != null) {
            resolvedId = matched.id();
            resolvedLabel = matched.label();
        } else if (!safeCustom.isEmpty()) {
            resolvedId = "custom";
            resolvedLabel = "Resposta personalizada";
        } else {
            resolvedId = pending.defaultOption.id();
            resolvedLabel = pending.defaultOption.label();
        }

        InteractionResponse response = new InteractionResponse(
                interactionId,
                resolvedId,
                resolvedLabel,
                safeCustom,
                false,
                false
        );
        pending.future.complete(response);
        emitResolved(sessionId, response);
        return true;
    }

    public void cancelAllForSession(String sessionId) {
        pendingInteractions.entrySet().removeIf(entry -> {
            PendingInteraction pending = entry.getValue();
            if (pending.sessionId.equals(sessionId)) {
                pending.cancelTimeout();
                pending.future.complete(new InteractionResponse(
                        entry.getKey(),
                        pending.defaultOption.id(),
                        pending.defaultOption.label(),
                        "",
                        false,
                        true
                ));
                return true;
            }
            return false;
        });
    }

    private void emitResolved(String sessionId, InteractionResponse response) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("interactionId", response.interactionId());
        payload.put("selectedOptionId", response.selectedOptionId() == null ? "" : response.selectedOptionId());
        payload.put("selectedLabel", response.selectedLabel() == null ? "" : response.selectedLabel());
        payload.put("customText", response.customText() == null ? "" : response.customText());
        payload.put("timedOut", response.timedOut());
        payload.put("cancelled", response.cancelled());
        eventBusService.emit(sessionId, "main", "interaction_resolved", payload);
    }

    private InteractionOption resolveDefaultOption(List<InteractionOption> options, String requestedDefaultId) {
        if (requestedDefaultId != null && !requestedDefaultId.isBlank()) {
            for (InteractionOption opt : options) {
                if (requestedDefaultId.equals(opt.id())) {
                    return opt;
                }
            }
        }
        for (InteractionOption opt : options) {
            if (opt.recommended()) {
                return opt;
            }
        }
        return options.getFirst();
    }
}
