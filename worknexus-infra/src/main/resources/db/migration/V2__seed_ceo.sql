-- RBAC 结构种子：角色树 + 权限 + 角色权限（幂等 INSERT IGNORE，不含任何明文口令）

-- 顶级角色：CEO，数据范围 ALL
INSERT IGNORE INTO role (parent_id, code, name, data_scope)
VALUES (NULL, 'CEO', '顶级CEO', 'ALL');

-- 下级角色：继承自 CEO
INSERT IGNORE INTO role (parent_id, code, name, data_scope)
SELECT r.id, 'VP', '分管副总', 'DEPT_TREE' FROM role r WHERE r.code = 'CEO';

INSERT IGNORE INTO role (parent_id, code, name, data_scope)
SELECT r.id, 'DEPT_MANAGER', '部门主管', 'DEPT' FROM role r WHERE r.code = 'VP';

INSERT IGNORE INTO role (parent_id, code, name, data_scope)
SELECT r.id, 'STAFF', '普通员工', 'SELF' FROM role r WHERE r.code = 'DEPT_MANAGER';

-- 基础功能权限
INSERT IGNORE INTO permission (code, name) VALUES ('doc:read', '查看文档');
INSERT IGNORE INTO permission (code, name) VALUES ('doc:write', '编辑文档');
INSERT IGNORE INTO permission (code, name) VALUES ('doc:distribute', '下发文档');
INSERT IGNORE INTO permission (code, name) VALUES ('task:read', '查看任务');
INSERT IGNORE INTO permission (code, name) VALUES ('task:write', '处理任务');
INSERT IGNORE INTO permission (code, name) VALUES ('user:manage', '管理用户');
INSERT IGNORE INTO permission (code, name) VALUES ('role:manage', '管理角色');

-- CEO 拥有全部权限
INSERT IGNORE INTO role_permission (role_id, permission_id, grant_type)
SELECT r.id, p.id, 'GRANTED' FROM role r JOIN permission p ON 1 = 1 WHERE r.code = 'CEO';

-- VP / DEPT_MANAGER：文档与任务读写 + 下发
INSERT IGNORE INTO role_permission (role_id, permission_id, grant_type)
SELECT r.id, p.id, 'GRANTED'
FROM role r JOIN permission p ON p.code IN ('doc:read', 'doc:write', 'doc:distribute', 'task:read', 'task:write')
WHERE r.code IN ('VP', 'DEPT_MANAGER');

-- STAFF：文档读取 + 任务读写
INSERT IGNORE INTO role_permission (role_id, permission_id, grant_type)
SELECT r.id, p.id, 'GRANTED'
FROM role r JOIN permission p ON p.code IN ('doc:read', 'task:read', 'task:write')
WHERE r.code = 'STAFF';
