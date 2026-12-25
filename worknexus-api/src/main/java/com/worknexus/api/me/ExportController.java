package com.worknexus.api.me;

import com.worknexus.api.auth.CurrentUser;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 导出二次确认 REST 入口。
 */
@RestController
@RequestMapping("/api/exports")
public class ExportController {

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ExportService.ExportRequestItem request(
            @RequestBody ExportRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        return exportService.request(requireUser(), request.resource(), request.format(), request.purpose());
    }

    @PostMapping("/{id}/confirm")
    public ExportService.ExportResult confirm(@PathVariable("id") Long exportId) {
        return exportService.confirm(requireUser(), exportId);
    }

    @PostMapping("/{id}/cancel")
    public ExportService.ExportRequestItem cancel(@PathVariable("id") Long exportId) {
        return exportService.cancel(requireUser(), exportId);
    }

    @GetMapping
    public List<ExportService.ExportRequestItem> list() {
        return exportService.list(requireUser());
    }

    private static Long requireUser() {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw new IllegalArgumentException("未登录");
        }
        return userId;
    }

    public record ExportRequest(String resource, String format, String purpose) {
    }
}
