package com.worknexus.api.assistant;

/**
 * 助手结果状态不允许当前操作（统一返回 409 40902）。
 */
public class AssistantConflictException extends RuntimeException {

    public AssistantConflictException(String message) {
        super(message);
    }
}
