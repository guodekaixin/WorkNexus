-- 对象存储：file_asset 增加 object_key / bucket（原文件入 MinIO）
ALTER TABLE file_asset
  ADD COLUMN object_key VARCHAR(512) NULL COMMENT 'object storage key',
  ADD COLUMN bucket VARCHAR(64) NULL COMMENT 'object storage bucket';
