package com.worknexus.domain.state;

import java.util.Objects;

/**
 * 统一状态迁移入口：合法迁移更新状态；非法迁移记录审计、保持原状态并抛
 * {@link IllegalTransitionException}。
 *
 * <p>纯 Java 实现，审计记录器通过构造器注入，便于单元测试替换为 fake。
 */
public class TaskStateMachine {

    /**
     * 非法迁移审计记录器（轻量接口，默认 no-op）。
     */
    @FunctionalInterface
    public interface TransitionAuditLogger {

        /**
         * 记录一次被拒绝的非法迁移。
         *
         * @param operator 操作人
         * @param taskId   任务 ID
         * @param from     迁移前状态
         * @param to       试图迁入的状态
         */
        void record(String operator, Long taskId, TaskStatus from, TaskStatus to);
    }

    /** 默认 no-op 审计记录器。 */
    public static final TransitionAuditLogger NO_OP_AUDIT_LOGGER = (operator, taskId, from, to) -> {
        // no-op
    };

    private final TransitionAuditLogger auditLogger;

    public TaskStateMachine() {
        this(NO_OP_AUDIT_LOGGER);
    }

    public TaskStateMachine(TransitionAuditLogger auditLogger) {
        this.auditLogger = Objects.requireNonNullElse(auditLogger, NO_OP_AUDIT_LOGGER);
    }

    /**
     * 尝试将任务迁移到下一状态。
     *
     * @throws IllegalTransitionException 当前状态不允许迁移到 {@code next} 时抛出；
     *                                   抛出前记录审计，任务状态保持不变
     */
    public void transition(ProcessTask task, TaskStatus next, String operator) {
        Objects.requireNonNull(task, "task must not be null");
        TaskStatus current = task.getStatus();
        if (next == null || !current.canTransitionTo(next)) {
            auditLogger.record(operator, task.getId(), current, next);
            throw new IllegalTransitionException(current, next);
        }
        task.setStatus(next);
    }
}
