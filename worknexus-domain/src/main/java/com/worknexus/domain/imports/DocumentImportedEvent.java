package com.worknexus.domain.imports;

import com.worknexus.domain.state.PipelineCode;

/**
 * 文档导入完成事件，事务提交后由监听器消费（阶段 1 只记录，不触发流水线）。
 */
public class DocumentImportedEvent {

    private final Long dataRecordId;
    private final PipelineCode importMode;

    public DocumentImportedEvent(Long dataRecordId, PipelineCode importMode) {
        this.dataRecordId = dataRecordId;
        this.importMode = importMode;
    }

    public Long getDataRecordId() {
        return dataRecordId;
    }

    public PipelineCode getImportMode() {
        return importMode;
    }
}
