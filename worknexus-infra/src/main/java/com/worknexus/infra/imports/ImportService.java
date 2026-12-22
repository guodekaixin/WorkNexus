package com.worknexus.infra.imports;

import com.worknexus.domain.imports.DocumentImportedEvent;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 导入事务服务（阶段 1）：file_asset -> document(仅 UPLOAD_DOC) -> data_record -> import_operation
 * 在同一事务提交；事务提交后由监听器消费 {@link DocumentImportedEvent}。
 */
@Service
public class ImportService {

    private final ImportRepository importRepository;
    private final ApplicationEventPublisher eventPublisher;

    public ImportService(ImportRepository importRepository, ApplicationEventPublisher eventPublisher) {
        this.importRepository = importRepository;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public ImportResult importDocument(ImportRequest req) {
        Long fileAssetId = importRepository.insertFileAsset(req);
        Long documentId = null;
        if (req.getSourceType() == SourceType.UPLOAD_DOC) {
            documentId = importRepository.insertDocument(req, fileAssetId);
        }
        Long dataRecordId = importRepository.insertDataRecord(req, documentId);
        importRepository.insertImportOperation(req);
        eventPublisher.publishEvent(new DocumentImportedEvent(dataRecordId, req.getImportMode()));
        return new ImportResult(documentId, dataRecordId);
    }
}
