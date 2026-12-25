package com.worknexus.api.task;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务逾期扫描手动入口（供验收与运维触发）。
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskOverdueController {

    private final TaskOverdueService taskOverdueService;

    public TaskOverdueController(TaskOverdueService taskOverdueService) {
        this.taskOverdueService = taskOverdueService;
    }

    @PostMapping("/overdue/scan")
    public TaskOverdueService.ScanResult scan() {
        return taskOverdueService.scan();
    }
}
