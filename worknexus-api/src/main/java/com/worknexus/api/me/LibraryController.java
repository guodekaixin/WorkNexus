package com.worknexus.api.me;

import com.worknexus.api.auth.CurrentUser;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 员工资料库 REST 入口。
 */
@RestController
@RequestMapping("/api/library")
public class LibraryController {

    private final LibraryService libraryService;

    public LibraryController(LibraryService libraryService) {
        this.libraryService = libraryService;
    }

    @GetMapping("/files")
    public List<LibraryService.FileItem> files() {
        return libraryService.myFiles(requireUser());
    }

    @GetMapping("/shared")
    public List<LibraryService.SharedItem> shared() {
        return libraryService.sharedWithMe(requireUser());
    }

    @GetMapping("/distributions")
    public List<LibraryService.DistributionItem> distributions() {
        return libraryService.myDistributions(requireUser());
    }

    @GetMapping("/assistant-outputs")
    public List<LibraryService.AssistantOutputItem> assistantOutputs() {
        return libraryService.assistantOutputs(requireUser());
    }

    private static Long requireUser() {
        Long userId = CurrentUser.get();
        if (userId == null) {
            throw new IllegalArgumentException("未登录");
        }
        return userId;
    }
}
