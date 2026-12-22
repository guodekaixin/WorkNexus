package com.worknexus.domain.pipeline;

import java.util.List;

/**
 * ValidateStage 输出：校验是否通过及错误列表。
 */
public class ValidateResult {

    private final boolean valid;
    private final List<String> errors;

    public ValidateResult(boolean valid, List<String> errors) {
        this.valid = valid;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public static ValidateResult valid() {
        return new ValidateResult(true, List.of());
    }

    public boolean isValid() {
        return valid;
    }

    public List<String> getErrors() {
        return errors;
    }
}
