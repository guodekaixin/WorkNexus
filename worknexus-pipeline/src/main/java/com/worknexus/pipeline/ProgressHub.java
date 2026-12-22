package com.worknexus.pipeline;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

/**
 * 流水线进度推送：按 taskId 维护 SSE 订阅者，发布失败时移除订阅者。
 */
@Component
public class ProgressHub {

    private final ConcurrentHashMap<Long, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SseEmitter subscribe(Long taskId) {
        SseEmitter emitter = (SseEmitter) createEmitter();
        subscribers.computeIfAbsent(taskId, key -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(taskId, emitter));
        emitter.onTimeout(() -> {
            remove(taskId, emitter);
            emitter.complete();
        });
        emitter.onError(error -> remove(taskId, emitter));
        return emitter;
    }

    public void publish(Long taskId, String step, int pct) {
        List<SseEmitter> emitters = subscribers.get(taskId);
        if (emitters == null) {
            return;
        }
        String payload = objectMapper.writeValueAsString(Map.of("step", step, "pct", pct));
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("progress").data(payload));
            } catch (Exception ex) {
                remove(taskId, emitter);
            }
        }
    }

    protected Object createEmitter() {
        return new SseEmitter(0L);
    }

    private void remove(Long taskId, SseEmitter emitter) {
        List<SseEmitter> emitters = subscribers.get(taskId);
        if (emitters != null) {
            emitters.remove(emitter);
            if (emitters.isEmpty()) {
                subscribers.remove(taskId, emitters);
            }
        }
    }
}
