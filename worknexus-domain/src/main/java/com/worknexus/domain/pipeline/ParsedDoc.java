package com.worknexus.domain.pipeline;

import com.worknexus.domain.imports.SourceType;

/**
 * ParseStage 输出：解析后的文档视图。
 */
public class ParsedDoc {

    private final Long dataRecordId;
    private final String docType;
    private final String normalizedText;
    private final SourceType sourceType;

    public ParsedDoc(Long dataRecordId, String docType, String normalizedText, SourceType sourceType) {
        this.dataRecordId = dataRecordId;
        this.docType = docType;
        this.normalizedText = normalizedText;
        this.sourceType = sourceType;
    }

    public Long getDataRecordId() {
        return dataRecordId;
    }

    public String getDocType() {
        return docType;
    }

    public String getNormalizedText() {
        return normalizedText;
    }

    public SourceType getSourceType() {
        return sourceType;
    }
}
