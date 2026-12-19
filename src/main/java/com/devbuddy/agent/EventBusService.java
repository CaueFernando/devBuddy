package com.devbuddy.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages SSE subscribers per session and retains a bounded history of recent events
 * so browser refreshes can replay the active timeline.
 */
@Slf4j
@Service
public class EventBusService {

    private static final int MAX_HISTORY_PER_SESSION = 300;

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emittersBySession = new ConcurrentHashMap<>();
    private final Map<String, Deque<AgentEvent>> historyBySession = new ConcurrentHashMap<>();

    public SseEmitter subscribe(String sessionId) {
        SseEmitter emitter = new SseEmitter(0L);
        CopyOnWriteArrayList<SseEmitter> list = emittersBySession.computeIfAbsent(
                sessionId, ignored -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        emitter.onCompletion(() -> list.remove(emitter));
        emitter.onTimeout(() -> {
            emitter.complete();
            list.remove(emitter);
        });
        emitter.onError(ex -> list.remove(emitter));

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("sessionId", sessionId)));
        } catch (IOException e) {
            list.remove(emitter);
        }
        return emitter;
    }

    public AgentEvent emit(String sessionId, String agentName, String type, Map<String, Object> data) {
        AgentEvent event = AgentEvent.builder()
                .id(UUID.randomUUID().toString())
                .type(type)
                .sessionId(sessionId)
                .agentName(agentName == null ? "main" : agentName)
                .timestamp(Instant.now())
                .data(data == null ? Collections.emptyMap() : data)
                .build();

        recordHistory(sessionId, event);
        dispatchToEmitters(sessionId, event);
        return event;
    }

    public List<AgentEvent> getHistory(String sessionId) {
        Deque<AgentEvent> deque = historyBySession.get(sessionId);
        if (deque == null) {
            return List.of();
        }
        return new ArrayList<>(deque);
    }

    public void restoreHistory(String sessionId, List<AgentEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        Deque<AgentEvent> deque = new ConcurrentLinkedDeque<>();
        int start = Math.max(0, events.size() - MAX_HISTORY_PER_SESSION);
        for (int i = start; i < events.size(); i++) {
            deque.addLast(events.get(i));
        }
        historyBySession.put(sessionId, deque);
    }

    public void clearSession(String sessionId) {
        historyBySession.remove(sessionId);
        CopyOnWriteArrayList<SseEmitter> emitters = emittersBySession.remove(sessionId);
        if (emitters != null) {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // Ignore already-closed emitters.
                }
            }
        }
    }

    private void recordHistory(String sessionId, AgentEvent event) {
        // Skip storing high-frequency progress/delta events; assistant_done / reasoning_done hold full text.
        String type = event.getType();
        if ("content_delta".equals(type)
                || "reasoning_delta".equals(type)
                || "generation_progress".equals(type)
                || "tool_streaming".equals(type)
                || "operation_status".equals(type)) {
            return;
        }
        Deque<AgentEvent> deque = historyBySession.computeIfAbsent(
                sessionId, ignored -> new ConcurrentLinkedDeque<>());
        deque.addLast(event);
        while (deque.size() > MAX_HISTORY_PER_SESSION) {
            deque.pollFirst();
        }
    }

    private void dispatchToEmitters(String sessionId, AgentEvent event) {
        CopyOnWriteArrayList<SseEmitter> emitters = emittersBySession.get(sessionId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .id(event.getId())
                        .name(event.getType())
                        .data(event));
            } catch (Exception e) {
                emitters.remove(emitter);
            }
        }
    }
}
