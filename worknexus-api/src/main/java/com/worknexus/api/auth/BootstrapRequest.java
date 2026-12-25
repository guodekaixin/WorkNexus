package com.worknexus.api.auth;

/**
 * 首次访问创建顶级账户请求体：realName、phone 可选。
 */
public record BootstrapRequest(String username, String password, String realName, String phone) {
}
