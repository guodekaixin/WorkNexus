-- F2: 顶级账户唯一性。已有 user 行该列为 NULL；MySQL 唯一索引允许多个 NULL，
-- 因此普通账号不受影响，但最多只能存在一行 is_top_admin = 1。
ALTER TABLE `user`
  ADD COLUMN is_top_admin TINYINT(1) NULL COMMENT '仅顶级账户为1，其余为NULL',
  ADD UNIQUE KEY uk_user_top_admin (is_top_admin);
