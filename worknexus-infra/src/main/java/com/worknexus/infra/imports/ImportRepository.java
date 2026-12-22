package com.worknexus.infra.imports;

import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.SourceType;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 导入事务涉及的 JdbcTemplate 持久化操作：file_asset / document / data_record / import_operation。
 */
@Repository
public class ImportRepository {

    private static final String RESULT_SUCCESS = "SUCCESS";
    private static final String DOC_STATUS_PENDING = "PENDING";

    private final JdbcTemplate jdbcTemplate;

    public ImportRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> findFileAsset(Long fileAssetId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, workspace_id, file_name, mime, size_bytes, object_key, bucket "
                        + "FROM file_asset WHERE id = ?",
                fileAssetId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Long insertFileAsset(ImportRequest req) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO file_asset (workspace_id, uploader_id, file_name, mime, size_bytes, "
                            + "import_mode, created_at) VALUES (?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, req.getWorkspaceId());
            ps.setObject(2, req.getOperatorId());
            ps.setString(3, req.getFileName());
            ps.setString(4, req.getMime());
            ps.setObject(5, req.getSizeBytes());
            ps.setString(6, req.getImportMode() == null ? null : req.getImportMode().name());
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    public Long insertDocument(ImportRequest req, Long fileAssetId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO document (file_asset_id, workspace_id, title, status, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, NOW(), NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, fileAssetId);
            ps.setObject(2, req.getWorkspaceId());
            ps.setString(3, req.getFileName());
            ps.setString(4, DOC_STATUS_PENDING);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    public Long insertDataRecord(ImportRequest req, Long documentId) {
        Long effectiveDocumentId = req.getSourceType() == SourceType.UPLOAD_DOC ? documentId : null;
        String payload = req.getPayloadJson();
        if (payload == null || payload.isBlank()) {
            payload = "{}";
        }
        final String effectivePayload = payload;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO data_record (document_id, workspace_id, payload, source_type, "
                            + "version, is_latest, created_at) VALUES (?, ?, ?, ?, 1, 1, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, effectiveDocumentId);
            ps.setObject(2, req.getWorkspaceId());
            ps.setString(3, effectivePayload);
            ps.setString(4, req.getSourceType().name());
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    public Long insertImportOperation(ImportRequest req) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO import_operation (operator_id, file_name, mime, size_bytes, "
                            + "import_mode, result, trace_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setObject(1, req.getOperatorId());
            ps.setString(2, req.getFileName());
            ps.setString(3, req.getMime());
            ps.setObject(4, req.getSizeBytes());
            ps.setString(5, req.getImportMode() == null ? null : req.getImportMode().name());
            ps.setString(6, RESULT_SUCCESS);
            ps.setString(7, req.getTraceId());
            return ps;
        }, keyHolder);
        return requireKey(keyHolder);
    }

    private static Long requireKey(KeyHolder keyHolder) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("insert did not return a generated key");
        }
        return key.longValue();
    }
}
