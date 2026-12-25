-- F6: 个人空间、导出二次确认、冻结保留集与逾期提醒幂等标记
ALTER TABLE eval_dataset
  ADD COLUMN frozen TINYINT DEFAULT 0 COMMENT '冻结保留集标记，常规调参跑批跳过';

ALTER TABLE task_assignment
  ADD COLUMN overdue_notified TINYINT DEFAULT 0 COMMENT '逾期提醒已发送标记';

CREATE TABLE export_request (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL COMMENT '发起用户',
  resource VARCHAR(32) NOT NULL COMMENT 'MY_FILES/MY_TASKS',
  format VARCHAR(16) NOT NULL DEFAULT 'CSV',
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING_CONFIRM' COMMENT 'PENDING_CONFIRM/CONFIRMED/CANCELLED/EXPIRED',
  purpose VARCHAR(256),
  row_count INT,
  file_name VARCHAR(256),
  expires_at DATETIME,
  confirmed_at DATETIME,
  created_at DATETIME,
  KEY idx_export_user (user_id, id)
);
