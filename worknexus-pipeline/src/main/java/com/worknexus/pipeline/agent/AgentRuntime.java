package com.worknexus.pipeline.agent;

import com.worknexus.domain.agent.AgentPlan;
import com.worknexus.domain.agent.Issue;
import com.worknexus.domain.agent.Thought;
import com.worknexus.domain.agent.TriggerReason;
import com.worknexus.domain.pipeline.ParsedDoc;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Agent 运行时：Plan-Execute + ReAct。
 *
 * <p>每次执行落 agent_run 主记录，每步落 agent_step（thought / tool_name / tool_args /
 * tool_result_digest / duration_ms）。护栏：工具白名单、同工具同参重复调用复用上次结果、
 * max_steps=8、成本上限（桩 cost=0）。离线桩在第 2 步后收敛，重构输出为原文 normalizedText。
 */
@Service
public class AgentRuntime {

    public static final int MAX_STEPS = 8;
    public static final BigDecimal COST_CAP = new BigDecimal("1.00");
    public static final BigDecimal STUB_COST_PER_STEP = BigDecimal.ZERO;

    /** 离线桩在第 2 步后 converged。 */
    static final int CONVERGE_AFTER_STEPS = 2;

    private final ModelGateway modelGateway;
    private final ToolRegistry toolRegistry;
    private final AgentTraceRepository traceRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AgentRuntime(
            ModelGateway modelGateway,
            ToolRegistry toolRegistry,
            AgentTraceRepository traceRepository) {
        this.modelGateway = modelGateway;
        this.toolRegistry = toolRegistry;
        this.traceRepository = traceRepository;
    }

    public AgentRunResult execute(
            ParsedDoc parsedDoc,
            TriggerReason triggerReason,
            List<Issue> issues,
            Long taskId) {
        List<Issue> effectiveIssues = issues == null ? List.of() : issues;
        List<String> toolDescriptors = toolRegistry.describeAll();
        String planPrompt = buildPlanPrompt(parsedDoc, triggerReason, effectiveIssues, taskId);
        AgentPlan rawPlan = modelGateway.plan(planPrompt, toolDescriptors);
        int maxSteps = rawPlan.maxSteps() <= 0 ? MAX_STEPS : Math.min(rawPlan.maxSteps(), MAX_STEPS);
        AgentPlan plan = new AgentPlan(maxSteps, rawPlan.steps());
        String planJson = objectMapper.writeValueAsString(plan);

        Long runId = traceRepository.insertRun(taskId, triggerReason, planJson, maxSteps);
        ToolSession session = toolRegistry.newSession();
        int usedSteps = 0;
        int totalTokens = 0;
        BigDecimal totalCost = BigDecimal.ZERO;
        boolean converged = false;
        boolean costExceeded = false;

        while (usedSteps < maxSteps && !converged) {
            if (totalCost.compareTo(COST_CAP) > 0) {
                costExceeded = true;
                break;
            }
            String context = buildThinkContext(
                    parsedDoc, triggerReason, effectiveIssues, taskId, runId, usedSteps, totalCost);
            Thought thought = modelGateway.think(context);
            long startNanos = System.nanoTime();
            ToolExecution execution = session.execute(thought.toolName(), thought.argsJson());
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);

            int seq = usedSteps + 1;
            traceRepository.insertStep(
                    runId,
                    seq,
                    objectMapper.writeValueAsString(thought),
                    thought.toolName(),
                    thought.argsJson(),
                    sha256(execution.result()),
                    durationMs);
            usedSteps = seq;
            totalCost = totalCost.add(STUB_COST_PER_STEP);
            if (usedSteps >= CONVERGE_AFTER_STEPS) {
                converged = true;
            }
        }

        String status = converged && !costExceeded ? "SUCCESS" : "ESCALATED";
        traceRepository.updateRun(runId, status, usedSteps, totalTokens, totalCost);
        return new AgentRunResult(parsedDoc.getNormalizedText(), runId, status);
    }

    private String buildPlanPrompt(
            ParsedDoc parsedDoc, TriggerReason triggerReason, List<Issue> issues, Long taskId) {
        return "trigger=" + triggerReason
                + ";taskId=" + taskId
                + ";dataRecordId=" + parsedDoc.getDataRecordId()
                + ";docType=" + parsedDoc.getDocType()
                + ";issues=" + issues.size();
    }

    private String buildThinkContext(
            ParsedDoc parsedDoc,
            TriggerReason triggerReason,
            List<Issue> issues,
            Long taskId,
            Long runId,
            int step,
            BigDecimal totalCost) {
        return "step=" + step
                + ";trigger=" + triggerReason
                + ";taskId=" + taskId
                + ";runId=" + runId
                + ";dataRecordId=" + parsedDoc.getDataRecordId()
                + ";docType=" + parsedDoc.getDocType()
                + ";issues=" + issues.size()
                + ";cost=" + totalCost.toPlainString();
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
