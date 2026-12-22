-- WorkNexus 初始建表迁移（从 DEVELOPMENT-WorkNexus.md 第3章原样提取，含补充的 document_distribution）

CREATE TABLE dept (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  parent_id BIGINT COMMENT '上级部门，顶级为 NULL',
  name VARCHAR(64), sort INT,
  KEY idx_parent (parent_id)
);

CREATE TABLE user (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  username VARCHAR(64) UNIQUE, real_name VARCHAR(64),
  dept_id BIGINT, position_id BIGINT COMMENT '职位标记，关联 position',
  phone VARCHAR(32), email VARCHAR(128),
  phone_cipher VARBINARY(256) COMMENT 'AES 加密后的手机号（阶段 9）',
  status VARCHAR(16) COMMENT 'ACTIVE/DISABLED',
  created_at DATETIME, KEY idx_dept (dept_id)
);

CREATE TABLE role (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  parent_id BIGINT COMMENT '上级角色，顶级为 NULL',
  code VARCHAR(32) UNIQUE, name VARCHAR(64),
  data_scope VARCHAR(16) COMMENT 'SELF/DEPT/DEPT_TREE/ALL',
  KEY idx_parent (parent_id)
);

CREATE TABLE user_role (user_id BIGINT, role_id BIGINT, PRIMARY KEY(user_id, role_id));

CREATE TABLE permission (id BIGINT PRIMARY KEY AUTO_INCREMENT, code VARCHAR(64) UNIQUE, name VARCHAR(64));

CREATE TABLE role_permission (
  role_id BIGINT, permission_id BIGINT,
  grant_type VARCHAR(16) COMMENT 'INHERITED/GRANTED/DENIED',
  PRIMARY KEY(role_id, permission_id)
);

CREATE TABLE position (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) COMMENT '如「后端开发/部门主管」',
  dept_id BIGINT, role_id BIGINT, created_by BIGINT,
  KEY idx_dept (dept_id)
);

CREATE TABLE approval (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  apply_type VARCHAR(32) COMMENT 'ROLE/POSITION/DEPT',
  applicant_id BIGINT COMMENT '申请人',
  approver_id BIGINT COMMENT '审批人（上级或顶级）',
  payload JSON COMMENT '申请内容',
  status VARCHAR(16) COMMENT 'PENDING/APPROVED/REJECTED',
  created_at DATETIME, handled_at DATETIME,
  KEY idx_applicant (applicant_id, status), KEY idx_approver (approver_id, status)
);

CREATE TABLE workspace (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  type VARCHAR(16) COMMENT 'PERSONAL/DEPT',
  owner_id BIGINT, dept_id BIGINT, name VARCHAR(128),
  quota_bytes BIGINT DEFAULT 1073741824,
  KEY idx_owner (owner_id, type)
);

-- 阶段 1：只存元数据，不存原文件、不做去重
CREATE TABLE file_asset (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workspace_id BIGINT, uploader_id BIGINT,
  file_name VARCHAR(256), mime VARCHAR(64), size_bytes BIGINT,
  sensitivity VARCHAR(16) DEFAULT 'NORMAL' COMMENT 'NORMAL/SENSITIVE/SECRET',
  import_mode VARCHAR(16) COMMENT 'CLASSIFY_ONLY/FULL_PIPELINE',
  created_at DATETIME
);

CREATE TABLE import_operation (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  operator_id BIGINT COMMENT '操作人',
  file_name VARCHAR(256), mime VARCHAR(64), size_bytes BIGINT,
  import_mode VARCHAR(16) COMMENT 'CLASSIFY_ONLY/FULL_PIPELINE',
  result VARCHAR(16) COMMENT 'SUCCESS/FAILED',
  trace_id VARCHAR(64), created_at DATETIME,
  KEY idx_operator (operator_id, created_at)
);

CREATE TABLE document (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  file_asset_id BIGINT, workspace_id BIGINT,
  doc_type VARCHAR(32), title VARCHAR(256),
  biz_year INT, biz_dept_id BIGINT,
  status VARCHAR(24) COMMENT 'PENDING/PROCESSING/ARCHIVED/FAILED',
  category_id BIGINT, confidence DECIMAL(5,4),
  created_at DATETIME, updated_at DATETIME,
  KEY idx_ws_status (workspace_id, status)
);

