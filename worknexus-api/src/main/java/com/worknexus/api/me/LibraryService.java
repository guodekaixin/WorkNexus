package com.worknexus.api.me;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;

/**
 * 个人资料库服务：我的文件、共享给我、我发起的下发、助手产出。
 */
@Service
public class LibraryService {

    private final JdbcTemplate jdbcTemplate;

    public LibraryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<FileItem> myFiles(Long userId) {
        return jdbcTemplate.query(
                "SELECT id, file_name, mime, size_bytes, sensitivity, import_mode, created_at "
                        + "FROM file_asset WHERE uploader_id = ? ORDER BY id DESC LIMIT 100",
                (rs, rowNum) -> {
                    Timestamp ts = rs.getTimestamp("created_at");
                    return new FileItem(
                            rs.getLong("id"),
                            rs.getString("file_name"),
                            rs.getString("mime"),
                            rs.getLong("size_bytes"),
                            rs.getString("sensitivity"),
                            rs.getString("import_mode"),
                            ts == null ? null : ts.toLocalDateTime());
                },
                userId);
    }

    public List<SharedItem> sharedWithMe(Long userId) {
        List<SharedItem> items = new ArrayList<>();
        jdbcTemplate.query(
                "SELECT a.id, d.id AS document_id, d.title, d.doc_type, d.status, "
                        + "a.expires_at, a.granted_by, g.real_name AS from_name, a.created_at "
                        + "FROM document_acl a JOIN document d ON d.id = a.document_id "
                        + "LEFT JOIN `user` g ON g.id = a.granted_by "
                        + "WHERE a.user_id = ? AND a.status = 'ACTIVE' "
                        + "AND (a.expires_at IS NULL OR a.expires_at > NOW()) "
                        + "ORDER BY a.id DESC LIMIT 100",
                (RowCallbackHandler) rs -> items.add(new SharedItem(
                        "ACL",
                        rs.getLong("id"),
                        rs.getLong("document_id"),
                        rs.getString("title"),
                        rs.getString("doc_type"),
                        rs.getString("status"),
                        toLocal(rs.getTimestamp("expires_at")),
                        rs.getString("from_name"),
                        toLocal(rs.getTimestamp("created_at")))),
                userId);
        jdbcTemplate.query(
                "SELECT x.id, d.id AS document_id, d.title, d.doc_type, d.status, "
                        + "o.real_name AS from_name, x.created_at "
                        + "FROM document_distribution x JOIN document d ON d.id = x.document_id "
                        + "LEFT JOIN `user` o ON o.id = x.source_owner_id "
                        + "WHERE x.target_user_id = ? AND x.status IN ('PENDING', 'ACCEPTED') "
                        + "ORDER BY x.id DESC LIMIT 100",
                (RowCallbackHandler) rs -> items.add(new SharedItem(
                        "DISTRIBUTION",
                        rs.getLong("id"),
                        rs.getLong("document_id"),
                        rs.getString("title"),
                        rs.getString("doc_type"),
                        xStatus(rs.getString("status")),
                        null,
                        rs.getString("from_name"),
                        toLocal(rs.getTimestamp("created_at")))),
                userId);
        items.sort((a, b) -> {
            if (a.createdAt() == null) return 1;
            if (b.createdAt() == null) return -1;
            return b.createdAt().compareTo(a.createdAt());
        });
        return items;
    }

    public List<DistributionItem> myDistributions(Long userId) {
        return jdbcTemplate.query(
                "SELECT x.id, x.document_id, d.title, x.target_user_id, "
                        + "u.username AS target_name, x.status, x.created_at "
                        + "FROM document_distribution x JOIN document d ON d.id = x.document_id "
                        + "LEFT JOIN `user` u ON u.id = x.target_user_id "
                        + "WHERE x.source_owner_id = ? ORDER BY x.id DESC LIMIT 100",
                (rs, rowNum) -> new DistributionItem(
                        rs.getLong("id"),
                        rs.getLong("document_id"),
                        rs.getString("title"),
                        rs.getLong("target_user_id"),
                        rs.getString("target_name"),
                        rs.getString("status"),
                        toLocal(rs.getTimestamp("created_at"))),
                userId);
    }

    public List<AssistantOutputItem> assistantOutputs(Long userId) {
        return jdbcTemplate.query(
                "SELECT id, file_name, status, summary, trace_id, document_id, created_at "
                        + "FROM assistant_result WHERE user_id = ? "
                        + "ORDER BY id DESC LIMIT 100",
                (rs, rowNum) -> new AssistantOutputItem(
                        rs.getLong("id"),
                        rs.getString("file_name"),
                        rs.getString("status"),
                        rs.getString("summary"),
                        rs.getString("trace_id"),
                        rs.getObject("document_id", Long.class),
                        toLocal(rs.getTimestamp("created_at"))),
                userId);
    }

    private static String xStatus(String status) {
        return "PENDING".equals(status) ? "待接收" : "已接收";
    }

    private static LocalDateTime toLocal(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    public record FileItem(
            Long fileId,
            String fileName,
            String mime,
            long sizeBytes,
            String sensitivity,
            String importMode,
            LocalDateTime createdAt) {
    }

    public record SharedItem(
            String source,
            Long id,
            Long documentId,
            String title,
            String docType,
            String status,
            LocalDateTime expiresAt,
            String fromName,
            LocalDateTime createdAt) {
    }

    public record DistributionItem(
            Long distributionId,
            Long documentId,
            String title,
            Long targetUserId,
            String targetName,
            String status,
            LocalDateTime createdAt) {
    }

    public record AssistantOutputItem(
            Long resultId,
            String fileName,
            String status,
            String summary,
            String traceId,
            Long documentId,
            LocalDateTime createdAt) {
    }
}
