package com.worknexus.api.task;

import com.worknexus.infra.storage.StorageConfig;
import com.worknexus.pipeline.SnapshotService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 步骤快照读回入口：GET /api/tasks/{taskId}/snapshots/{step}。
 */
@RestController
@RequestMapping("/api/tasks")
@Import({SnapshotService.class, StorageConfig.class})
public class SnapshotController {

    private final SnapshotService snapshotService;

    public SnapshotController(SnapshotService snapshotService) {
        this.snapshotService = snapshotService;
    }

    @GetMapping("/{taskId}/snapshots/{step}")
    public Map<String, Object> get(
            @PathVariable Long taskId,
            @PathVariable String step) {
        String content = snapshotService.readSnapshot(taskId, step);
        String snapshotKey = snapshotService.keyOf(taskId, step);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", taskId);
        body.put("step", step);
        body.put("snapshotKey", snapshotKey);
        body.put("content", content);
        return body;
    }
}
