package com.worknexus.domain.imports;

/**
 * 导入结果（阶段 1）。
 */
public class ImportResult {

    private final Long documentId;
    private final Long dataRecordId;

    public ImportResult(Long documentId, Long dataRecordId) {
        this.documentId = documentId;
        this.dataRecordId = dataRecordId;
    }

    /**
     * document 主键；结构化导入（IMPORT_STRUCT）时为 null。
     */
    public Long getDocumentId() {
        return documentId;
    }

    public Long getDataRecordId() {
        return dataRecordId;
    }
}
