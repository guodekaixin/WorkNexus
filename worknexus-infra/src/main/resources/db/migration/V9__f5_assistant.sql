-- F5: 智能体助手会话、消息与待确认结果

CREATE TABLE assistant_session (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL, title VARCHAR(120) NOT NULL, trace_id VARCHAR(64),
  created_at DATETIME, updated_at DATETIME,
  KEY idx_as_user (user_id, id)
);

CREATE TABLE assistant_message (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL, role VARCHAR(16) NOT NULL COMMENT 'USER/ASSISTANT',
  kind VARCHAR(16) NOT NULL DEFAULT 'TEXT' COMMENT 'TEXT/RESULT',
  content TEXT, result_id BIGINT, trace_id VARCHAR(64), citations JSON,
  created_at DATETIME, KEY idx_am_session (session_id, id)
);

CREATE TABLE assistant_result (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
  task_id BIGINT, document_id BIGINT, data_record_id BIGINT, trace_id VARCHAR(64),
  file_name VARCHAR(256),
  status VARCHAR(24) NOT NULL DEFAULT 'PENDING_CONFIRM'
    COMMENT 'PENDING_CONFIRM/CONFIRMED/REVISED/REJECTED/FAILED',
  task_status VARCHAR(24), category_id BIGINT, category_name VARCHAR(128),
  confidence DECIMAL(5,4), summary TEXT, review_id BIGINT,
  final_category_id BIGINT, eval_dataset_id BIGINT,
  created_at DATETIME, updated_at DATETIME,
  KEY idx_ar_user (user_id, status), KEY idx_ar_session (session_id, id)
);
