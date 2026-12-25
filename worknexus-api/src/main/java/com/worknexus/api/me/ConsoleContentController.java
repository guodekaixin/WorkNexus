package com.worknexus.api.me;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 顶级内容维护 REST 入口（/api/console/** 仅 top:console）。
 */
@RestController
@RequestMapping("/api/console")
public class ConsoleContentController {

    private final ConsoleContentService contentService;

    public ConsoleContentController(ConsoleContentService contentService) {
        this.contentService = contentService;
    }

    @GetMapping("/categories")
    public List<ConsoleContentService.CategoryItem> categories() {
        return contentService.categories();
    }

    @PostMapping("/categories")
    @ResponseStatus(HttpStatus.CREATED)
    public ConsoleContentService.CategoryItem createCategory(
            @RequestBody ConsoleContentService.CategoryRequest request) {
        return contentService.createCategory(request);
    }

    @PutMapping("/categories/{id}")
    public ConsoleContentService.CategoryItem updateCategory(
            @PathVariable("id") Long id,
            @RequestBody ConsoleContentService.CategoryRequest request) {
        return contentService.updateCategory(id, request);
    }

    @DeleteMapping("/categories/{id}")
    public Map<String, Object> deleteCategory(@PathVariable("id") Long id) {
        return contentService.deleteCategory(id);
    }

    @GetMapping("/tags")
    public List<ConsoleContentService.TagItem> tags() {
        return contentService.tags();
    }

    @PostMapping("/tags")
    @ResponseStatus(HttpStatus.CREATED)
    public ConsoleContentService.TagItem createTag(
            @RequestBody ConsoleContentService.TagRequest request) {
        return contentService.createTag(request);
    }

    @DeleteMapping("/tags/{id}")
    public Map<String, Object> deleteTag(@PathVariable("id") Long id) {
        return contentService.deleteTag(id);
    }

    @PostMapping("/documents/{id}/tags")
    public Map<String, Object> setDocumentTags(
            @PathVariable("id") Long id,
            @RequestBody ConsoleContentService.DocumentTagsRequest request) {
        return contentService.setDocumentTags(id, request);
    }

    @GetMapping("/eval/dataset")
    public Map<String, Object> datasetSummary() {
        return contentService.datasetSummary();
    }

    @PostMapping("/eval/holdout/freeze")
    public Map<String, Object> freezeHoldout(@RequestBody(required = false) FreezeRequest request) {
        return contentService.freezeHoldout(request == null ? null : request.ratio());
    }

    @PostMapping("/eval/holdout/unfreeze")
    public Map<String, Object> unfreezeHoldout() {
        return contentService.unfreezeHoldout();
    }

    public record FreezeRequest(Double ratio) {
    }
}