CREATE TABLE data_record (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  document_id BIGINT, workspace_id BIGINT,
  schema_code VARCHAR(64) COMMENT '数据模板编码',
  payload JSON COMMENT '结构化结果，含「原文片段→字段」映射',
  field_confidence JSON,
  source_type VARCHAR(16) COMMENT 'UPLOAD_DOC/IMPORT_STRUCT/EXTRACTED',
  category_id BIGINT, confidence DECIMAL(5,4),
  version INT, is_latest TINYINT DEFAULT 1,
  created_at DATETIME, KEY idx_schema (schema_code, is_latest)
);

-- 阶段 4：rule_expr 结构化条件表达式存 JSON；sort 唯一（已修正 DESIGN.md 重复列）
CREATE TABLE category (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  parent_id BIGINT, name VARCHAR(64),
  sort INT COMMENT '多规则命中时按此排序，取第一条',
  rule_expr JSON COMMENT '如 {"and":[{"field":"doc_type","op":"==","value":"周报表"}]}',
  auto_classify TINYINT DEFAULT 1,
  KEY idx_parent (parent_id)
);

CREATE TABLE tag (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64), type VARCHAR(32) COMMENT 'TIME/DEPT/PROJECT/SECRECY',
  created_by BIGINT
);

CREATE TABLE doc_tag (
  document_id BIGINT, tag_id BIGINT, PRIMARY KEY (document_id, tag_id)
);

CREATE TABLE archive_record (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  document_id BIGINT, data_record_id BIGINT,
  category_id BIGINT, workspace_id BIGINT,
  basis_type VARCHAR(16) COMMENT 'RULE/MODEL/HUMAN',
  basis_ref VARCHAR(128) COMMENT '命中规则ID或模型理由+证据片段',
  confidence DECIMAL(5,4), created_at DATETIME,
  KEY idx_doc (document_id)
);

CREATE TABLE document_distribution (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  document_id BIGINT NOT NULL COMMENT '被下发的文档（同一份）',
  source_owner_id BIGINT NOT NULL COMMENT '下发人',
  target_user_id BIGINT NOT NULL COMMENT '接收人',
  direction VARCHAR(16) COMMENT 'DOWNWARD/PEER',
  with_copy TINYINT DEFAULT 0 COMMENT '是否同时生成独立副本',
  copy_document_id BIGINT COMMENT '副本 document_id',
  acl_id BIGINT COMMENT '写入的 ACL 记录 id（权限落点）',
  status VARCHAR(16) COMMENT 'PENDING/ACCEPTED/REJECTED/REVOKED',
  trace_id VARCHAR(64), created_at DATETIME,
  KEY idx_target (target_user_id, status),
  KEY idx_source (source_owner_id, created_at),
  KEY idx_doc (document_id)
);

CREATE TABLE process_task (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  document_id BIGINT, data_record_id BIGINT,
  pipeline_code VARCHAR(64) COMMENT 'CLASSIFY_ONLY/FULL_PIPELINE',
  status VARCHAR(24),
  original_task_id BIGINT COMMENT '重试时指向原 FAILED task（阶段 3）',
  retry_count INT DEFAULT 0,
  trace_id VARCHAR(64), tokens INT DEFAULT 0, cost DECIMAL(10,4) DEFAULT 0,
  started_at DATETIME, finished_at DATETIME, KEY idx_status (status)
);

CREATE TABLE task_step (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT, step_name VARCHAR(32), status VARCHAR(16),
  input_digest TEXT, output_digest TEXT, duration_ms INT,
  snapshot_key VARCHAR(256) COMMENT 'MinIO: 只存 Prompt/输出文本，不存原文件',
  err_msg TEXT, created_at DATETIME,
  KEY idx_task (task_id)
);

CREATE TABLE agent_run (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id BIGINT,
  trigger_reason VARCHAR(32) COMMENT 'RECONSTRUCT/EXCEPTION/TASK_DRAFT',
  plan JSON, max_steps INT, used_steps INT,
  status VARCHAR(16) COMMENT 'RUNNING/SUCCESS/ESCALATED/FAILED',
  total_tokens INT, total_cost DECIMAL(10,4),
  started_at DATETIME, finished_at DATETIME, KEY idx_task (task_id)
);

CREATE TABLE agent_step (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  run_id BIGINT, seq INT, thought TEXT,
  tool_name VARCHAR(64), tool_args JSON, tool_result_digest TEXT,
  duration_ms INT, created_at DATETIME, KEY idx_run (run_id, seq)
);

