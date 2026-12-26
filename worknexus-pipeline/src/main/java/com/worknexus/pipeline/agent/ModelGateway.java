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
     * 从一段工作安排文字中拆解出任务项草稿。
     *
     * @param rawText 原始文字
     * @return 任务项草稿列表（最多 50 条）
     */
    List<TaskItemDraft> extractTaskItems(String rawText);

    /**
     * 基于给定资料回答问题并标注引用编号。
     *
     * @param question 用户问题
     * @param contexts 已按权限过滤的资料语境列表
     * @return 回答与引用的语境序号（从 1 开始）
     */
    RagAnswer answerWithCitations(String question, List<String> contexts);

    /**
     * 把一句中文查数问题翻译成受限的结构化查询 DSL。
     *
     * @param question 用户问题
     * @param today    当天日期（yyyy-MM-dd）
     * @return 查询 DSL
     */
    QueryDsl translateQuery(String question, String today);

    /**
     * 资料问答结果：回答正文与引用的语境序号列表。
     */
    record RagAnswer(String answer, List<Integer> cited) {
    }

    /**
     * 自然语言查询 DSL：实体、指标、字段、筛选条件与分组字段。
     */
    record QueryDsl(
            String entity,
            String metric,
            String field,
            List<Filter> filters,
            List<String> groupBy) {
    }

    /**
     * DSL 筛选条件：字段、操作符与字符串值。
     */
    record Filter(String field, String op, String value) {
    }

    /**
     * 分类结果：categoryId、置信度与可解释理由（命中关键词等）。
     */
    record ClassifyResult(Long categoryId, double confidence, String reason) {
    }

    /**
     * 任务项草稿：标题、说明与建议截止提示。
     */
    record TaskItemDraft(String title, String description, String dueHint) {
    }
}
