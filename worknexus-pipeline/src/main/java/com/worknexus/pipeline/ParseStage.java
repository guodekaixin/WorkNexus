package com.worknexus.pipeline;

import com.worknexus.domain.imports.SourceType;
import com.worknexus.domain.pipeline.ParsedDoc;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * PARSE 阶段：读取 data_record.payload，输出 ParsedDoc。
 *
 * <p>doc_type 取 payload 的 doc_type 字段，取不到回退 schema_code；normalizedText 为 payload 原文。
 */
@Component
public class ParseStage {

    private final JdbcTemplate jdbcTemplate;

    public ParseStage(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ParsedDoc parse(Long dataRecordId) {
        DataRecordRow row = jdbcTemplate.queryForObject(
                "SELECT payload, source_type, schema_code FROM data_record WHERE id = ?",
                (rs, rowNum) -> new DataRecordRow(
                        rs.getString("payload"),
                        rs.getString("source_type"),
                        rs.getString("schema_code")),
                dataRecordId);
        if (row == null) {
            throw new IllegalStateException("data_record not found: " + dataRecordId);
        }
        String normalizedText = row.payload() == null ? "" : row.payload();
        String docType = extractDocType(normalizedText);
        if (docType == null || docType.isBlank()) {
            docType = row.schemaCode();
        }
        SourceType sourceType = row.sourceType() == null ? null : SourceType.valueOf(row.sourceType());
        return new ParsedDoc(dataRecordId, docType, normalizedText, sourceType);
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

    private record DataRecordRow(String payload, String sourceType, String schemaCode) {
    }
}
