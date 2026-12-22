package com.worknexus.pipeline;

import com.worknexus.domain.agent.Issue;
import com.worknexus.domain.agent.IssueCode;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.pipeline.ValidateResult;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;

/**
 * VALIDATE 阶段：信息无损（覆盖率）+ 格式合法（类型/枚举），失败项以 Issue 返回。
 */
@Component
@Import({CoverageCalculator.class, FormatValidator.class})
public class ValidateStage {

    private final CoverageCalculator coverageCalculator;
    private final FormatValidator formatValidator;

    public ValidateStage(
            CoverageCalculator coverageCalculator, FormatValidator formatValidator) {
        this.coverageCalculator = coverageCalculator;
        this.formatValidator = formatValidator;
    }

    public ValidateResult validate(ParsedDoc parsedDoc, String reconstructedText) {
        List<Issue> issues = new ArrayList<>();
        double coverage = coverageCalculator.compute(reconstructedText);
        if (coverage < CoverageCalculator.LOSSLESS_THRESHOLD) {
            issues.add(new Issue(
                    IssueCode.INFO_LOSS.name(),
                    ValidateResult.SEVERITY_ERROR,
                    "sourceMapping coverage " + coverage
                            + " below threshold " + CoverageCalculator.LOSSLESS_THRESHOLD));
        }
        issues.addAll(formatValidator.validate(parsedDoc, reconstructedText));
        return ValidateResult.of(issues);
    }
}
