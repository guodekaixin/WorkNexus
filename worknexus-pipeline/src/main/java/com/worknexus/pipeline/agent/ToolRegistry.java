package com.worknexus.pipeline.agent;

import com.worknexus.infra.ocr.OcrProvider;
import com.worknexus.infra.vector.VectorStoreService;
import com.worknexus.pipeline.agent.tool.ApplyPatchTool;
import com.worknexus.pipeline.agent.tool.AssembleStructureTool;
import com.worknexus.pipeline.agent.tool.CreateTaskDraftTool;
import com.worknexus.pipeline.agent.tool.EscalateToHumanTool;
import com.worknexus.pipeline.agent.tool.LookupUserOrDeptTool;
import com.worknexus.pipeline.agent.tool.NotifyOwnerTool;
import com.worknexus.pipeline.agent.tool.OcrRegionTool;
import com.worknexus.pipeline.agent.tool.ParseStrategyTool;
import com.worknexus.pipeline.agent.tool.ProposeArchiveTool;
import com.worknexus.pipeline.agent.tool.QueryCategoryTreeTool;
import com.worknexus.pipeline.agent.tool.QueryDbSnapshotTool;
import com.worknexus.pipeline.agent.tool.RefetchOrReparseTool;
import com.worknexus.pipeline.agent.tool.SearchSimilarDocsTool;
import com.worknexus.pipeline.agent.tool.SegmentDocumentTool;
import com.worknexus.pipeline.agent.tool.ValidateLosslessTool;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 工具注册中心与白名单护栏：@PostConstruct 注册设计 6.2 的 15 个共享工具。
 */
@Component
public class ToolRegistry {

    private final Map<String, AgentTool> tools = new LinkedHashMap<>();

    @Autowired(required = false)
    private VectorStoreService vectorStoreService;

    @Autowired(required = false)
    private OcrProvider ocrProvider;

    @PostConstruct
    public void init() {
        // 重构专用 5 个
        register(new ParseStrategyTool());
        register(new OcrRegionTool(ocrProvider));
        register(new SegmentDocumentTool());
        register(new AssembleStructureTool());
        register(new ValidateLosslessTool());
        // 例外补救 5 个
        register(new RefetchOrReparseTool());
        register(new SearchSimilarDocsTool(vectorStoreService));
        register(new QueryCategoryTreeTool());
        register(new QueryDbSnapshotTool());
        register(new ApplyPatchTool());
        // 通用 4 个
        register(new LookupUserOrDeptTool());
        register(new ProposeArchiveTool());
        register(new NotifyOwnerTool());
        register(new EscalateToHumanTool());
        // 任务识别 1 个
        register(new CreateTaskDraftTool());
    }

    public void register(AgentTool tool) {
        Objects.requireNonNull(tool, "tool must not be null");
        if (tool.name() == null || tool.name().isBlank()) {
            throw new IllegalArgumentException("tool name must not be blank");
        }
        tools.put(tool.name(), tool);
    }

    public AgentTool get(String name) {
        return name == null ? null : tools.get(name);
    }

    /**
     * 白名单校验：未注册工具直接拒绝。
     */
    public AgentTool require(String name) {
        AgentTool tool = get(name);
        if (tool == null) {
            throw new IllegalArgumentException("tool not allowed: " + name);
        }
        return tool;
    }

    public Set<String> names() {
        return Collections.unmodifiableSet(tools.keySet());
    }

    public int size() {
        return tools.size();
    }

    public List<String> describeAll() {
        List<String> descriptors = new ArrayList<>(tools.size());
        for (AgentTool tool : tools.values()) {
            descriptors.add(tool.name() + ": " + tool.description());
        }
        return descriptors;
    }

    public ToolSession newSession() {
        return new ToolSession(this);
    }
}
