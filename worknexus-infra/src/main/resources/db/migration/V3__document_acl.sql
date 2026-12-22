-- 资源级 ACL（文档级显式授权给个人，带到期回收）
CREATE TABLE document_acl (id BIGINT PRIMARY KEY AUTO_INCREMENT, document_id BIGINT NOT NULL, user_id BIGINT NOT NULL, permission VARCHAR(16) NOT NULL DEFAULT 'READ_ONLY', granted_by BIGINT, expires_at DATETIME NULL, status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE', created_at DATETIME, revoked_at DATETIME NULL, KEY idx_user_doc (user_id, document_id));
