-- W9-1: user 表增加口令哈希列（仅结构变更，不写入任何口令或哈希值）
SET @password_hash_exists := (
  SELECT COUNT(*)
  FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'user'
    AND column_name = 'password_hash'
);

SET @ddl := IF(
  @password_hash_exists = 0,
  'ALTER TABLE `user` ADD COLUMN password_hash VARCHAR(255) NULL COMMENT ''PBKDF2 口令哈希''',
  'SELECT 1'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
