-- WorkNexus 演示数据（幂等：仅插入/更新，不删除任何已有数据）
-- 用法：docker exec -i worknexus-mysql mysql -uroot -p*** worknexus < scripts/demo-fixture.sql

SET NAMES utf8mb4;

-- 部门树：1 root -> 2 sub -> 3 leaf
INSERT INTO dept (id, parent_id, name, sort) VALUES
  (1, NULL, 'root', 0),
  (2, 1, 'sub', 1),
  (3, 2, 'leaf', 2)
ON DUPLICATE KEY UPDATE
  parent_id = VALUES(parent_id),
  name = VALUES(name),
  sort = VALUES(sort);

-- 角色树：1 CEO(ALL) -> 2 VP(DEPT_TREE) -> 3 STAFF(SELF)
INSERT INTO role (id, parent_id, code, name, data_scope) VALUES
  (1, NULL, 'CEO', 'CEO', 'ALL')
ON DUPLICATE KEY UPDATE
  parent_id = VALUES(parent_id),
  name = VALUES(name),
  data_scope = VALUES(data_scope);

INSERT INTO role (id, parent_id, code, name, data_scope) VALUES
  (2, 1, 'VP', 'VP', 'DEPT_TREE')
ON DUPLICATE KEY UPDATE
  parent_id = VALUES(parent_id),
  name = VALUES(name),
  data_scope = VALUES(data_scope);

-- 使用 INSERT IGNORE，避免与 V2 种子中已存在的 DEPT_MANAGER/STAFF 唯一 code 冲突
INSERT IGNORE INTO role (id, parent_id, code, name, data_scope) VALUES
  (3, 2, 'STAFF', 'STAFF', 'SELF');

-- 演示用户：101 boss(根部门) / 102 mid(子部门) / 103 staff(叶子部门) / 104 peer(根部门)
INSERT INTO `user` (id, username, real_name, dept_id, status, created_at) VALUES
  (101, 'boss', 'Boss', 1, 'ACTIVE', NOW()),
  (102, 'mid', 'Mid', 2, 'ACTIVE', NOW()),
  (103, 'staff', 'Staff', 3, 'ACTIVE', NOW()),
  (104, 'peer', 'Peer', 1, 'ACTIVE', NOW())
ON DUPLICATE KEY UPDATE
  username = VALUES(username),
  real_name = VALUES(real_name),
  dept_id = VALUES(dept_id),
  status = VALUES(status);

-- 用户角色绑定
INSERT IGNORE INTO user_role (user_id, role_id) VALUES
  (101, 1),
  (102, 2),
  (103, 3),
  (104, 2);

-- 演示工作空间（幂等：已存在时不平掉配额，只保证至少 1GiB）
INSERT INTO workspace (id, type, owner_id, dept_id, name, quota_bytes) VALUES
  (1, 'DOC', 101, 1, 'Demo Workspace', 1073741824)
ON DUPLICATE KEY UPDATE
  type = VALUES(type),
  owner_id = VALUES(owner_id),
  dept_id = VALUES(dept_id),
  name = VALUES(name),
  quota_bytes = GREATEST(quota_bytes, 1073741824);

-- 演示类目（不覆盖已有类目）
INSERT IGNORE INTO category (id, parent_id, name, sort, rule_expr, auto_classify) VALUES
  (1, NULL, 'weekly_report', 1, NULL, 1);
