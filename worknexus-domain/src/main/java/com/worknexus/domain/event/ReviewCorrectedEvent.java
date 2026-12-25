package com.worknexus.domain.event;

/**
 * 人工复核改判事件。
 */
public final class ReviewCorrectedEvent {

    private final Long reviewId;
    private final Long documentId;
    private final Long correctedCategoryId;

    public ReviewCorrectedEvent(Long reviewId, Long documentId, Long correctedCategoryId) {
        this.reviewId = reviewId;
        this.documentId = documentId;
        this.correctedCategoryId = correctedCategoryId;
    }

    public Long getReviewId() {
        return reviewId;
    }

    public Long getDocumentId() {
        return documentId;
    }

    public Long getCorrectedCategoryId() {
        return correctedCategoryId;
    }
}