CREATE TABLE review_queue (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  document_id BIGINT, data_record_id BIGINT,
  reason VARCHAR(32) COMMENT 'LOW_CONF/RULE_FAIL/CLASSIFY_UNCERTAIN/AGENT_FAIL',
  assignee_id BIGINT, status VARCHAR(16),
  human_payload JSON, corrected_category_id BIGINT,
  created_at DATETIME, handled_at DATETIME, KEY idx_status (status)
);

CREATE TABLE task_template (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(128),
  items_json JSON COMMENT '[{key,title,描述模板,默认工期,责任人角色}]',
  dept_id BIGINT, created_by BIGINT
);

CREATE TABLE task_book (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  template_id BIGINT, title VARCHAR(256),
  period_start DATE, period_end DATE,
  dept_id BIGINT, creator_id BIGINT,
  status VARCHAR(16) COMMENT 'DRAFT/PUBLISHED/CLOSED',
  published_at DATETIME, KEY idx_dept_period (dept_id, period_start)
);

CREATE TABLE task_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_book_id BIGINT, item_key VARCHAR(64),
  title VARCHAR(256), description TEXT, sort INT, due_at DATETIME
);

CREATE TABLE task_assignment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_book_id BIGINT, item_key VARCHAR(64),
  assignee_id BIGINT, title VARCHAR(256), description TEXT, due_at DATETIME,
  status VARCHAR(16) COMMENT 'TODO/DOING/DONE/BLOCKED',
  progress INT DEFAULT 0, receipt_text TEXT, receipt_at DATETIME,
  KEY idx_assignee (assignee_id, status)
);

CREATE TABLE task_receipt (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  assignment_id BIGINT, submitter_id BIGINT,
  content TEXT, attachments JSON, created_at DATETIME,
  KEY idx_assignment (assignment_id)
);

CREATE TABLE conversation (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  type VARCHAR(16) COMMENT 'TASK/DOC/REVIEW/DIRECT',
  ref_id BIGINT COMMENT '关联 task_assignment/document/review_queue',
  title VARCHAR(256), last_msg_at DATETIME,
  KEY idx_ref (type, ref_id)
);

CREATE TABLE conversation_member (
  conversation_id BIGINT, user_id BIGINT,
  role VARCHAR(16) COMMENT 'OWNER/MEMBER',
  last_read_msg_id BIGINT, PRIMARY KEY(conversation_id, user_id)
);

CREATE TABLE message (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  conversation_id BIGINT, sender_id BIGINT,
  content TEXT, msg_type VARCHAR(16) COMMENT 'TEXT/FILE/SYSTEM',
  file_asset_id BIGINT, created_at DATETIME,
  KEY idx_conv (conversation_id, id)
);

CREATE TABLE attachment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  message_id BIGINT, file_asset_id BIGINT, created_at DATETIME,
  KEY idx_message (message_id)
);

CREATE TABLE notification (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT, type VARCHAR(32), title VARCHAR(256),
  payload JSON, read_flag TINYINT DEFAULT 0, created_at DATETIME,
  KEY idx_user_read (user_id, read_flag)
);

CREATE TABLE audit_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  operator_id BIGINT, action VARCHAR(64),
  target_type VARCHAR(32), target_id BIGINT,
  data_scope VARCHAR(16), purpose VARCHAR(256) COMMENT '用途声明',
  ip VARCHAR(64), trace_id VARCHAR(64), created_at DATETIME,
  KEY idx_target (target_type, target_id), KEY idx_op (operator_id, created_at)
);

CREATE TABLE eval_dataset (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  doc_id BIGINT,
  gold_payload JSON COMMENT 'gold 结构化结果',
  gold_category_id BIGINT COMMENT 'gold 类目',
  source VARCHAR(16) COMMENT '人工标注/人工复核回流',
  is_holdout TINYINT DEFAULT 0 COMMENT '20% 保留集，不参与调参'
);

CREATE TABLE eval_run (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  prompt_version VARCHAR(32), model VARCHAR(64), dataset_size INT,
  fidelity DECIMAL(5,4) COMMENT '保真度（核心指标）',
  classify_accuracy DECIMAL(5,4),
  review_rate DECIMAL(5,4), agent_closure_rate DECIMAL(5,4),
  cost_per_doc DECIMAL(10,4), p95_ms INT,
  baseline_run_id BIGINT, created_at DATETIME
);

CREATE TABLE experience_case (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  doc_type VARCHAR(32), failure_pattern VARCHAR(255),
  effective_strategy TEXT, success_count INT, fail_count INT,
  embedding JSON, updated_at DATETIME
);
