package com.worknexus.pipeline;

import com.worknexus.domain.agent.Issue;
import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.domain.pipeline.ValidateResult;
import java.util.ArrayList;
import java.util.List;

/**
 * FULL_PIPELINE 断点续跑检查点：保存各步已完成标记与中间产物快照，
 * 通过 Jackson 序列化到 pipeline_checkpoint.payload_json，可反序列化恢复执行。
 */
public record PipelineCheckpoint(
        Long dataRecordId,
        String traceId,
        ParsedSnapshot parsed,
        String reconstructedText,
        ValidateSnapshot validate,
        ClassifySnapshot classification,
        int validateRetries,
        List<String> completedSteps,
        String lastError) {

    public PipelineCheckpoint {
        completedSteps = completedSteps == null ? List.of() : List.copyOf(completedSteps);
    }

    public record ParsedSnapshot(
            Long dataRecordId,
            String docType,
            String normalizedText,
            String sourceType) {
    }

    public record ValidateSnapshot(List<String> errors, List<Issue> issues) {
    }

    public record ClassifySnapshot(Long categoryId, double confidence) {
    }

    public static PipelineCheckpoint empty(Long dataRecordId, String traceId) {
        return new PipelineCheckpoint(
                dataRecordId, traceId, null, null, null, null, 0, List.of(), null);
    }

    public boolean hasStep(String step) {
        return completedSteps.contains(step);
    }

    public PipelineCheckpoint withParsed(ParsedDoc doc) {
        ParsedSnapshot snapshot = doc == null
                ? null
                : new ParsedSnapshot(
                        doc.getDataRecordId(),
                        doc.getDocType(),
                        doc.getNormalizedText(),
                        doc.getSourceType() == null ? null : doc.getSourceType().name());
        return new PipelineCheckpoint(
                dataRecordId, traceId, snapshot, reconstructedText, validate, classification,
                validateRetries, completedSteps, lastError);
    }

    public PipelineCheckpoint withReconstructed(String text) {
        return new PipelineCheckpoint(
                dataRecordId, traceId, parsed, text, validate, classification,
                validateRetries, completedSteps, lastError);
    }

    public PipelineCheckpoint withValidate(ValidateResult result, int retries) {
        ValidateSnapshot snapshot = result == null
                ? null
                : new ValidateSnapshot(result.getErrors(), result.getIssues());
        return new PipelineCheckpoint(
                dataRecordId, traceId, parsed, reconstructedText, snapshot, classification,
                retries, completedSteps, lastError);
    }

    public PipelineCheckpoint withClassification(ClassifyStage.Result result) {
        ClassifySnapshot snapshot = result == null
                ? null
                : new ClassifySnapshot(result.categoryId(), result.confidence());
        return new PipelineCheckpoint(
                dataRecordId, traceId, parsed, reconstructedText, validate, snapshot,
                validateRetries, completedSteps, lastError);
    }

    public PipelineCheckpoint withStep(String step) {
        List<String> steps = new ArrayList<>(completedSteps);
        if (!steps.contains(step)) {
            steps.add(step);
        }
        return new PipelineCheckpoint(
                dataRecordId, traceId, parsed, reconstructedText, validate, classification,
                validateRetries, List.copyOf(steps), lastError);
    }

    public ParsedDoc toParsedDoc() {
        if (parsed == null) {
            return null;
        }
        SourceType sourceType = parsed.sourceType() == null || parsed.sourceType().isBlank()
                ? null
                : SourceType.valueOf(parsed.sourceType());
        return new ParsedDoc(
                parsed.dataRecordId(), parsed.docType(), parsed.normalizedText(), sourceType);
    }

    public ValidateResult toValidateResult() {
        if (validate == null) {
            return null;
        }
        List<Issue> issues = validate.issues() == null ? List.of() : validate.issues();
        List<String> errors = validate.errors() == null ? List.of() : validate.errors();
        if (!issues.isEmpty()) {
            return new ValidateResult(issues);
        }
        return new ValidateResult(errors.isEmpty(), errors);
    }

    public ClassifyStage.Result toClassification() {
        if (classification == null) {
            return null;
        }
        return new ClassifyStage.Result(classification.categoryId(), classification.confidence());
    }
}
