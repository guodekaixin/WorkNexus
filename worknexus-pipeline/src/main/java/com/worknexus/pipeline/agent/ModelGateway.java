package com.worknexus.pipeline.agent;

import com.worknexus.domain.agent.AgentPlan;
import com.worknexus.domain.agent.Thought;
import java.util.List;

/**
 * 模型网关抽象：当前由离线确定性桩 {@link StubModelGateway} 实现，
 * 后续可无缝切换 DeepSeek / Qwen / vLLM。
 */
public interface ModelGateway {

    /**
     * 生成执行计划。
     *
     * @param prompt          场景上下文（触发原因、任务、文档摘要等）
     * @param toolDescriptors 已注册工具描述列表
     * @return 执行计划（桩固定 maxSteps=8）
     */
    AgentPlan plan(String prompt, List<String> toolDescriptors);

    /**
     * 单步 ReAct 思考：选择工具并给出工具入参 JSON。
     *
     * @param context 当前步骤上下文
     * @return thought（工具名 + 入参 JSON）
     */
    Thought think(String context);

    /**
     * 智能分类兜底：规则未命中时由模型给出候选类目。
     *
     * @param prompt  分类上下文（文档文本、doc_type 等）
     * @param docType 文档类型
     * @return 分类结果；无把握时 categoryId=null、confidence=0
     */
    ClassifyResult classify(String prompt, String docType);

    /**
     * 分类结果：categoryId、置信度与可解释理由（命中关键词等）。
     */
    record ClassifyResult(Long categoryId, double confidence, String reason) {
    }
}
