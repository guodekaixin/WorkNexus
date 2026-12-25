package com.worknexus.domain.event;

import java.time.LocalDateTime;

/**
 * 任务书分派逾期事件。
 */
public final class TaskOverdueEvent {

    private final Long assignmentId;
    private final Long assigneeId;
    private final String title;
    private final LocalDateTime dueAt;

    public TaskOverdueEvent(
            Long assignmentId, Long assigneeId, String title, LocalDateTime dueAt) {
        this.assignmentId = assignmentId;
        this.assigneeId = assigneeId;
        this.title = title;
        this.dueAt = dueAt;
    }

    public Long getAssignmentId() {
        return assignmentId;
    }

    public Long getAssigneeId() {
        return assigneeId;
    }

    public String getTitle() {
        return title;
    }

    public LocalDateTime getDueAt() {
        return dueAt;
    }
}
