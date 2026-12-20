package com.devbuddy.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class UserInteractionServiceTest {

    @Test
    void resolvesManuallyBeforeTimeout() throws Exception {
        EventBusService eventBus = new EventBusService();
        UserInteractionService service = new UserInteractionService(eventBus);

        CompletableFuture<UserInteractionService.InteractionResponse> future = CompletableFuture.supplyAsync(() ->
                service.requestInteraction(
                        "s1",
                        "architect",
                        new UserInteractionService.InteractionRequest(
                                "clarification",
                                "Escolha",
                                "Contexto",
                                "Qual opção?",
                                List.of(
                                        new UserInteractionService.InteractionOption("a", "Opção A", "impacto A", true),
                                        new UserInteractionService.InteractionOption("b", "Opção B", "impacto B", false)
                                ),
                                "A é mais simples",
                                List.of(),
                                "a",
                                30
                        ),
                        new CancellationToken()
                )
        );

        String interactionId = awaitInteractionId(eventBus, "s1");
        boolean resolved = service.resolve("s1", interactionId, "b", "preferencia minha");
        assertThat(resolved).isTrue();

        UserInteractionService.InteractionResponse resp = future.get(3, TimeUnit.SECONDS);
        assertThat(resp.timedOut()).isFalse();
        assertThat(resp.cancelled()).isFalse();
        assertThat(resp.selectedOptionId()).isEqualTo("b");
        assertThat(resp.selectedLabel()).isEqualTo("Opção B");
        assertThat(resp.customText()).isEqualTo("preferencia minha");
    }

    @Test
    void autoTimeoutSelectsRecommendedOption() throws Exception {
        EventBusService eventBus = new EventBusService();
        UserInteractionService service = new UserInteractionService(eventBus);

        UserInteractionService.InteractionResponse resp = service.requestInteraction(
                "s2",
                "architect",
                new UserInteractionService.InteractionRequest(
                        "clarification",
                        "Timeout Test",
                        "",
                        "Pergunta?",
                        List.of(
                                new UserInteractionService.InteractionOption("a", "Alternativa", "", false),
                                new UserInteractionService.InteractionOption("rec", "Recomendada", "", true)
                        ),
                        "",
                        List.of(),
                        null,
                        1
                ),
                new CancellationToken()
        );

        assertThat(resp.timedOut()).isTrue();
        assertThat(resp.selectedOptionId()).isEqualTo("rec");
        assertThat(resp.selectedLabel()).isEqualTo("Recomendada");
    }

    @Test
    void pauseTimerPreventsAutoTimeoutUntilResolved() throws Exception {
        EventBusService eventBus = new EventBusService();
        UserInteractionService service = new UserInteractionService(eventBus);

        CompletableFuture<UserInteractionService.InteractionResponse> future = CompletableFuture.supplyAsync(() ->
                service.requestInteraction(
                        "s3",
                        "designer-ux",
                        new UserInteractionService.InteractionRequest(
                                "visual_review",
                                "Visual",
                                "",
                                "Aprova?",
                                List.of(
                                        new UserInteractionService.InteractionOption("approve", "Aprovar", "", true),
                                        new UserInteractionService.InteractionOption("apply", "Ajustar", "", false)
                                ),
                                "",
                                List.of(),
                                "approve",
                                1
                        ),
                        new CancellationToken()
                )
        );

        String interactionId = awaitInteractionId(eventBus, "s3");
        assertThat(service.pauseTimer("s3", interactionId)).isTrue();
        Thread.sleep(1300);
        assertThat(future.isDone()).isFalse();

        assertThat(service.resolve("s3", interactionId, "apply", "")).isTrue();
        UserInteractionService.InteractionResponse resp = future.get(3, TimeUnit.SECONDS);
        assertThat(resp.timedOut()).isFalse();
        assertThat(resp.selectedOptionId()).isEqualTo("apply");
    }

    @Test
    void negativeTimeoutReturnsDefaultImmediately() {
        EventBusService eventBus = new EventBusService();
        UserInteractionService service = new UserInteractionService(eventBus);

        UserInteractionService.InteractionResponse resp = service.requestInteraction(
                "s4",
                "main",
                new UserInteractionService.InteractionRequest(
                        "clarification",
                        "Disabled",
                        "",
                        "Pergunta?",
                        List.of(new UserInteractionService.InteractionOption("def", "Default", "", true)),
                        "",
                        List.of(),
                        "def",
                        -1
                ),
                new CancellationToken()
        );

        assertThat(resp.interactionId()).isEqualTo("auto-disabled");
        assertThat(resp.timedOut()).isTrue();
        assertThat(resp.selectedOptionId()).isEqualTo("def");
    }

    private String awaitInteractionId(EventBusService eventBus, String sessionId) throws InterruptedException {
        AtomicReference<String> idRef = new AtomicReference<>();
        for (int i = 0; i < 40; i++) {
            for (AgentEvent ev : eventBus.getHistory(sessionId)) {
                if ("interaction_required".equals(ev.getType()) && ev.getData() != null) {
                    Object id = ev.getData().get("interactionId");
                    if (id != null && !id.toString().isBlank()) {
                        idRef.set(id.toString());
                        break;
                    }
                }
            }
            if (idRef.get() != null) {
                return idRef.get();
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for interaction_required event");
    }
}
