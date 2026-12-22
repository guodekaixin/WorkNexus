package com.worknexus.pipeline;

import com.worknexus.domain.agent.TriggerReason;
import com.worknexus.domain.pipeline.ParsedDoc;
import com.worknexus.pipeline.agent.AgentRunResult;
import com.worknexus.pipeline.agent.AgentRuntime;
import com.worknexus.pipeline.agent.AgentTraceRepository;
import com.worknexus.pipeline.agent.ModelGatewayConfig;
import com.worknexus.pipeline.agent.ToolRegistry;
import java.util.List;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;

/**
 * RECONSTRUCT 阶段：委托 AgentRuntime 执行（trigger_reason=RECONSTRUCT），
 * trace 落 agent_run/agent_step，返回重构文本。
 */
@Component
@Import({
        ModelGatewayConfig.class,
        ToolRegistry.class,
        AgentTraceRepository.class,
        AgentRuntime.class
})
public class ReconstructStage {

    private final AgentRuntime agentRuntime;

    public ReconstructStage(AgentRuntime agentRuntime) {
        this.agentRuntime = agentRuntime;
    }

    public String reconstruct(ParsedDoc parsedDoc, Long taskId) {
        AgentRunResult result = agentRuntime.execute(
                parsedDoc, TriggerReason.RECONSTRUCT, List.of(), taskId);
        return result.reconstructedText();
    }
}
