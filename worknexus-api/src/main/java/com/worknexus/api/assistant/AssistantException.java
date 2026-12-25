package com.worknexus.api.assistant;

/**
 * 助手会话、结果或文件不存在或不属于当前用户（统一返回 404 40403，不泄露存在性）。
 */
public class AssistantException extends RuntimeException {

    public AssistantException(String message) {
        super(message);
    }
}
