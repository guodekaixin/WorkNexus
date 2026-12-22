package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.pipeline.ValidateResult;
import org.springframework.stereotype.Component;

/**
 * VALIDATE 阶段桩：始终返回 valid 结果，W3 替换为真实校验。
 */
@Component
public class ValidateStage {

    public ValidateResult validate(ParsedDoc parsedDoc, String reconstructedText) {
        return ValidateResult.valid();
    }
}
