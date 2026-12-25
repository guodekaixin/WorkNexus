package com.worknexus.domain.event;

/**
 * 文档重构完成事件（FULL_PIPELINE 的 RECONSTRUCT 步骤完成）。
 */
public final class ReconstructFinishedEvent {

    private final Long taskId;
    private final Long documentId;

    public ReconstructFinishedEvent(Long taskId, Long documentId) {
        this.taskId = taskId;
        this.documentId = documentId;
    }

    public Long getTaskId() {
        return taskId;
    }

    public Long getDocumentId() {
        return documentId;
    }
}
