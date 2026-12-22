package com.worknexus.api.eval;

import com.worknexus.eval.EvalRunException;
import com.worknexus.eval.EvalService;
import com.worknexus.eval.FidelityCalculator;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 评测跑批 REST 入口：POST /api/eval/runs。
 */
@RestController
@RequestMapping("/api/eval")
@Import({EvalService.class, FidelityCalculator.class})
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @PostMapping("/runs")
    public ResponseEntity<Object> run(@RequestBody EvalRequest request) {
        try {
            EvalService.EvalRun result = evalService.runEval(
                    request.promptVersion(), request.model(), request.holdoutOnly());
            return ResponseEntity.ok(result);
        } catch (EvalRunException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", ex.getMessage()));
        }
    }

    public record EvalRequest(String promptVersion, String model, boolean holdoutOnly) {
    }
}
