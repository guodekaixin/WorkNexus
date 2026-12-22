package com.worknexus.infra.imports;

import com.worknexus.domain.imports.DocumentImportedEvent;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.domain.imports.SourceType;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 导入事务服务（阶段 1）：file_asset -> document(仅 UPLOAD_DOC) -> data_record -> import_operation
 * 在同一事务提交；事务提交后由监听器消费 {@link DocumentImportedEvent}。
 *
 * <p>若请求携带 fileAssetId，则复用 /api/files/upload 已登记的 file_asset（不新增行），
 * 并以其中已存对象元数据回填 fileName/mime/sizeBytes 的空缺值。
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
        Long fileAssetId;
        if (req.getFileAssetId() != null) {
            Long existingId = req.getFileAssetId();
            Map<String, Object> asset = importRepository.findFileAsset(existingId);
            if (asset == null || isBlank(assetValue(asset, "object_key"))) {
                throw new IllegalArgumentException(
                        "file_asset not found or has no stored object: " + existingId);
            }
            fileAssetId = existingId;
            if (req.getFileName() == null) {
                req.setFileName(asString(assetValue(asset, "file_name")));
            }
            if (req.getMime() == null) {
                req.setMime(asString(assetValue(asset, "mime")));
            }
            if (req.getSizeBytes() == null) {
                req.setSizeBytes(asLong(assetValue(asset, "size_bytes")));
            }
        } else {
            fileAssetId = importRepository.insertFileAsset(req);
        }
        Long documentId = null;
        if (req.getSourceType() == SourceType.UPLOAD_DOC) {
            documentId = importRepository.insertDocument(req, fileAssetId);
        }
        Long dataRecordId = importRepository.insertDataRecord(req, documentId);
        importRepository.insertImportOperation(req);
        eventPublisher.publishEvent(new DocumentImportedEvent(dataRecordId, req.getImportMode()));
        return new ImportResult(documentId, dataRecordId);
    }

    private static Object assetValue(Map<String, Object> asset, String column) {
        if (asset.containsKey(column)) {
            return asset.get(column);
        }
        for (Map.Entry<String, Object> entry : asset.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(column)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean isBlank(Object value) {
        if (value == null) {
            return true;
        }
        return value instanceof String s && s.isBlank();
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.valueOf(value.toString());
    }
}
