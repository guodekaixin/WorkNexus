package com.worknexus.domain.state;

import static java.util.Map.entry;

import java.util.Map;
import java.util.Set;

/**
 * 处理任务状态机（开发文档 4.1 节）。
 *
 * <p>合法迁移表是唯一事实来源：键=当前状态，值=允许转入的状态集合。
 * {@code DONE} 与 {@code FAILED} 为终态（无出边）。
 */
public enum TaskStatus {
    PENDING,
    PARSING,
    AGENT_RECONSTRUCTING,
    VALIDATING,
    CLASSIFYING,
    ARCHIVED,
    DONE,
    AGENT_HANDLING,
    MANUAL_REVIEW,
    FAILED;

    // 合法迁移表：键=当前状态，值=允许转入的状态集合（阶段 3）
    private static final Map<TaskStatus, Set<TaskStatus>> TRANSITIONS = Map.ofEntries(
            entry(PENDING, Set.of(PARSING, FAILED)),
            entry(PARSING, Set.of(AGENT_RECONSTRUCTING, CLASSIFYING, FAILED)), // 两模式分叉
            entry(AGENT_RECONSTRUCTING, Set.of(VALIDATING, AGENT_HANDLING, FAILED)),
            entry(VALIDATING, Set.of(CLASSIFYING, AGENT_RECONSTRUCTING, MANUAL_REVIEW)), // ERROR 回重构
            entry(CLASSIFYING, Set.of(ARCHIVED, MANUAL_REVIEW)),
            entry(AGENT_HANDLING, Set.of(VALIDATING, MANUAL_REVIEW)),
            entry(ARCHIVED, Set.of(DONE)),
            entry(MANUAL_REVIEW, Set.of(ARCHIVED, FAILED)),
            entry(DONE, Set.of()),
            entry(FAILED, Set.of()) // 终态，重试走新建 task
    );

    public boolean canTransitionTo(TaskStatus next) {
        if (next == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, Set.of()).contains(next);
    }
}
