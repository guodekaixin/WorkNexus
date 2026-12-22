package com.worknexus.infra.imports;

import com.worknexus.domain.imports.DocumentImportedEvent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 事务提交后记录最近导入事件到内存，供后续阶段查证；本阶段不触发流水线。
 */
@Component
public class DocumentImportedRecorder {

    private final List<DocumentImportedEvent> events = new CopyOnWriteArrayList<>();

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDocumentImported(DocumentImportedEvent event) {
        events.add(event);
    }

    public List<DocumentImportedEvent> getEvents() {
        return List.copyOf(events);
    }

    public DocumentImportedEvent getLastEvent() {
        if (events.isEmpty()) {
            return null;
        }
        return events.get(events.size() - 1);
    }

    public void clear() {
        events.clear();
    }
}
