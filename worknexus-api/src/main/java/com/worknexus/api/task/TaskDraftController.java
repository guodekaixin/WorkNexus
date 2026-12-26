package com.worknexus.api.task;

import com.worknexus.pipeline.agent.ModelGateway;
import com.worknexus.pipeline.agent.ModelGatewayConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务项智能拆解 REST 入口：POST /api/tasks/task-books/draft-items。
 */
@RestController
@RequestMapping("/api/tasks")
@Import(ModelGatewayConfig.class)
public class TaskDraftController {

    private static final int MAX_TEXT_LENGTH = 2000;

    private final ModelGateway modelGateway;

    public TaskDraftController(ModelGateway modelGateway) {
        this.modelGateway = modelGateway;
    }

    @PostMapping("/task-books/draft-items")
    public Map<String, Object> draftItems(@RequestBody DraftRequest request) {
        String text = request == null ? null : request.text();
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("请输入要拆解的文字");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("文字长度不能超过 2000 字");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (ModelGateway.TaskItemDraft draft : modelGateway.extractTaskItems(text)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", draft.title());
            item.put("description", draft.description());
            item.put("dueHint", draft.dueHint());
            items.add(item);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("items", items);
        return response;
    }

    public record DraftRequest(String text) {
    }
}
