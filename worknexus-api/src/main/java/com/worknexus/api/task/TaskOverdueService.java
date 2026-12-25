package com.worknexus.api.task;

import com.worknexus.domain.event.TaskOverdueEvent;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 任务逾期扫描：定时与手动触发统一入口，逐条发布 TaskOverdueEvent 并置幂等标记。
 */
@Service
public class TaskOverdueService {

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public TaskOverdueService(
            JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
    }

    @Scheduled(fixedDelayString = "${task.overdue.scan-ms:600000}")
    public void scheduledScan() {
        try {
            scan();
        } catch (RuntimeException ignored) {
            // 定时任务异常不能影响应用启动与其他调度
        }
    }

    @Transactional
    public ScanResult scan() {
        List<OverdueRow> rows = jdbcTemplate.query(
                "SELECT a.id, a.assignee_id, a.title, a.due_at FROM task_assignment a "
                        + "WHERE a.status <> 'DONE' AND a.receipt_at IS NULL "
                        + "AND a.due_at IS NOT NULL AND a.due_at < NOW() "
                        + "AND COALESCE(a.overdue_notified, 0) = 0 ORDER BY a.id",
                (rs, rowNum) -> {
                    Timestamp dueAt = rs.getTimestamp("due_at");
                    return new OverdueRow(
                            rs.getLong("id"),
                            rs.getLong("assignee_id"),
                            rs.getString("title"),
                            dueAt == null ? null : dueAt.toLocalDateTime());
                });
        int notified = 0;
        for (OverdueRow row : rows) {
            int updated = jdbcTemplate.update(
                    "UPDATE task_assignment SET overdue_notified = 1 "
                            + "WHERE id = ? AND COALESCE(overdue_notified, 0) = 0",
                    row.assignmentId());
            if (updated == 0) {
                continue;
            }
            eventPublisher.publishEvent(new TaskOverdueEvent(
                    row.assignmentId(), row.assigneeId(), row.title(), row.dueAt()));
            notified++;
        }
        return new ScanResult(rows.size(), notified);
    }

    private record OverdueRow(
            Long assignmentId, Long assigneeId, String title, java.time.LocalDateTime dueAt) {
    }

    public record ScanResult(int scanned, int notified) {
    }
}
