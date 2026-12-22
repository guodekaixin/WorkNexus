package com.worknexus.api.imports;

import com.worknexus.common.TraceContext;
import com.worknexus.domain.imports.ImportRequest;
import com.worknexus.domain.imports.ImportResult;
import com.worknexus.infra.imports.DocumentImportedRecorder;
import com.worknexus.infra.imports.ImportRepository;
import com.worknexus.infra.imports.ImportService;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 导入 REST 入口：POST /api/imports。
 *
 * <p>通过 @Import 显式装配 infra 导入组件，避免改动 W1 启动类。
 */
@RestController
@RequestMapping("/api/imports")
@Import({ImportRepository.class, ImportService.class, DocumentImportedRecorder.class})
public class ImportController {

    private final ImportService importService;

    public ImportController(ImportService importService) {
        this.importService = importService;
    }

    @PostMapping
    public ImportResult importDocument(@RequestBody ImportRequest request) {
        String traceId = request.getTraceId();
        if (traceId == null || traceId.isBlank()) {
            request.setTraceId(TraceContext.current());
        }
        return importService.importDocument(request);
    }
}
