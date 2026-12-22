package com.worknexus.api.metrics;

import com.worknexus.pipeline.MetricsService;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 提效看板 REST 入口：GET /api/metrics/efficiency。
 */
@RestController
@RequestMapping("/api/metrics")
@Import(MetricsService.class)
public class MetricsController {

    private final MetricsService metricsService;

    public MetricsController(MetricsService metricsService) {
        this.metricsService = metricsService;
    }

    @GetMapping("/efficiency")
    public Map<String, Object> efficiency() {
        return metricsService.efficiency();
    }
}
