package com.worknexus.domain.event;

/**
 * 文档分类完成事件（规则命中、模型命中或流水线 CLASSIFY 完成）。
 */
public final class ClassifiedEvent {

    private final Long taskId;
    private final Long documentId;
    private final Long categoryId;
    private final String basisType;
    private final double confidence;

    public ClassifiedEvent(
            Long taskId,
            Long documentId,
            Long categoryId,
            String basisType,
            double confidence) {
        this.taskId = taskId;
        this.documentId = documentId;
        this.categoryId = categoryId;
        this.basisType = basisType;
        this.confidence = confidence;
    }

    public Long getTaskId() {
        return taskId;
    }

    public Long getDocumentId() {
        return documentId;
    }

    public Long getCategoryId() {
        return categoryId;
    }

    public String getBasisType() {
        return basisType;
    }

    public double getConfidence() {
        return confidence;
    }
}
