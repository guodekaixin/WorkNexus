package com.worknexus.domain.pipeline;

import com.worknexus.domain.agent.Issue;
import java.util.ArrayList;
import java.util.List;

/**
 * ValidateStage 输出：校验是否通过、兼容 W2 的错误字符串列表，以及结构化的 Issue 列表。
 */
public class ValidateResult {

    public static final String SEVERITY_ERROR = "ERROR";

    private final boolean valid;
    private final List<String> errors;
    private final List<Issue> issues;

    public ValidateResult(boolean valid, List<String> errors) {
        this(valid, errors, List.of());
    }

    public ValidateResult(boolean valid, List<String> errors, List<Issue> issues) {
        this.valid = valid;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
        this.issues = issues == null ? List.of() : List.copyOf(issues);
    }

    /**
     * 由 Issue 列表构造：存在 severity=ERROR 的问题即视为校验不通过，
     * getErrors() 返回 "code: detail" 形式的兼容错误信息。
     */
    public ValidateResult(List<Issue> issues) {
        List<Issue> safeIssues = issues == null ? List.of() : List.copyOf(issues);
        List<String> errorMessages = new ArrayList<>();
        boolean hasError = false;
        for (Issue issue : safeIssues) {
            if (issue == null) {
                continue;
            }
            if (issue.severity() == null || !SEVERITY_ERROR.equalsIgnoreCase(issue.severity())) {
                continue;
            }
            hasError = true;
            errorMessages.add(issue.code() + ": " + issue.detail());
        }
        this.valid = !hasError;
        this.errors = List.copyOf(errorMessages);
        this.issues = safeIssues;
    }

    public static ValidateResult valid() {
        return new ValidateResult(true, List.of());
    }

    public static ValidateResult of(List<Issue> issues) {
        return new ValidateResult(issues);
    }

    public boolean isValid() {
        return valid;
    }

    public List<String> getErrors() {
        return errors;
    }

    public List<Issue> getIssues() {
        return issues;
    }
}
