package com.worknexus.api.me;

import com.worknexus.api.common.ApiConflictException;
import com.worknexus.api.common.ApiNotFoundException;
import com.worknexus.common.TraceContext;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 导出二次确认服务：创建待确认请求，用户显式确认后生成 CSV 并写 DATA_EXPORT 单独审计。
 */
@Service
public class ExportService {

    private static final int EXPIRE_MINUTES = 10;
    private static final String STATUS_PENDING = "PENDING_CONFIRM";
    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_EXPIRED = "EXPIRED";

    private final JdbcTemplate jdbcTemplate;

    public ExportService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public ExportRequestItem request(Long userId, String resource, String format, String purpose) {
        String resourceCode = validateResource(resource);
        String formatCode = validateFormat(format);
        List<List<String>> rows = loadRows(userId, resourceCode);
        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(EXPIRE_MINUTES);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            java.sql.PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO export_request (user_id, resource, format, status, purpose, "
                            + "row_count, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, resourceCode);
            ps.setString(3, formatCode);
            ps.setString(4, STATUS_PENDING);
            ps.setString(5, purpose);
            ps.setInt(6, Math.max(0, rows.size() - 1));
            ps.setTimestamp(7, Timestamp.valueOf(expiresAt));
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        long id = key == null ? 0L : key.longValue();
        return new ExportRequestItem(
                id, resourceCode, formatCode, STATUS_PENDING, purpose,
                Math.max(0, rows.size() - 1), null, expiresAt, null, LocalDateTime.now());
    }

    @Transactional
    public ExportResult confirm(Long userId, Long exportId) {
        Map<String, Object> row = requireOwned(userId, exportId);
        String status = asString(row.get("status"));
        LocalDateTime expiresAt = toLocal(row.get("expires_at"));
        if (!STATUS_PENDING.equals(status)) {
            throw new ApiConflictException("导出请求状态不允许确认: " + status);
        }
        if (expiresAt != null && expiresAt.isBefore(LocalDateTime.now())) {
            jdbcTemplate.update(
                    "UPDATE export_request SET status = ? WHERE id = ?", STATUS_EXPIRED, exportId);
            throw new ApiConflictException("导出请求已过期，请重新发起");
        }
        String resource = asString(row.get("resource"));
        String purpose = asString(row.get("purpose"));
        List<List<String>> csvRows = loadRows(userId, resource);
        String fileName = resource.toLowerCase() + "-" + exportId + ".csv";
        jdbcTemplate.update(
                "UPDATE export_request SET status = ?, file_name = ?, confirmed_at = NOW() WHERE id = ?",
                STATUS_CONFIRMED, fileName, exportId);
        jdbcTemplate.update(
                "INSERT INTO audit_log (operator_id, action, target_type, target_id, "
                        + "data_scope, purpose, trace_id, created_at) "
                        + "VALUES (?, 'DATA_EXPORT', 'EXPORT', ?, 'SELF', ?, ?, NOW())",
                userId,
                exportId,
                purpose == null || purpose.isBlank() ? "二次确认导出 " + resource : purpose,
                TraceContext.current());
        return new ExportResult(
                exportId, STATUS_CONFIRMED, fileName, Math.max(0, csvRows.size() - 1),
                renderCsv(csvRows));
    }

    @Transactional
    public ExportRequestItem cancel(Long userId, Long exportId) {
        Map<String, Object> row = requireOwned(userId, exportId);
        if (!STATUS_PENDING.equals(asString(row.get("status")))) {
            throw new ApiConflictException("仅待确认的导出请求可撤销");
        }
        jdbcTemplate.update(
                "UPDATE export_request SET status = ? WHERE id = ?", STATUS_CANCELLED, exportId);
        return toItem(row, STATUS_CANCELLED);
    }

    public List<ExportRequestItem> list(Long userId) {
        return jdbcTemplate.queryForList(
                "SELECT id, resource, format, status, purpose, row_count, file_name, "
                        + "expires_at, confirmed_at, created_at FROM export_request "
                        + "WHERE user_id = ? ORDER BY id DESC LIMIT 50",
                userId).stream().map(row -> toItem(row, asString(row.get("status")))).toList();
    }

    private Map<String, Object> requireOwned(Long userId, Long exportId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, user_id, resource, format, status, purpose, row_count, file_name, "
                        + "expires_at, confirmed_at, created_at FROM export_request "
                        + "WHERE id = ? AND user_id = ?",
                exportId, userId);
        if (rows.isEmpty()) {
            throw new ApiNotFoundException("导出请求不存在");
        }
        return rows.get(0);
    }

