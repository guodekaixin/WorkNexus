package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import java.util.List;

/**
 * 分类查询工具接口：输入解析后的文档，返回候选 categoryId 列表。
 *
 * <p>当前由规则版 {@link RuleCategoryQueryTool} 实现；W3/W6 将替换为 LLM 版实现，接口保持不变。
 */
public interface CategoryQueryTool {

    /**
     * 查询与文档匹配的候选类目 ID，按优先级排序（sort 升序）。
     */
    List<Long> query(ParsedDoc parsedDoc);
}
