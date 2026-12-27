package com.worknexus.pipeline;

import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.infra.ocr.OcrProvider;
import com.worknexus.infra.ocr.OcrResult;
import com.worknexus.infra.storage.StorageService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * PARSE 阶段：读取 data_record.payload，输出 ParsedDoc。
 *
 * <p>doc_type 取 payload 的 doc_type 字段，取不到回退 schema_code；normalizedText 为 payload 原文。
 * 图片/扫描件在 payload 尚未含 ocrText 时调用 OCR 边车识别，写回 ocrText 与 tableRows 并作为新的
 * normalizedText；OCR 失败或为空时保持原逻辑。
 */
@Component
public class ParseStage {

    private static final Logger log = LoggerFactory.getLogger(ParseStage.class);

    private final JdbcTemplate jdbcTemplate;
    private final OcrProvider ocrProvider;
    private final StorageService storageService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ParseStage(
            JdbcTemplate jdbcTemplate,
            OcrProvider ocrProvider,
            StorageService storageService) {
        this.jdbcTemplate = jdbcTemplate;
        this.ocrProvider = ocrProvider;
        this.storageService = storageService;
    }

    public ParsedDoc parse(Long dataRecordId) {
        DataRecordRow row = jdbcTemplate.queryForObject(
                "SELECT payload, source_type, schema_code, document_id "
                        + "FROM data_record WHERE id = ?",
                (rs, rowNum) -> new DataRecordRow(
                        rs.getString("payload"),
                        rs.getString("source_type"),
                        rs.getString("schema_code"),
                        rs.getObject("document_id", Long.class)),
                dataRecordId);
        if (row == null) {
            throw new IllegalStateException("data_record not found: " + dataRecordId);
        }
        String normalizedText = row.payload() == null ? "" : row.payload();
        String docType = extractDocType(row.payload());
        if (row.documentId() != null) {
            String ocrPayload = tryOcr(dataRecordId, row.documentId(), row.payload());
            if (ocrPayload != null) {
                normalizedText = ocrPayload;
            }
        }
        if (docType == null || docType.isBlank()) {
            docType = row.schemaCode();
        }
        SourceType sourceType = row.sourceType() == null ? null : SourceType.valueOf(row.sourceType());
        return new ParsedDoc(dataRecordId, docType, normalizedText, sourceType);
    }

    private String tryOcr(Long dataRecordId, Long documentId, String payload) {
        try {
            List<FileAssetInfo> assets = jdbcTemplate.query(
                    "SELECT d.file_asset_id, fa.mime, fa.object_key FROM document d "
                            + "LEFT JOIN file_asset fa ON fa.id = d.file_asset_id WHERE d.id = ?",
                    (rs, rowNum) -> new FileAssetInfo(
                            rs.getObject("file_asset_id", Long.class),
                            rs.getString("mime"),
                            rs.getString("object_key")),
                    documentId);
            if (assets.isEmpty()) {
                return null;
            }
            FileAssetInfo info = assets.get(0);
            if (info.mime() == null
                    || !info.mime().toLowerCase(Locale.ROOT).startsWith("image/")) {
                return null;
            }
            if (info.objectKey() == null || info.objectKey().isBlank()) {
                return null;
            }
            if (hasOcrText(payload)) {
                return null;
            }
            if (ocrProvider == null || storageService == null) {
                return null;
            }
            byte[] bytes = storageService.get(info.objectKey());
            if (bytes == null) {
                return null;
            }
            OcrResult result = ocrProvider.recognize(bytes, info.mime());
            if (result == null || !result.hasText()) {
                return null;
            }
            Map<String, Object> map = parsePayload(payload);
            map.put("ocrText", result.text());
            if (result.tables() != null && !result.tables().isEmpty()) {
                map.put("tableRows", result.tables());
            }
            String updated = objectMapper.writeValueAsString(map);
            jdbcTemplate.update("UPDATE data_record SET payload = ? WHERE id = ?", updated, dataRecordId);
            return updated;
        } catch (Exception ex) {
            log.warn("OCR failed for data_record {}: {}", dataRecordId, ex.getClass().getSimpleName());
            return null;
        }
    }

    private boolean hasOcrText(String payload) {
        Map<String, Object> map = parsePayloadOrNull(payload);
        return map != null && map.containsKey("ocrText");
    }

    private Map<String, Object> parsePayload(String payload) {
        Map<String, Object> map = parsePayloadOrNull(payload);
        return map == null ? new LinkedHashMap<>() : map;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parsePayloadOrNull(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            Object parsed = objectMapper.readValue(payload, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                return (Map<String, Object>) map;
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String extractDocType(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> map = JsonLite.parseObject(payload);
            if (map == null) {
                return null;
            }
            Object docType = map.get("doc_type");
            return docType == null ? null : String.valueOf(docType);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private record DataRecordRow(
            String payload, String sourceType, String schemaCode, Long documentId) {
    }

    private record FileAssetInfo(Long fileAssetId, String mime, String objectKey) {
    }
}
