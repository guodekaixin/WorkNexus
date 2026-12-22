package com.worknexus.domain.state;

/**
 * 尝试执行状态机不允许的迁移时抛出。抛出后任务保持原状态不变。
 */
public class IllegalTransitionException extends RuntimeException {

    private final TaskStatus from;
    private final TaskStatus to;

    public IllegalTransitionException(TaskStatus from, TaskStatus to) {
        super("Illegal task status transition: " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public TaskStatus getFrom() {
        return from;
    }

    public TaskStatus getTo() {
        return to;
    }
}
