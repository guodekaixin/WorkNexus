package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import org.springframework.stereotype.Component;

/**
 * RECONSTRUCT 阶段桩：原样透传 normalizedText，W3 替换为 Agent/LLM 实现。
 */
@Component
public class ReconstructStage {

    public String reconstruct(ParsedDoc parsedDoc) {
        return parsedDoc.getNormalizedText();
    }
}
