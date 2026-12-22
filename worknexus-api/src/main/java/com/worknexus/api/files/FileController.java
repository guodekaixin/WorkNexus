package com.worknexus.api.files;

import com.worknexus.common.TraceContext;
import com.worknexus.infra.files.FileAssetService;
import com.worknexus.infra.storage.InMemoryStorageService;
import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.infra.storage.StorageService;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 原文件 REST 入口：上传入对象存储、预签名下载、元数据查询。
 */
@RestController
@RequestMapping("/api/files")
@Import({StorageConfig.class, FileAssetService.class})
public class FileController {

    private static final DateTimeFormatter KEY_MONTH_FORMAT = DateTimeFormatter.ofPattern("yyyyMM");

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "webp",
            "mp4", "mov", "webm",
            "pdf", "doc", "docx", "xls", "xlsx", "csv", "json", "txt", "md", "zip");

    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/png", "image/jpeg", "image/gif", "image/webp",
            "video/mp4", "video/quicktime", "video/webm",
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "text/csv", "application/csv",
            "application/json", "text/json",
            "text/plain", "text/markdown", "text/x-markdown",
            "application/zip", "application/x-zip-compressed");

    private final JdbcTemplate jdbcTemplate;
    private final StorageService storageService;
    private final FileAssetService fileAssetService;

    @Value("${worknexus.storage.bucket}")
    private String bucket;

    @Value("${worknexus.storage.max-file-size}")
    private long maxFileSize;

    public FileController(
            JdbcTemplate jdbcTemplate,
            StorageService storageService,
            FileAssetService fileAssetService) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
        this.fileAssetService = fileAssetService;
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("workspaceId") Long workspaceId,
            @RequestParam(value = "uploaderId", required = false) Long uploaderId) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("file must not be empty");
        }
        long sizeBytes = file.getSize();
        if (sizeBytes > maxFileSize) {
            throw new IllegalArgumentException(
                    "file exceeds max-file-size: size=" + sizeBytes + ", limit=" + maxFileSize);
        }
        String fileName = file.getOriginalFilename();
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("file name is required");
        }
        String ext = extensionOf(fileName);
        if (ext == null || !ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("file extension not allowed: " + fileName);
        }
        String contentType = normalizeContentType(file.getContentType());
        if (!ALLOWED_CONTENT_TYPES.contains(contentType)) {
            throw new IllegalArgumentException("content type not allowed: " + contentType);
        }
        enforceQuota(workspaceId, sizeBytes);

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("failed to read uploaded file: " + ex.getMessage());
        }

        String objectKey = "w/" + workspaceId + "/"
                + YearMonth.now().format(KEY_MONTH_FORMAT) + "/"
                + UUID.randomUUID() + "." + ext;
        storageService.put(objectKey, bytes, contentType);
        Long fileAssetId = insertFileAsset(
                workspaceId, uploaderId, fileName, contentType, sizeBytes, objectKey);

        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, trace_id, created_at) "
                        + "VALUES (?, 'FILE_UPLOAD', 'FILE', ?, ?, NOW())",
                uploaderId,
                fileAssetId,
                TraceContext.current());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fileAssetId", fileAssetId);
        result.put("objectKey", objectKey);
        result.put("bucket", bucket);
        result.put("sizeBytes", sizeBytes);
        result.put("fileName", fileName);
        result.put("mime", contentType);
        return result;
    }

    @GetMapping("/{id}/url")
    public Map<String, Object> getUrl(
            @PathVariable("id") Long id,
            @RequestParam(value = "expiresSeconds", defaultValue = "300") Integer expiresSeconds,
            @RequestParam(value = "userId", required = false) Long userId) {
        Map<String, Object> asset = loadAsset(id);
        int requested = expiresSeconds == null ? 300 : expiresSeconds;
        int expires = Math.max(60, Math.min(3600, requested));
        String objectKey = (String) asset.get("objectKey");
        fileAssetService.auditFileAccess(userId, id, "FILE_URL_READ");
        String url = storageService.presignedGetUrl(objectKey, expires);
        return Map.of("url", url, "expiresSeconds", expires);
    }

    public Map<String, Object> getUrl(Long id, Integer expiresSeconds) {
        return getUrl(id, expiresSeconds, null);
    }

    @GetMapping("/in-memory/{*key}")
    public ResponseEntity<byte[]> downloadInMemory(@PathVariable("key") String key) {
        if (!(storageService instanceof InMemoryStorageService inMemory)) {
            return ResponseEntity.notFound().build();
        }
        String objectKey = key != null && key.startsWith("/") ? key.substring(1) : key;
        if (objectKey == null || objectKey.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        byte[] bytes = inMemory.get(objectKey);
        if (bytes == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(bytes);
    }

    @GetMapping("/{id}")
    public Map<String, Object> metadata(@PathVariable("id") Long id) {
        return loadAsset(id);
    }

    private void enforceQuota(Long workspaceId, long incomingSize) {
        List<Long> quotas = jdbcTemplate.query(
                "SELECT quota_bytes FROM workspace WHERE id = ?",
                (rs, rowNum) -> {
                    long value = rs.getLong(1);
                    return rs.wasNull() ? null : value;
                },
                workspaceId);
        if (quotas.isEmpty() || quotas.get(0) == null) {
            return;
        }
        long quota = quotas.get(0);
        Long used = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(size_bytes), 0) FROM file_asset WHERE workspace_id = ?",
                Long.class,
                workspaceId);
        long usedBytes = used == null ? 0L : used;
        if (usedBytes + incomingSize > quota) {
            throw new IllegalArgumentException(
                    "workspace quota exceeded: quota=" + quota
                            + ", used=" + usedBytes + ", incoming=" + incomingSize);
        }
    }

    private Long insertFileAsset(
            Long workspaceId,
            Long uploaderId,
            String fileName,
            String mime,
            long sizeBytes,
            String objectKey) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO file_asset (workspace_id, uploader_id, file_name, mime, "
                            + "size_bytes, object_key, bucket, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, workspaceId);
            if (uploaderId == null) {
                ps.setNull(2, Types.BIGINT);
            } else {
                ps.setLong(2, uploaderId);
            }
            ps.setString(3, fileName);
            ps.setString(4, mime);
            ps.setLong(5, sizeBytes);
            ps.setString(6, objectKey);
            ps.setString(7, bucket);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("failed to obtain generated file_asset id");
        }
        return key.longValue();
    }

    private Map<String, Object> loadAsset(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT id, workspace_id, uploader_id, file_name, mime, size_bytes, "
                        + "object_key, bucket, created_at FROM file_asset WHERE id = ?",
                this::mapAssetRow,
                id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("file_asset not found: " + id);
        }
        return rows.get(0);
    }

    private Map<String, Object> mapAssetRow(ResultSet rs, int rowNum) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rs.getLong("id"));
        row.put("workspaceId", nullableLong(rs, "workspace_id"));
        row.put("uploaderId", nullableLong(rs, "uploader_id"));
        row.put("fileName", rs.getString("file_name"));
        row.put("mime", rs.getString("mime"));
        row.put("sizeBytes", nullableLong(rs, "size_bytes"));
        row.put("objectKey", rs.getString("object_key"));
        row.put("bucket", rs.getString("bucket"));
        Timestamp createdAt = rs.getTimestamp("created_at");
        row.put("createdAt", createdAt == null ? null : createdAt.toLocalDateTime());
        return row;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static String extensionOf(String fileName) {
        int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        String base = slash >= 0 ? fileName.substring(slash + 1) : fileName;
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) {
            return null;
        }
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        int semi = contentType.indexOf(';');
        String base = semi >= 0 ? contentType.substring(0, semi) : contentType;
        return base.trim().toLowerCase(Locale.ROOT);
    }
}
