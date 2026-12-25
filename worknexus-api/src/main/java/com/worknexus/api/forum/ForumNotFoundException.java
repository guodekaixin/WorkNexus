package com.worknexus.api.forum;

/**
 * 论坛资源不存在或当前用户不可见（统一返回 404 40402，不泄露存在性）。
 */
public class ForumNotFoundException extends RuntimeException {

    public ForumNotFoundException(String message) {
        super(message);
    }
}