    private ExportRequestItem toItem(Map<String, Object> row, String status) {
        return new ExportRequestItem(
                toLong(row.get("id")),
                asString(row.get("resource")),
                asString(row.get("format")),
                status,
                asString(row.get("purpose")),
                toInt(row.get("row_count")),
                asString(row.get("file_name")),
                toLocal(row.get("expires_at")),
                toLocal(row.get("confirmed_at")),
                toLocal(row.get("created_at")));
    }

    private List<List<String>> loadRows(Long userId, String resource) {
        List<List<String>> rows = new ArrayList<>();
        if ("MY_FILES".equals(resource)) {
            rows.add(List.of("fileId", "fileName", "mime", "sizeBytes", "sensitivity", "importMode", "createdAt"));
            jdbcTemplate.query(
                    "SELECT id, file_name, mime, size_bytes, sensitivity, import_mode, created_at "
                            + "FROM file_asset WHERE uploader_id = ? ORDER BY id DESC LIMIT 1000",
                    rs -> {
                        Timestamp ts = rs.getTimestamp("created_at");
                        rows.add(List.of(
                                String.valueOf(rs.getLong("id")),
                                nvl(rs.getString("file_name")),
                                nvl(rs.getString("mime")),
                                String.valueOf(rs.getLong("size_bytes")),
                                nvl(rs.getString("sensitivity")),
                                nvl(rs.getString("import_mode")),
                                ts == null ? "" : ts.toLocalDateTime().toString()));
                    },
                    userId);
        } else {
            rows.add(List.of("assignmentId", "bookTitle", "title", "dueAt", "status", "progress", "receiptText"));
            jdbcTemplate.query(
                    "SELECT a.id, b.title AS book_title, a.title, a.due_at, a.status, "
                            + "a.progress, a.receipt_text FROM task_assignment a "
                            + "LEFT JOIN task_book b ON b.id = a.task_book_id "
                            + "WHERE a.assignee_id = ? ORDER BY a.id DESC LIMIT 1000",
                    rs -> {
                        Timestamp ts = rs.getTimestamp("due_at");
                        rows.add(List.of(
                                String.valueOf(rs.getLong("id")),
                                nvl(rs.getString("book_title")),
                                nvl(rs.getString("title")),
                                ts == null ? "" : ts.toLocalDateTime().toString(),
                                nvl(rs.getString("status")),
                                String.valueOf(rs.getInt("progress")),
                                nvl(rs.getString("receipt_text"))));
                    },
                    userId);
        }
        return rows;
    }

    private static String renderCsv(List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        for (List<String> row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(escapeCsv(row.get(i)));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String escapeCsv(String value) {
        String v = value == null ? "" : value;
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    private static String validateResource(String resource) {
        if (!"MY_FILES".equals(resource) && !"MY_TASKS".equals(resource)) {
            throw new IllegalArgumentException("resource 仅支持 MY_FILES 或 MY_TASKS");
        }
        return resource;
    }

    private static String validateFormat(String format) {
        if (format == null || format.isBlank()) {
            return "CSV";
        }
        if (!"CSV".equalsIgnoreCase(format)) {
            throw new IllegalArgumentException("format 仅支持 CSV");
        }
        return "CSV";
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static Long toLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static int toInt(Object value) {
        return value == null ? 0 : ((Number) value).intValue();
    }

    private static LocalDateTime toLocal(Object value) {
        if (value == null) return null;
        if (value instanceof Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof LocalDateTime ldt) return ldt;
        return LocalDateTime.parse(value.toString());
    }

    public record ExportRequestItem(
            Long exportId,
            String resource,
            String format,
            String status,
            String purpose,
            int rowCount,
            String fileName,
            LocalDateTime expiresAt,
            LocalDateTime confirmedAt,
            LocalDateTime createdAt) {
    }

    public record ExportResult(
            Long exportId, String status, String fileName, int rowCount, String content) {
    }
}
