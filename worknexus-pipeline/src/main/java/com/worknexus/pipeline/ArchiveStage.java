package com.worknexus.pipeline;

import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.infra.vector.VectorStoreService;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * ARCHIVE 阶段桩：写 archive_record，basis_type 固定 RULE。
 */
@Component
public class ArchiveStage {

    private final JdbcTemplate jdbcTemplate;
    private final VectorStoreService vectorStoreService;

    public ArchiveStage(JdbcTemplate jdbcTemplate, VectorStoreService vectorStoreService) {
        this.jdbcTemplate = jdbcTemplate;
        this.vectorStoreService = vectorStoreService;
    }

    public Long archive(ParsedDoc parsedDoc, ClassifyStage.Result classification) {
        DataRecordRef ref = jdbcTemplate.queryForObject(
                "SELECT document_id, workspace_id FROM data_record WHERE id = ?",
                (rs, rowNum) -> {
                    Long documentId = rs.getObject("document_id", Long.class);
                    Long workspaceId = rs.getObject("workspace_id", Long.class);
                    return new DataRecordRef(documentId, workspaceId);
                },
                parsedDoc.getDataRecordId());
        if (ref == null) {
            throw new IllegalStateException("data_record not found: " + parsedDoc.getDataRecordId());
        }
        String basisRef = classification.categoryId() == null
                ? null
                : "category:" + classification.categoryId();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO archive_record (document_id, data_record_id, category_id, workspace_id, "
                            + "basis_type, basis_ref, confidence, created_at) "
                            + "VALUES (?, ?, ?, ?, 'RULE', ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, ref.documentId());
            ps.setObject(2, parsedDoc.getDataRecordId());
            ps.setObject(3, classification.categoryId());
            ps.setObject(4, ref.workspaceId());
            ps.setString(5, basisRef);
            ps.setBigDecimal(6, BigDecimal.valueOf(classification.confidence()));
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert archive_record did not return a generated key");
        }
        indexDocument(parsedDoc, ref);
        return key.longValue();
    }

    private void indexDocument(ParsedDoc parsedDoc, DataRecordRef ref) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("docType", parsedDoc.getDocType());
        payload.put("documentId", ref.documentId());
        payload.put("dataRecordId", parsedDoc.getDataRecordId());
        payload.put("source", "document");
        vectorStoreService.upsert(
                "document:" + parsedDoc.getDataRecordId(),
                parsedDoc.getNormalizedText(),
                payload);
    }

    private record DataRecordRef(Long documentId, Long workspaceId) {
    }
}
