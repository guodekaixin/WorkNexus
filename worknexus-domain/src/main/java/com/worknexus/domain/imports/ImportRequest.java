package com.worknexus.domain.imports;

import com.worknexus.domain.state.PipelineCode;

/**
 * 导入请求（阶段 1）。
 */
public class ImportRequest {

    private Long workspaceId;
    private Long operatorId;
    private String fileName;
    private String mime;
    private Long sizeBytes;
    private SourceType sourceType;
    private PipelineCode importMode;
    private String payloadJson;
    private String traceId;
    private Long fileAssetId;

    public ImportRequest() {
    }

    public ImportRequest(
            Long workspaceId,
            Long operatorId,
            String fileName,
            String mime,
            Long sizeBytes,
            SourceType sourceType,
            PipelineCode importMode,
            String payloadJson,
            String traceId) {
        this.workspaceId = workspaceId;
        this.operatorId = operatorId;
        this.fileName = fileName;
        this.mime = mime;
        this.sizeBytes = sizeBytes;
        this.sourceType = sourceType;
        this.importMode = importMode;
        this.payloadJson = payloadJson;
        this.traceId = traceId;
    }

    public Long getWorkspaceId() {
        return workspaceId;
    }

    public void setWorkspaceId(Long workspaceId) {
        this.workspaceId = workspaceId;
    }

    public Long getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(Long operatorId) {
        this.operatorId = operatorId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getMime() {
        return mime;
    }

    public void setMime(String mime) {
        this.mime = mime;
    }

    public Long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(Long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }

    public SourceType getSourceType() {
        return sourceType;
    }

    public void setSourceType(SourceType sourceType) {
        this.sourceType = sourceType;
    }

    public PipelineCode getImportMode() {
        return importMode;
    }

    public void setImportMode(PipelineCode importMode) {
        this.importMode = importMode;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public void setPayloadJson(String payloadJson) {
        this.payloadJson = payloadJson;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public Long getFileAssetId() {
        return fileAssetId;
    }

    public void setFileAssetId(Long fileAssetId) {
        this.fileAssetId = fileAssetId;
    }
}
