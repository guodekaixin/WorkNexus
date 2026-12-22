package com.worknexus.pipeline.agent;

import com.worknexus.domain.agent.AgentPlan;
import com.worknexus.domain.agent.Thought;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 离线确定性模型网关桩：不联网、不依赖任何密钥，按固定工具顺序轮换生成 plan/thought。
 */
@Component
public class StubModelGateway implements ModelGateway {

    public static final int DEFAULT_MAX_STEPS = 8;

    private static final List<String> DEFAULT_ROTATION = List.of(
            "parse_strategy", "ocr_region", "segment_document", "assemble_structure",
            "validate_lossless", "refetch_or_reparse", "search_similar_docs",
            "query_category_tree", "query_db_snapshot", "apply_patch",
            "lookup_user_or_dept", "propose_archive", "notify_owner",
            "escalate_to_human", "create_task_draft");

    private static final Pattern STEP_PATTERN = Pattern.compile("step=(\\d+)");

    @Override
    public AgentPlan plan(String prompt, List<String> toolDescriptors) {
        List<String> rotation = rotationFromDescriptors(toolDescriptors);
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < DEFAULT_MAX_STEPS; i++) {
            steps.add(rotation.get(i % rotation.size()));
        }
        return new AgentPlan(DEFAULT_MAX_STEPS, steps);
    }

    @Override
    public Thought think(String context) {
        int step = parseStep(context);
        String toolName = DEFAULT_ROTATION.get(Math.floorMod(step, DEFAULT_ROTATION.size()));
        String argsJson = "{\"step\":" + step + "}";
        return new Thought(toolName, argsJson);
    }

    private List<String> rotationFromDescriptors(List<String> toolDescriptors) {
        if (toolDescriptors == null || toolDescriptors.isEmpty()) {
            return DEFAULT_ROTATION;
        }
        List<String> names = new ArrayList<>();
        for (String descriptor : toolDescriptors) {
            if (descriptor == null || descriptor.isBlank()) {
                continue;
            }
            int colon = descriptor.indexOf(':');
            String name = colon >= 0 ? descriptor.substring(0, colon) : descriptor;
            name = name.trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names.isEmpty() ? DEFAULT_ROTATION : List.copyOf(names);
    }

    private int parseStep(String context) {
        if (context == null) {
            return 0;
        }
        Matcher matcher = STEP_PATTERN.matcher(context);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
