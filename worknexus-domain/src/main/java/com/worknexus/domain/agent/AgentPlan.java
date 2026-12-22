package com.worknexus.domain.agent;

import java.util.List;

/**
 * 模型生成的 Agent 执行计划：最大步数与有序步骤（工具名）列表。
 */
public record AgentPlan(int maxSteps, List<String> steps) {

    public AgentPlan {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
