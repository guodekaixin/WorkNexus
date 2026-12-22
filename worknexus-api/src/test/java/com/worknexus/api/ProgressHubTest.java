package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.pipeline.ProgressHub;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public class ProgressHubTest {

    @Test
    void shouldDeliverEventAfterSubscribeAndPublish() {
        RecordingProgressHub hub = new RecordingProgressHub();
        RecordingEmitter emitter = new RecordingEmitter();
        hub.nextEmitter = emitter;

        SseEmitter subscribed = hub.subscribe(42L);
        hub.publish(42L, "PARSE", 20);

        assertSame(emitter, subscribed);
        assertEquals(1, emitter.sendCount);
        String joined = String.join("\n", emitter.events);
        assertTrue(joined.contains("PARSE"), joined);
        assertTrue(joined.contains("\"pct\":20"), joined);
    }

    public static final class RecordingProgressHub extends ProgressHub {

        private RecordingEmitter nextEmitter;

        @Override
        protected Object createEmitter() {
            return nextEmitter;
        }
    }

    public static final class RecordingEmitter extends SseEmitter {

        private final List<String> events = new ArrayList<>();
        private int sendCount;

        @Override
        public void send(SseEventBuilder builder) {
            sendCount++;
            for (var entry : builder.build()) {
                events.add(String.valueOf(entry.getData()));
            }
        }
    }
}
