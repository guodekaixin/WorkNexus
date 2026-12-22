package com.worknexus.domain.state;

/**
 * 两条处理流水线（阶段 3）。
 *
 * <ul>
 *   <li>{@link #CLASSIFY_ONLY}：PARSING 后直接进入 CLASSIFYING，跳过重构与校验。</li>
 *   <li>{@link #FULL_PIPELINE}：PARSING 后进入 AGENT_RECONSTRUCTING 走完整链路。</li>
 * </ul>
 */
public enum PipelineCode {
    CLASSIFY_ONLY,
    FULL_PIPELINE
}
