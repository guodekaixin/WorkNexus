package com.worknexus.domain.agent;

/**
 * Agent 运行过程中发现的问题或例外项。
 */
public record Issue(String code, String severity, String detail) {
}
