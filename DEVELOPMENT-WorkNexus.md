# 知枢（WorkNexus）· 开发文档

> **文档状态**：v1.0（依据 `DESIGN.md` v1.0 设计定稿编写，阶段 1-10 结论已全部落地为可执行方案）
> **与设计文档的分工**：`DESIGN.md` 回答"是什么、为什么、决策结论"；本文回答"怎么落地"——模块划分、完整 DDL、实现伪代码、接口契约、开发顺序、工作单拆分与验收标准。
> **技术栈基线**：Java 25 + Spring Boot 4.2（对齐你现有 eip-admin 环境，简历技能可直接迁移）。
> **标记约定**：`【v1】` 最小可用必做；`【增强】` v1 跑通后做；`【开发时定】` 设计已定边界、具体值编码时确定（如工具入参 Schema、成本上限）。

---

## 0. 口径统一说明（重要）

`DESIGN.md` 保留了 10 阶段问答的演进痕迹，其中若干正文表述停留在早期阶段。本文一律按**最终确认结论**编写，以下是需要对齐的口径：

| 位置 | 陈旧表述 | 最终口径（本文采用） |
|---|---|---|
| 1.3 目标 | 关键字段 F1 ≥ 0.95、字段级召回率 | 核心指标 = **保真度**（原文片段→字段映射覆盖率），F1 不再作核心指标（阶段 6） |
| 6 章 AI 矩阵 | 字段结构化抽取"关键字段+置信度"、难例纠错 Agent | **原始信息全量结构化重构、无损**；Agent 是**统一处理层**（重构+例外+任务识别三场景）（阶段 3/5） |
| 8 章可靠性 | 幂等键去重、原文件与快照不可变留存 | **保存原文件（V4 起 object_key）+ 不去重；快照留存 Prompt/输出文本**（阶段 1 决策，W7-1 修订） |
| 8 章性能 | 结果缓存（同 hash + 同 schema 版本） | 缓存键改为 **document_id + Prompt/Schema 版本**，不按文件 hash（因不去重）（阶段 1） |
| 10 章里程碑 | "抽取"字样 | 统一改为"重构"（阶段 3） |
| 12 章简历简介 | "难例由 Agent 接管" | "Agent 统一处理（重构+例外补救+任务识别）"（阶段 5） |
| 补充章节 15 | 原设计只有资源级 ACL（授权查看） | 新增「下发」能力：推送留痕+可选副本+禁下级→上级+通知回执，与「分享」明确区分（D1） |

**另修正一处 DDL bug**：`DESIGN.md` 的 `category` 表出现两个 `sort` 列（重复定义会导致建表失败），本文 3.2 节已合并为一个。

---

## 1. 技术栈与工程环境

### 1.1 选型表

| 层次 | 选型 | 说明 |
|---|---|---|
| 语言/框架 | Java 25 + Spring Boot 4.2 | 对齐 eip-admin；Maven 管理 |
| 持久层 | MyBatis-Plus + MySQL 8.4 | 数据范围拦截器注入范围条件（阶段 2） |
| 缓存 | Redis 7 | 会话状态、结果缓存、令牌桶限流 |
| 异步 | 应用内事件 + 线程池起步 | 量大再上 RabbitMQ（阶段 9） |
| 对象存储 | MinIO | **只存 Prompt/输出文本快照**，不存原文件（阶段 1/3） |
| 实时推送 | SSE（处理进度）+ WebSocket（消息/通知） | 阶段 8 |
| AI 编排 | OpenAI 兼容网关直连 + Spring AI（可选） | 重构用大模型、分类用小模型（阶段 5） |
| 向量库 | Qdrant | 经验库/相似文档检索（复用你已有基础） |
| 可观测 | traceId + Prometheus/Grafana | 全链路串联（阶段 9） |
| 部署 | Docker Compose | 起步 app/mysql/redis/minio 四服务（阶段 9） |

> 【待验证】Spring AI / LangChain4j 对 Spring Boot 4.2 的兼容性。若踩坑，v1 直接用 HTTP 调用兼容网关，不引编排库。

### 1.2 环境准备

```bash
# 确认 JDK 25（Boot 4.2 要求）
java -version
# which -a java  # 检查 PATH 解析顺序，Oracle javapath shim 可能遮蔽 JDK

# 确认 Maven（完整路径，避开 git-bash 的 mvn shim 问题）
C:/Program\ Files/Java/apache-maven-3.9.16/bin/mvn.cmd -version

# 启动依赖服务（起步四服务）
docker compose up -d mysql redis minio
```

**解说**：`java -version` 是排障高频点——改了 `JAVA_HOME` 不等于 `PATH` 里的 `java` 变了，用 `which -a java` 看解析顺序。Maven 用完整路径是因为 git-bash 下的 `mvn` shim 曾报 classworlds 错。app 与依赖服务分开起，便于本地热部署调试。

---

## 2. 工程结构与模块划分

### 2.1 Maven 多模块（起步 5 个）

```
worknexus/
├── worknexus-common/        # 统一响应、错误码、常量、工具、traceId 上下文
├── worknexus-api/           # 启动入口、Controller、DTO、鉴权、SSE/WS 配置
├── worknexus-domain/        # 领域层：状态机、实体、领域事件、权限判定
├── worknexus-infra/         # 基础设施：MyBatis mapper、MinIO、Redis、Qdrant、模型网关
├── worknexus-pipeline/      # 处理流水线：PARSE/RECONSTRUCT/VALIDATE/CLASSIFY + Agent 运行时
└── worknexus-eval/          # 评测：标注集、保真度计算、回归跑批
```

**解说**：起步 5 个模块而非更多，把"处理流水线 + Agent"合在 `worknexus-pipeline`（它们是同一条主干，阶段 3/5 确认 LLM/Agent 是主干必经）。`domain` 放状态机和权限判定这类纯逻辑，便于单测。等某一步（如 OCR）成为瓶颈，再独立成模块。

### 2.2 包结构约定（以 pipeline 为例）

```
worknexus-pipeline/src/main/java/com/worknexus/pipeline/
├── state/        TaskStateMachine.java, TaskStatus.java        # 状态机
├── stage/        ParseStage.java, ReconstructStage.java,
│                 ValidateStage.java, ClassifyStage.java, ArchiveStage.java
├── agent/        AgentRuntime.java, ToolRegistry.java,
│                 tool/*.java                                   # 15 个工具实现
├── llm/          ModelGateway.java, PromptVersionManager.java
└── event/        DomainEventPublisher.java, listener/*.java
```

---

## 3. 数据模型（完整可执行 DDL）

> 全部表用 Flyway 管理版本。以下为 MySQL 8 语法，已修正 `DESIGN.md` 的 `category` 重复 `sort` 列问题。

### 3.1 组织与权限

```sql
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
```

**解说**：`dept` 与 `role` 各自 `parent_id` 自关联形成**两棵独立的树**（阶段 2）——部门树管组织归属，角色树管权限分级。`role_permission.grant_type` 支撑"下级继承上级、上级可裁剪"（`INHERITED`/`GRANTED`/`DENIED`）。`user.phone_cipher` 是 AES 加密后的手机号（阶段 9：敏感字段加密存库 + 展示脱敏），明文 `phone` 展示时脱敏为 `138****5678`。`approval` 记录角色/职位/部门创建的申请-批准全过程。

### 3.2 空间、资源与归档

```sql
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
```

**解说**：`file_asset`（导入元数据）→ `document`（解析后规范化文本与处理状态，非原文件）→ `data_record`（结构化字段）构成"文件→文档→数据"递进关系。直接导入 CSV/Excel/JSON 时**不建 document**，只建 `file_asset + data_record`（阶段 1）。`data_record.payload` 里带「原文片段→字段」映射，是保真度计算和 VALIDATE 覆盖检查的依据（阶段 5）。`category.sort` 是唯一列（DESIGN.md 里重复定义已修）。`archive_record.basis_ref` 保存分类依据，支撑"为什么归到这里"的可解释性。

**下发专用表（D1 确认）**：

```sql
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
```

**解说**：下发行为独立留痕，权限落到现有 ACL（`acl_id` 指向 ACL 记录），不另造权限体系。判定仍走 4.3 的权限判定链。`with_copy=1` 时生成独立副本，`data_record.source_type` 标 `DISTRIBUTED_COPY`。方向校验见 4.4。

**下发状态机（D2）**：

```text
PENDING --确认--> ACCEPTED --撤销--> REVOKED
   |
   +--拒绝--> REJECTED（终态）
```

- `PENDING`（待确认）：ACL 未生效，接收人不可访问；**确认后才写 ACL**。
- `ACCEPTED`（已接收）：ACL 生效，接收人只读；`with_copy=1` 此时生成副本。
- `REJECTED`（拒绝）：终态，不写 ACL。
- `REVOKED`（撤销）：ACL 立即失效，副本保留但标记「已撤销」不再更新。
- 非法迁移抛异常 + 写审计（沿用阶段 3 规则）。

### 3.3 处理任务与 Agent 轨迹

```sql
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
```

**解说**：`process_task.pipeline_code` 记录本次走哪条流水线；`original_task_id` 支撑"重试新建 task、原 task 保留 FAILED 终态"（阶段 3）。`task_step.snapshot_key` 仍指向 MinIO，但只存 Prompt/输出文本（阶段 1）。`agent_run.trigger_reason` 区分三类场景（阶段 5），`agent_step` 只记 thought/工具调用/结果摘要（trace 粒度，阶段 5）。

### 3.4 任务协同

```sql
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
```

**解说**：`task_template.items_json` 存任务项数组（阶段 7）。`task_book.status` 走 `DRAFT → PUBLISHED → CLOSED`。分发把模板任务项展开成多条 `task_assignment`（按人/岗位/部门三种，阶段 7）。`task_receipt` 存回执，`attachments` 是 JSON 数组引用 `file_asset`。

### 3.5 沟通与通知

```sql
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
```

**解说**：`conversation.type + ref_id` 实现"对象绑定会话"（决策一）——任务/文档/复核单各有会话线程，`DIRECT` 是直聊兜底。`conversation_member.last_read_msg_id` 是已读游标，未读数 = `count(id > last_read)`（阶段 8）。`message.msg_type=FILE` 时 `file_asset_id` 指向文件卡片（引用不重复上传）。

### 3.6 审计与评测

```sql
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
```

**解说**：`audit_log.purpose` 记录跨范围查询的用途声明，配合 `data_scope`/`trace_id` 支撑"谁看过我的信息"（阶段 2/3）。`eval_dataset.is_holdout` 标记 20% 保留集（阶段 6），`gold_payload + gold_category_id` 是人工标注冻结的标准答案。`eval_run` 记录 6 项指标（阶段 6），`fidelity`（保真度）是核心。

---

## 4. 领域层实现设计

### 4.1 状态机

```java
public enum TaskStatus {
    PENDING, PARSING, AGENT_RECONSTRUCTING, VALIDATING, CLASSIFYING,
    ARCHIVED, DONE, AGENT_HANDLING, MANUAL_REVIEW, FAILED;

    // 合法迁移表：键=当前状态，值=允许转入的状态集合（阶段 3）
    private static final Map<TaskStatus, Set<TaskStatus>> TRANSITIONS = Map.ofEntries(
        entry(PENDING,              Set.of(PARSING, FAILED)),
        entry(PARSING,              Set.of(AGENT_RECONSTRUCTING, CLASSIFYING, FAILED)), // 两模式分叉
        entry(AGENT_RECONSTRUCTING, Set.of(VALIDATING, AGENT_HANDLING, FAILED)),
        entry(VALIDATING,           Set.of(CLASSIFYING, AGENT_RECONSTRUCTING, MANUAL_REVIEW)), // ERROR 回重构
        entry(CLASSIFYING,          Set.of(ARCHIVED, MANUAL_REVIEW)),
        entry(AGENT_HANDLING,       Set.of(VALIDATING, MANUAL_REVIEW)),
        entry(ARCHIVED,             Set.of(DONE)),
        entry(MANUAL_REVIEW,        Set.of(ARCHIVED, FAILED)),
        entry(DONE,                 Set.of()),
        entry(FAILED,               Set.of())   // 终态，重试走新建 task
    );

    public boolean canTransitionTo(TaskStatus next) {
        return TRANSITIONS.getOrDefault(this, Set.of()).contains(next);
    }
}
```

```java
// 统一迁移入口：非法迁移抛异常 + 写审计（阶段 3）
@Service
public class TaskStateMachine {
    public void transition(ProcessTask task, TaskStatus next, String operator) {
        TaskStatus current = task.getStatus();
        if (!current.canTransitionTo(next)) {
            auditLog.record(operator, "ILLEGAL_TRANSITION", task.getId(), current.name() + "->" + next.name());
            throw new IllegalTransitionException(current, next); // 保持当前状态
        }
        task.setStatus(next);
        taskStepWriter.record(task, next); // 每步写 task_step
        if (next == FAILED || next == MANUAL_REVIEW) {
            domainEventPublisher.publish(new ReconstructFailedEvent(task.getId())); // 同步发布
        }
    }
}
```

**解说**：状态机集中管理，加规则只改一张表。`PARSING` 有两条出边（CLASSIFY_ONLY 走 CLASSIFYING，FULL_PIPELINE 走 AGENT_RECONSTRUCTING），对应两条流水线（阶段 3）。`VALIDATING` 报 ERROR 可回 `AGENT_RECONSTRUCTING`（最多 2 次，由 retry_count 控制），超次转 MANUAL_REVIEW。`FAILED` 是终态，重试走新建 task 并用 `original_task_id` 关联（阶段 3）。

### 4.2 数据范围拦截器（阶段 2）

```java
// MyBatis 拦截器：查询自动拼接数据范围条件，避免各处手写漏判
@Intercepts(@Signature(type = Executor.class, method = "query", args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
public class DataScopeInterceptor implements Interceptor {
    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        User ctx = SecurityContext.currentUser();
        DataScope scope = ctx.getRole().getDataScope(); // SELF/DEPT/DEPT_TREE/ALL
        String sqlFragment = switch (scope) {
            case SELF       -> " AND creator_id = " + ctx.getId();
            case DEPT       -> " AND dept_id = " + ctx.getDeptId();
            case DEPT_TREE  -> " AND dept_id IN (" + deptTreeIds(ctx.getDeptId()) + ")"; // 递归所有下级
            case ALL        -> " AND 1 = 1"; // 顶级角色
        };
        // 注入到 SQL（实际实现用 MyBatis-Plus 的 DataScope 插件或 JSqlParser 改写）
        return injectAndProceed(invocation, sqlFragment);
    }
}
```

**解说**：`DEPT_TREE` 递归**所有下级无层级限制**（阶段 2）——顶级角色递归全部，其余上级递归其所有下级。`ALL` 只对顶级角色（CEO）。跨部门显式授权（资源 ACL）时，授权范围叠加到原有范围之上取并集，但不突破资源级 ACL 的显式边界（阶段 10）。

### 4.3 权限判定链

```java
public boolean canAccess(User user, String permissionCode, Long resourceId, ResourceType type) {
    // 1. 功能权限：RBAC（角色树继承 + 裁剪）
    if (!permissionService.hasPermission(user, permissionCode)) return false;
    // 2. 数据范围：拦截器已注入，这里校验显式 ACL 叠加
    if (!dataScopeService.inScope(user, type, resourceId)) return false;
    // 3. 资源级 ACL：v1 只做文档级显式授权给个人，带到期回收（阶段 2）
    if (aclService.hasExplicitGrant(user, type, resourceId) && !aclService.isExpired(resourceId)) return true;
    // 4. 敏感访问：跨范围读要写审计（阶段 2）
    if (isCrossScopeRead(user, type, resourceId)) auditLog.recordPurpose(user, resourceId, purpose);
    return true;
}
```

**解说**：三层判定顺序是功能权限 → 数据范围 → 资源 ACL（阶段 2）。任务级/会话级显式授权 v1 不做。所有写操作 + 跨范围读 + 导出/批量下载必须写审计，普通只读列表查询不记（阶段 2 审计清单）。

### 4.4 下发方向校验（D1）

```java
public void checkDistributeDirection(User source, User target) {
    boolean targetIsAncestor = orgTree.isAncestor(target.getDeptId(), source.getDeptId())
                            || roleTree.isAncestor(target.getId(), source.getId());
    if (targetIsAncestor) {
        throw new ForbiddenException("40303", "禁止下级向上级下发文档");
    }
    // 其余（下级或平级）允许
}
```

**解说**：组织树 + 角色树双重判定，接收人是下发人祖先节点即拒绝（`40303`，D3 补进错误码表）。候选对象列表 = 自己 DEPT_TREE 递归下级 + 同级，前端过滤掉上级。

### 4.5 下发权限与生命周期实现（D2）

```java
// 创建下发：PENDING，ACL 暂不生效
public void distribute(DistributeCmd cmd) {
    checkDistributeDirection(currentUser(), cmd.getTargetUser());
    Distribution d = distributionRepo.save(buildPending(cmd)); // status=PENDING
    notificationRepo.push(cmd.getTargetUser(), "文档下发待确认", d.getId());
}

// 接收人确认：ACL 生效，接收人只读
@Transactional
public void accept(Long distributionId) {
    Distribution d = distributionRepo.get(distributionId);
    stateMachine.transition(d, ACCEPTED, "receiver"); // PENDING->ACCEPTED
    Long aclId = aclService.grant(d.getTargetUserId(), d.getDocumentId(), READ_ONLY);
    d.setAclId(aclId);
    if (d.getWithCopy()) {
        Long copyId = documentService.copyAsReadOnly(d.getDocumentId(), d.getTargetUserId());
        d.setCopyDocumentId(copyId);
    }
    notificationRepo.push(d.getSourceOwnerId(), "对方已接收下发", d.getId());
}

// 撤销：ACL 立即失效，副本保留标记已撤销
@Transactional
public void revoke(Long distributionId) {
    Distribution d = distributionRepo.get(distributionId);
    stateMachine.transition(d, REVOKED, "source"); // ACCEPTED->REVOKED
    aclService.revoke(d.getAclId());
    if (d.getCopyDocumentId() != null) documentService.markRevoked(d.getCopyDocumentId());
}
```

**解说**：`PENDING` 时接收人看不到文档；`accept()` 才写 ACL 并生成副本（只读）。撤销时 `aclService.revoke()` 立即生效，副本保留但标记「已撤销」不再更新。全程只读——接收人不可编辑、不可再转发。

**通知与审计（D3）**：

| 节点 | notification 推送对象 | audit_log |
|---|---|---|
| 创建下发 | 接收人（待确认） | ✅ |
| 确认接收 | 下发人 | ✅ |
| 拒绝 | 下发人 | ✅ |
| 撤销 | 接收人 | ✅ |
| 方向校验拒绝 | — | ✅ |

```java
@EventListener
public void onDistributed(DistributionCreatedEvent e) {
    notificationRepo.push(e.getTargetUserId(), "文档下发待确认", e.getDistributionId());
    auditLog.record(e.getSourceUserId(), "DISTRIBUTE_CREATE", "DOCUMENT", e.getDocumentId());
}
```

**解说**：全链路通知 + 关键节点全记审计（阶段 2 审计清单）。**不绑定会话**——下发是独立通知，不写 SYSTEM 消息。分享与下发是两个独立功能，前端分开入口、后端分开接口。

**级联失效（D4）**：源文档删除/归档时，所有 `ACCEPTED` 下发自动转 `REVOKED`、撤销 ACL、副本标记已撤销。

```java
@EventListener
public void onDocumentLifecycleChange(DocumentLifecycleEvent e) {
    if (e.isDeletedOrArchived()) {
        for (Distribution d : distributionRepo.findActiveByDocument(e.getDocumentId())) {
            stateMachine.transition(d, REVOKED, "system/cascade");
            aclService.revoke(d.getAclId());
            if (d.getCopyDocumentId() != null) documentService.markRevoked(d.getCopyDocumentId());
        }
    }
}
```

**解说**：复用 4.5 撤销逻辑，保证源文档失效时不会有"孤儿授权"残留。副本不计入评测集与处理量统计（D4）。

---

## 5. 核心流程实现

### 5.1 导入事务（阶段 1）

```java
@Transactional // 同一事务提交（阶段 1）
public ImportResult importDocument(ImportRequest req) {
    // 1. 建 file_asset（元数据 + V4 起 object_key；保存原文件、不去重）
    FileAsset asset = fileAssetRepo.save(buildAsset(req));
    // 2. 建 document（结构化文件导入时跳过）
    Document doc = null;
    if (req.getSourceType() == UPLOAD_DOC) {
        doc = documentRepo.save(buildDocument(req, asset));
    }
    // 3. 建 data_record（两种模式都建）
    DataRecord record = dataRecordRepo.save(buildRecord(req, doc, asset));
    // 4. 记 import_operation（导入行为持久化，阶段 1）
    importOperationRepo.save(buildOp(req, req.getImportMode(), SUCCESS, traceId));
    // 5. 事务提交后投递流水线（应用内事件，阶段 9）
    eventPublisher.publishAfterCommit(new DocumentImportedEvent(record.getId(), req.getImportMode()));
    return new ImportResult(doc != null ? doc.getId() : null, record.getId());
}
```

**解说**：`file_asset + document + data_record` 在同一事务提交（阶段 1）。结构化文件导入（CSV/Excel/JSON）不建 document，直接 `file_asset + data_record`。`import_operation` 记录导入行为持久化（用户明确要求）。流水线用"事务提交后事件"投递，避免事务未提交就消费。

### 5.2 CLASSIFY_ONLY 流水线（阶段 3）

```java
public void runClassifyOnly(Long dataRecordId) {
    // 1. PARSE：类型判定 + 版面归一化
    ParsedDoc parsed = parseStage.parse(dataRecordId);
    // 2. LLM 分类：给 LLM 一个「分类查询工具」，一次性返回类目，无循环、不进 Agent
    ClassifyResult result = classifyStage.classifyByLlm(parsed, /*withTool=*/queryCategoryTreeTool);
    // 3. 归档：写 archive_record + 通知
    archiveStage.archive(dataRecordId, result);
    stateMachine.transition(task, ARCHIVED, "system");
}
```

**解说**：CLASSIFY_ONLY 只走 `PARSE → CLASSIFY → ARCHIVED`，跳过 EXTRACT/VALIDATE（阶段 3）。分类通过给 LLM 一个"分类查询工具"一次性返回类目，无循环、不进 Agent，省成本。但仍建 `data_record`，payload 即导入的原始结构化内容（阶段 1）。

### 5.3 FULL_PIPELINE 流水线（阶段 3）

```java
public void runFullPipeline(Long dataRecordId) {
    // 1. PARSE：类型判定 + OCR + 表格还原 + 版面归一化
    ParsedDoc parsed = parseStage.parse(dataRecordId);
    // 2. AGENT 重构：分块→逐块重构→合并，无损保留原始信息
    AgentRun run = agentRuntime.execute(parsed, TriggerReason.RECONSTRUCT);
    // 3. VALIDATE：信息无损 + 格式合法
    ValidationResult vr = validateStage.validate(run.getPayload());
    int retry = 0;
    while (vr.hasError() && retry < 2) { // 最多重试 2 次（阶段 3/5）
        run = agentRuntime.execute(parsed, TriggerReason.EXCEPTION, vr.getIssues());
        vr = validateStage.validate(run.getPayload());
        retry++;
    }
    if (vr.hasError()) {
        stateMachine.transition(task, MANUAL_REVIEW, "system"); // 超次转人工，带 trace
        return;
    }
    // 4. CLASSIFY：规则命中 → LLM 兜底
    ClassifyResult cr = classifyStage.classify(run.getPayload());
    // 5. 归档 + 回流
    archiveStage.archive(dataRecordId, cr);
    stateMachine.transition(task, ARCHIVED, "system");
}
```

**解说**：FULL_PIPELINE 走完整链路，Agent 重构是主干必经（阶段 3）。`agent_run/agent_step` 每次重构都有 trace，是 agent 属性的直接证据。VALIDATE 报 ERROR 回 Agent 重做（最多 2 次），超次转 MANUAL_REVIEW。重构完成后分类、归档，人工复核结果回流评测集/规则库/经验库。

### 5.4 Agent 执行循环（阶段 5）

```java
public AgentRun execute(ParsedDoc doc, TriggerReason reason, List<Issue> issues) {
    AgentRun run = agentRunRepo.save(buildRun(doc, reason));
    // PLAN：模型输出结构化计划，落 agent_run.plan
    Plan plan = modelGateway.plan(buildPrompt(doc, reason, issues, toolRegistry.describeAll()));
    run.setPlan(plan);
    int step = 0;
    while (step < plan.getMaxSteps() && !plan.isConverged()) {
        // ReAct：思考 → 选工具 → 执行 → 观察
        Thought t = modelGateway.think(buildContext(doc, run, issues));
        ToolResult tr = toolRegistry.get(t.getToolName()).execute(t.getArgs());
        // trace：只记 thought + 工具调用 + 结果摘要（阶段 5）
        agentStepRepo.save(buildStep(run, ++step, t, tr));
        // 每步后重跑校验，通过即收敛
        if (validateStage.validate(tr.getPayload()).isOk()) plan.setConverged(true);
    }
    run.setStatus(plan.isConverged() ? SUCCESS : ESCALATED);
    return run;
}
```

**解说**：Plan-Execute + ReAct 保留（阶段 5），`max_steps=8`、超时 120s、成本上限可配。护栏：工具白名单 + 参数校验、同工具同参重复调用检测、修正值必须带原文证据、高风险动作（发布任务、跨空间归档）需人工确认。`agent_step` 只记 thought/工具调用/结果摘要（trace 粒度，阶段 5）。

### 5.5 VALIDATE 实现（阶段 3/5）

```java
public ValidationResult validate(ReconstructPayload payload) {
    List<Issue> issues = new ArrayList<>();
    // 1. 信息无损：检查「原文片段→字段」映射是否覆盖原文全部信息
    double coverage = coverageCalculator.compute(payload.getSourceMapping(), payload.getOriginalText());
    if (coverage < LOSSLESS_THRESHOLD) issues.add(Issue.error("INFO_LOSS", coverage));
    // 2. 格式合法：类型 + 枚举
    if (!typeValidator.check(payload)) issues.add(Issue.error("TYPE_MISMATCH"));
    if (!enumValidator.check(payload)) issues.add(Issue.error("ENUM_OUT_OF_RANGE"));
    return new ValidationResult(issues);
}
```

**解说**：阶段 3 明确了 VALIDATE **只查"信息无损 + 格式合法"**，不再查必填缺失（因为全量重构本就不该丢信息）。`coverage` 用「原文片段→字段映射」覆盖率计算，低于阈值报 `INFO_LOSS` ERROR。阈值 `LOSSLESS_THRESHOLD` 开发时定（【开发时定】）。

### 5.6 断点续跑（阶段 3）

```java
public void resumeFromLastSuccess(ProcessTask task) {
    // 记录最后成功完成的 step_name，从该步骤的下一步续跑
    TaskStep lastOk = taskStepRepo.findLastSuccess(task.getId());
    List<Stage> stages = pipelineFor(task.getPipelineCode()); // 两条流水线
    int nextIndex = lastOk == null ? 0 : stages.indexOf(lastOk.getStage()) + 1;
    for (int i = nextIndex; i < stages.size(); i++) {
        stages.get(i).execute(task);
    }
}
```

**解说**：断点续跑从最后成功完成步骤的下一步恢复（阶段 3），不重跑已成功步骤。`task_step` 逐步记录输入输出摘要与快照 key，是恢复的数据基础。

---

## 6. Agent 与 AI 集成

### 6.1 模型网关（阶段 5）

```java
@Component
public class ModelGateway {
    // 统一网关可切 DeepSeek/Qwen/vLLM（阶段 5）
    public String reconstruct(String prompt, String docType) {
        return call(MODEL_LARGE, prompt, withSchema(true)); // 重构用大模型
    }
    public ClassifyResult classify(String prompt) {
        return call(MODEL_SMALL, prompt, withTool(queryCategoryTreeTool)); // 分类用小模型
    }
}
```

**解说**：模型网关统一配（DeepSeek/Qwen/vLLM 可切），重构用大模型、分类用小模型（阶段 5）。所有调用带缓存、限流、token 计量与成本归集。缓存键 = `document_id + Prompt/Schema 版本`（阶段 1 修正：不按文件 hash，因为不去重）。

### 6.2 工具注册（阶段 5，15 个工具）

```java
@Component
public class ToolRegistry {
    private final Map<String, AgentTool> tools = new HashMap<>();
    // SPI 注册：15 个工具按场景注册，共享工具池（阶段 5）
    @PostConstruct
    public void init() {
        // 重构专用
        register(new ParseStrategyTool(), new OcrRegionTool(), new SegmentDocumentTool(),
                 new AssembleStructureTool(), new ValidateLosslessTool());
        // 例外补救
        register(new RefetchOrReparseTool(), new SearchSimilarDocsTool(),
                 new QueryCategoryTreeTool(), new QueryDbSnapshotTool(), new ApplyPatchTool());
        // 通用
        register(new LookupUserOrDeptTool(), new ProposeArchiveTool(),
                 new NotifyOwnerTool(), new EscalateToHumanTool());
        // 任务识别
        register(new CreateTaskDraftTool());
    }
    public AgentTool get(String name) { return tools.get(name); }
}
```

**解说**：15 个工具三场景共享（阶段 5）——重构专用 5 个、例外补救 5 个、通用 4 个（其中 `ocr_region`、`search_similar_docs`、`query_category_tree` 跨场景复用）、任务识别 1 个。每个工具的入参/出参 Schema 留待开发时定（【开发时定】）。注册用 SPI，新增工具只加实现类。

### 6.3 Prompt 版本管理（阶段 6）

```java
// Prompt 与模型版本化，变更跑评测回归（阶段 6）
public record PromptVersion(String code, int version, String content, String model) {}

public String render(String code, Map<String, Object> vars) {
    PromptVersion pv = promptRepo.findLatest(code);
    return Template.render(pv.content(), vars); // 如 reconstruct.v3 用大模型
}
```

**解说**：Prompt 与模型版本化，变更自动跑评测（`POST /eval/runs`），保真度低于基线阈值阻断发布（阶段 6）。`eval_run.prompt_version` 记录本次评测用的版本。

---

## 7. 评测实现

### 7.1 保真度算法（阶段 6）

```java
public double computeFidelity(ReconstructPayload payload, GoldDataset gold) {
    // 保真度 = 重构结果能还原原文原始信息的比例
    // = 原文片段→字段映射 覆盖 gold 标注的原始信息点的比例
    Set<String> originalInfoPoints = gold.extractInfoPoints(); // gold 标注的信息点
    Set<String> coveredByMapping = payload.getSourceMapping().keySet();
    int covered = intersection(originalInfoPoints, coveredByMapping).size();
    return (double) covered / originalInfoPoints.size(); // 全覆盖=1.0
}
```

**解说**：保真度 = 「原文片段→字段映射」覆盖率（阶段 6）——映射覆盖原文全部信息 = 1.0，遗漏越多分越低。这是本项目区别于普通抽取项目的核心指标。gold 标注的信息点包括"时间、成果、人员数量、预算数量"等细粒度字段（用户强调的字段完整性）。

### 7.2 评测跑批与回归

```java
@PostMapping("/eval/runs")
public EvalRun runEval(EvalRequest req) {
    List<EvalSample> samples = evalRepo.loadSamples(req.isHoldoutOnly()); // 可选只跑保留集
    EvalResult r = new EvalResult();
    for (EvalSample s : samples) {
        ReconstructPayload p = pipeline.reconstruct(s.getOriginal());
        r.addFidelity(computeFidelity(p, s.getGold()));
        r.addClassify(classifyStage.classify(p) == s.getGoldCategory());
    }
    EvalRun run = evalRunRepo.save(r.toRun(req.getPromptVersion(), req.getModel()));
    // 回归门禁：保真度低于基线阈值阻断发布（阶段 6）
    if (run.getFidelity() < baseline.getFidelity() - TOLERANCE) {
        throw new RegressionBlockedException(run, baseline);
    }
    return run;
}
```

**解说**：评测集 60-100 份真实文档，20% 保留集（`is_holdout=1`）不参与任何调参（阶段 6）。指标全集 = 保真度 + 分类准确率 + 人工复核率 + 例外闭环率 + 单条成本 + P95。人工复核修正样本自动进候选池，确认后入评测集，形成闭环。

---

## 8. 接口契约

### 8.1 REST 全表

| 分组 | 接口 |
|---|---|
| 认证与组织 | `POST /auth/login`、`GET /org/tree`、`CRUD /org/users`、`GET /org/users/{id}/profile`、`POST /org/approvals/{id}/approve` |
| 空间与资源 | `GET /workspaces`、`POST /files/upload`、`GET /documents`、`GET /documents/{id}`、`POST /documents/{id}/reclassify` |
| 下发与分享 | `POST /documents/{id}/distribute`（批量目标+with_copy）、`GET /distributions/mine`、`POST /distributions/{id}/accept`、`POST /distributions/{id}/reject`、`POST /distributions/{id}/revoke`、`POST /documents/{id}/share`（ACL 授权） |
| 导入与处理 | `POST /imports`（文档/结构化数据 + import_mode）、`GET /process-tasks/{id}`、`GET /process-tasks/{id}/stream`(SSE)、`POST /process-tasks/{id}/retry` |
| 复核 | `GET /reviews`、`POST /reviews/{id}/submit`、`POST /reviews/{id}/approve-agent` |
| 分类 | `GET /categories/tree`、`POST /categories`、`PUT /categories/{id}/rule` |
| 任务协同 | `CRUD /task-templates`、`POST /task-books`、`POST /task-books/{id}/publish`、`GET /task-assignments/mine`、`PUT /task-assignments/{id}/progress`、`GET /task-books/{id}/summary` |
| 沟通 | `GET /conversations`、`POST /conversations`、`GET /conversations/{id}/messages`、`POST /conversations/{id}/messages`、`WS /ws/notify` |
| 治理 | `GET /audit-logs`、`GET /metrics/efficiency`、`POST /eval/runs`、`GET /eval/runs/{id}/diff` |
| 对外能力 | `POST /openapi/v1/imports`、MCP Server：`submit_import` / `query_documents` / `create_task_draft` |

**统一响应体**：

```json
{ "code": 0, "message": "ok", "data": { }, "traceId": "a1b2c3d4" }
```

**解说**：`code=0` 成功，非 0 为业务错误码（见 8.2）。`traceId` 贯穿 REST→流水线→Agent→LLM（阶段 9）。阶段 1 已去掉幂等键，写接口不再要求 `Idempotency-Key`。列表接口统一分页与数据范围过滤。

### 8.2 错误码表（阶段 10）

| code | 类别 | 含义 |
|---|---|---|
| 0 | 成功 | ok |
| 40001 | 参数 | 参数错误 / Schema 不匹配 |
| 40101 | 认证 | 未登录 / token 失效 |
| 40301 | 权限 | 功能权限不足 |
| 40302 | 权限 | 数据范围越权 |
| 40303 | 权限 | 下发方向非法（下级向上级下发） |
| 40401 | 资源 | 资源不存在 |
| 42201 | 业务 | 文档解析失败 |
| 42202 | 业务 | 校验 ERROR（信息有损/格式非法） |
| 42203 | 业务 | 分类不确定 |
| 50001 | 系统 | 内部错误（查 traceId） |

### 8.3 SSE 进度流

```
event: step
data: {"step":"AGENT_RECONSTRUCTING","status":"RUNNING","progress":50,"traceId":"..."}

event: done
data: {"status":"ARCHIVED","resultId":456}
```

**解说**：用 SSE 推处理进度，每个事件带 `step` 和 `progress`，前端实时显示流水线走到哪一步。traceId 与 REST 响应一致，便于串联排查。

### 8.4 会话协议（阶段 8）

```text
连接：WS /ws/chat?token=xxx
推送：{"type":"MESSAGE","conversationId":1,"message":{...}}
断线重连：前端带 last_read_msg_id 调 GET /conversations/{id}/messages?after={lastReadId} 拉增量
通知：WS /ws/notify 推 {"type":"NOTIFY","notificationId":1,"title":"..."}
```

**解说**：WS 推送新消息，断线后按 `last_read_msg_id` 拉增量（阶段 8）。系统消息由状态变更自动写（重构完成/任务发布/复核结果）。未读数 = `count(id > last_read)`。

---

## 9. 权限与安全实现

### 9.1 字段级可见性 + 脱敏（阶段 2/9）

```java
public Object maskSensitive(Object value, String fieldCode, User viewer) {
    // 阶段 2：sensitivity 级别 + 管理员按角色配白名单，两者结合
    if (visibilityPolicy.isVisible(viewer, fieldCode)) return value;
    // AES 加密存库，展示脱敏（阶段 9）
    if (fieldCode.equals("phone")) return maskPhone((String) value); // 138****5678
    return "***";
}
```

**解说**：字段级可见性 = `sensitivity` 级别 + 管理员按角色配白名单（阶段 2）。敏感字段 AES 加密存库、展示脱敏，密钥走环境变量（`AES_SECRET_KEY`，阶段 9）。员工信息访问走"用途声明 + 授权范围 + 审计留痕"，本人可在个人中心查"谁看过我的信息"。

### 9.2 审计触发点（阶段 2）

| 操作 | 是否写 audit_log |
|---|---|
| 所有写操作（导入/重构/归档/分发/复核/改判） | ✅ |
| 跨范围读（领导查下属完整信息） | ✅（含 purpose） |
| 导出 / 批量下载 | ✅（二次确认 + 单独审计） |
| 普通只读列表查询 | ❌ |

---

## 10. 任务协同与会话实现

### 10.1 任务书分发（阶段 7）

```java
public void publishTaskBook(Long bookId, DistributeMode mode) {
    TaskBook book = taskBookRepo.get(bookId);
    List<TaskItem> items = taskItemRepo.findByBook(bookId);
    List<User> targets = switch (mode) {
        case BY_PERSON   -> specifiedUsers;
        case BY_POSITION -> userRepo.findByPosition(positionId);
        case BY_DEPT     -> userRepo.findByDept(deptId);
    };
    for (User u : targets) {
        for (TaskItem item : items) {
            taskAssignmentRepo.save(buildAssignment(book, item, u)); // 展开成多条
        }
        notificationRepo.save(buildNotify(u, "新任务书发布"));
        conversationService.createOrJoin("TASK", bookId, u); // 任务会话
    }
    book.setStatus(PUBLISHED);
}
```

**解说**：按人/岗位/部门三种分发都支持，展开成多条 `task_assignment`（阶段 7）。发布时创建通知 + 任务会话。完成率 = 已 DONE 数/总数，逾期 = 当前时间 > `due_at` 且状态非 DONE，回执汇总 = 按人聚合回执文本（阶段 7）。周报导出 Markdown 表格 + 结构化字段，Agent 只生成草稿、主管确认后发布（责任在人）。

### 10.2 系统消息（阶段 8）

```java
// 状态变更自动写 SYSTEM 消息到绑定会话
@EventListener
public void onReconstructFinished(ReconstructFinishedEvent e) {
    conversationService.appendSystemMessage("DOC", e.getDocumentId(), "无损重构完成，保真度=" + e.getFidelity());
}
```

**解说**：重构完成、任务发布、复核结果三类状态变更自动写 SYSTEM 消息到绑定会话（阶段 8）。会话成员由业务对象推导（TASK/DOC/REVIEW），DIRECT 双人。

---

## 11. 非功能实现

### 11.1 可靠性

- 断点续跑：从最后成功步骤的下一步恢复（5.6）。
- 失败重试：新建 task，`original_task_id` 关联原 FAILED task（阶段 3）。
- 重构重试：Agent 内最多 2 次，超次转 MANUAL_REVIEW（阶段 3/5）。
- 领域事件：同步发布，失败记日志（阶段 10），不做复杂异步重试。
- 每日备份；快照（Prompt/输出文本）不可变留存 MinIO（阶段 1）。

### 11.2 性能

- 导入异步化（应用内事件 + 线程池，阶段 9）。
- OCR/LLM 调用令牌桶限流；结果缓存键 = `document_id + Prompt/Schema 版本`。
- 列表查询走覆盖索引；WebSocket 单节点承载演示规模。
- **验收**：真实压测 20 并发导入，P95 从埋点数据统计（阶段 9，不写空目标）。

### 11.3 可观测

- traceId 贯穿 REST → 流水线 → Agent → LLM 调用（阶段 9）。
- Prometheus 指标：处理量、成功率、复核率、Agent 闭环率、token 成本、P95 耗时。
- Grafana 看板 + 结构化日志 + 异常告警。

---

## 12. 开发环境与部署

### 12.1 docker-compose.yml（起步四服务）

```yaml
services:
  app:
    build: .
    ports: ["8080:8080"]
    depends_on: [mysql, redis, minio]
    env_file: .env
  mysql:
    image: mysql:8.4
    environment: { MYSQL_ROOT_PASSWORD: ${MYSQL_ROOT_PASSWORD} }
    volumes: ["mysql-data:/var/lib/mysql"]
  redis:
    image: redis:7
  minio:
    image: minio/minio
    command: server /data --console-address ":9001"
volumes:
  mysql-data:
```

**解说**：`depends_on` 只保证启动顺序、不保证服务就绪，app 里要做连接重试。密码从 `.env` 读，不写进 compose。具名卷 `mysql-data` 保证容器删除后数据不丢。RabbitMQ/监控看板增强阶段再加（阶段 9）。

### 12.2 .env.example

```bash
MYSQL_ROOT_PASSWORD=
REDIS_HOST=redis
MINIO_ENDPOINT=http://minio:9000
MINIO_ACCESS_KEY=
MINIO_SECRET_KEY=
AES_SECRET_KEY=          # 敏感字段加密密钥（阶段 9）
LLM_GATEWAY_URL=         # OpenAI 兼容网关
LLM_API_KEY=
QDRANT_HOST=             # 经验库/相似文档检索
```

**解说**：所有密钥走环境变量，不入库、不进 git。`AES_SECRET_KEY` 是敏感字段加密密钥（阶段 9）。`LLM_GATEWAY_URL` 指向可切换的兼容网关（DeepSeek/Qwen/vLLM）。

### 12.3 初始化 SQL 与演示账号

**初始化顺序**：建库 → 组织/角色/权限表 → 顶级 CEO 账号 → 初始分类树 → 初始角色权限。
**演示账号**：CEO（顶级）、部门主管、普通职员、复核员各一（阶段 9/10）。

**提交前敏感文件检查**：

```bash
git status --short
git ls-files | grep -E '(^|/)(\.env|.*\.log|target/|dist/)' || echo "clean"
```

**解说**：`.env` 含密码、`*.log` 可能含 trace 和敏感字段、`target/` 是构建产物，都不该进仓库。每次 commit 前跑一遍。

---

## 13. 开发顺序与工作单（W1-W6）

> 你做产品经理（拆工作单、审查验收），写代码与 git 提交交给 Claude Code。每个工作单含目标/范围/要求/验收命令，要求贴真实输出，最多 3 轮 continue。

### W1 — 骨架 + 权限地基

| 工作单 | 目标 | 验收 |
|---|---|---|
| W1-1 | 项目骨架 + 5 模块 + Flyway + 完整 DDL | `mvn -q test` 通过；Flyway migrate 成功建全部表 |
| W1-2 | 状态机 + 两条流水线枚举 + 非法迁移审计 | 状态机单测全过（含非法迁移） |
| W1-3 | RBAC + 两棵树 + 数据范围拦截器 + 顶级 CEO 初始化 | 权限单测：DEPT_TREE 递归、越权拦截 |

> **W1 状态：已完成（2026-12-22）**。三个工作单均经 PM 亲自重跑验收、逐单 commit + push。
> - W1-1 `3b9da3f`：`bash mvn-local.sh test` BUILD SUCCESS，SchemaMigrationTest 断言 37 表，MySQL `worknexus` 实测 37 表（不含 flyway_schema_history）。
> - W1-2 `aa536a5`：`bash mvn-local.sh -pl worknexus-domain -am test` BUILD SUCCESS，TaskStateMachineTest 110 用例全过。
> - W1-3 `848f3f4`：`bash mvn-local.sh -pl worknexus-domain,worknexus-infra -am test` BUILD SUCCESS，RbacTest 7 用例全过；全量 `bash mvn-local.sh test` 共 118 用例全过，Flyway V2 种子落地（CEO/VP/DEPT_MANAGER/STAFF 四角色 + 7 权限）。
> - 技术栈实测：Spring Boot 4.2.0 + Java 25 + MyBatis-Plus 3.5.19（boot4 starter），MySQL 8.4:3307。凭据走 gitignored `.env`，未入仓。
> - 注：工作单表写"5 模块"，实际按开发文档 2.1 节建 6 模块（含 worknexus-eval 占位），已与 Claude Code 对齐。

### W2 — 导入与主干闭环

| 工作单 | 目标 | 验收 |
|---|---|---|
| W2-1 | 导入事务 + import_operation + 两种模式分流 | 导入接口集成测试：三表同事务 |
| W2-2 | PARSE + FULL_PIPELINE 主干 + SSE 进度 | 样例文档端到端跑通，task_step 每步有记录 |
| W2-3 | CLASSIFY_ONLY 链路（LLM 分类工具） | 结构化文件导入→分类→归档跑通 |

> **W2 状态：已完成（2026-12-22）**。三单逐单验收、逐单提交推送。
> - W2-1 commit `2cc0244`：`ImportService.importDocument` 加 `@Transactional`，file_asset + document(仅 UPLOAD_DOC) + data_record + import_operation 四表同提交；事务提交后经 `@TransactionalEventListener(AFTER_COMMIT)` 发布 DocumentImportedEvent。验收：`bash mvn-local.sh -pl worknexus-api -am test`，ImportIntegrationTest 3 例（四表同提交 / IMPORT_STRUCT 不建 document / 300 字符 fileName 触发 STRICT 回滚四表 0 行）。
> - W2-2 commit `1c995b9`：FULL_PIPELINE 主干用 W1 的 TaskStateMachine 走 PENDING->PARSING->AGENT_RECONSTRUCTING->VALIDATING->CLASSIFYING->ARCHIVED->DONE，每步写 task_step；ProgressHub 用强类型 SseEmitter 推送进度；POST /api/pipeline/full、GET /api/pipeline/tasks/{taskId}/progress。Agent/VALIDATE/Classify 本阶段为可替换桩，W3 换 LLM 实现。验收 Build SUCCESS，PipelineIntegrationTest 2 例 + ProgressHubTest 1 例。
> - W2-3 commit `1f48d6d`：CLASSIFY_ONLY 链路，CategoryQueryTool 接口 + RuleCategoryQueryTool（按 category.rule_expr 规则匹配，W3/W6 可换 LLM 实现），ClassifyOnlyService 走 PENDING->PARSING->CLASSIFYING->ARCHIVED->DONE 写 3 条 task_step 并同步 data_record.category_id。验收 ClassifyOnlyIntegrationTest 1 例全过。
> - 全量回归：`bash mvn-local.sh -pl worknexus-api -am test` = 117(domain) + 8(api) 用例全过，BUILD SUCCESS。
> - 技术说明：持久层沿用 JdbcTemplate（未引入 MyBatis-Plus）；infra 增 domain 依赖（ImportService 需复用 SourceType/PipelineCode），pipeline 增 spring-boot-starter-webmvc（ProgressHub 强类型 SseEmitter），均为必要依赖。凭据仍走 gitignored `.env`。

### W3 — Agent + VALIDATE + 分类归档

| 工作单 | 目标 | 验收 |
|---|---|---|
| W3-1 | Agent 运行时：Plan-Execute + ReAct + 15 工具注册 | 重构 trace 落 agent_run/agent_step 可查 |
| W3-2 | VALIDATE（信息无损 + 格式合法）+ 重试≤2 + 转人工 | 构造信息有损样例，验证重试与超次转人工 |
| W3-3 | 智能分类三级策略 + 归档记录 + 可解释 | 规则命中/LLM兜底/人工确认三路径测试 |

> **W3 状态：已完成（2026-12-22）**。三单逐单验收、逐单提交推送。
> - W3-1 commit `d00d877`：Agent 运行时 Plan-Execute + ReAct，domain 新增 TriggerReason/AgentPlan/Thought/Issue；pipeline 新增 ModelGateway 接口 + StubModelGateway（确定性离线桩）、AgentTool + 15 个工具（ToolRegistry 注册，白名单/同参重复检测/max_steps=8/cost cap）、AgentRuntime、AgentTraceRepository。ReconstructStage 委托 AgentRuntime，trace 落 agent_run/agent_step。验收：AgentRuntimeIntegrationTest 1 例 + ToolRegistryTest 3 例。
> - W3-2 commit `9a5b1ab`：真实 VALIDATE（CoverageCalculator 覆盖率阈值 LOSSLESS_THRESHOLD=0.8 + FormatValidator 枚举/JSON 类型），ValidateResult 保留旧签名兼容 W2；PipelineOrchestrator 校验失败以 EXCEPTION 触发 Agent 重跑，最多 2 次，仍失败转 MANUAL_REVIEW 并写 review_queue(reason=AGENT_FAIL)。验收：ValidateIntegrationTest 2 例（有损样例重试并转人工 / 合法样例仍 DONE）。
> - W3-3 commit `2813e41`：SmartClassifyService 三级策略（规则命中 RULE -> LLM 兜底 MODEL -> 人工确认写 review_queue CLASSIFY_UNCERTAIN），basis_ref 记录可解释理由；ModelGateway 增 classify 方法由 StubModelGateway 离线实现（doc_type 关键词 -> category.name）；POST /api/pipeline/classify-smart。验收：SmartClassifyIntegrationTest 3 例（规则/LLM/人工三路径）。
> - 全量回归：`bash mvn-local.sh -pl worknexus-api -am test` = 117(domain) + 17(api) 用例全过，BUILD SUCCESS。
> - 技术说明：W3 交付时 ModelGateway 为确定性离线桩，接口签名预留以后接真实模型；agent trace 只写 agent_run/agent_step，task_step 保持 W2 的 5 条。凭据走 gitignored `.env`。
> - 后续更新（2026-12-22，commit `2d95e3f`）：已接入真实 DeepSeek（OpenAI 兼容 /chat/completions），新增 HttpModelGateway + ModelGatewayConfig，provider 默认 stub、设 LLM_PROVIDER=http 切真模型；key/base-url 只在 gitignored `.env`，代码只写占位符。端到端实测分类返回 basisType=MODEL、confidence=0.95。全量回归 135 用例（117 domain + 18 api）通过。

### W4 — 复核回流 + 评测

| 工作单 | 目标 | 验收 |
|---|---|---|
| W4-1 | 复核台 + 人工改判回流（评测集/规则库/经验库） | 改判后 eval_dataset 新增样本 |
| W4-2 | 保真度计算 + 评测跑批 + 回归门禁 | 评测报告出真实保真度数字，回归阻断生效 |

> **W4 状态：已完成（2026-12-22）**。两单逐单验收、逐单提交推送。
> - W4-1 commit `5c50ab2`：ReviewService（@Transactional 改判回流：review_queue -> HANDLED、data_record.category_id 回写、eval_dataset 新增 source=人工复核回流 样本、experience_case upsert、可选 rule_expr 更新）+ ReviewController（GET /api/reviews、POST /api/reviews/{id}/submit、POST /api/reviews/{id}/approve-agent）。验收：ReviewIntegrationTest 3 例（改判回流/非法 JSON 无副作用/approve-agent 不写评测集）。
> - W4-2 commit `77f3395`：worknexus-eval 终于落地实现（FidelityCalculator 保真度=gold infoPoints 被 sourceMapping 覆盖比例、EvalService 六指标跑批+回归门禁 TOLERANCE=0.02+@Transactional 回滚、EvalRunException）+ EvalController（POST /api/eval/runs，回归阻断返回 409）。评测默认纯计算，不调用任何 LLM/外网。验收：EvalIntegrationTest 3 例（保真度/分类准确率 1.0 / 回归阻断且 eval_run 不增 / holdoutOnly 只跑保留集）。
> - 全量回归：`bash mvn-local.sh test` 全模块通过（117 domain + 24 api = 141 用例），BUILD SUCCESS。
> - 端到端补验：起应用 provider=stub，GET /api/reviews 返回 200；POST /api/reviews/{id}/submit 返回 evalDatasetId、eval_dataset 行数 +1、review 状态 HANDLED；POST /api/eval/runs 在无样本且存在高基线时返回 409 回归阻断。评测指标口径：gold 标注信息点覆盖率，非 F1。

### W5 — 任务协同 + 会话

| 工作单 | 目标 | 验收 |
|---|---|---|
| W5-1 | 任务书模板/分发/回执/周报导出 | 三种分发方式测试，周报 Markdown 导出 |
| W5-2 | 对象绑定会话 + WS + 通知 + 已读游标 | WS 推送 + 断线增量拉取测试 |

> **W5 状态：已完成（2026-12-22）**。两单逐单验收、逐单提交推送。
> - W5-1 commit `fd90427`：TaskService（模板 CRUD/从 items_json 展开 task_item/三种分发 BY_PERSON/BY_POSITION/BY_DEPT 展开 task_assignment + notification/回执/进度/完成率与逾期汇总/Markdown 周报，重复发布先清理旧 assignment 再生成）+ TaskController（POST /api/tasks/task-templates、/task-books、/task-books/{id}/publish、/assignments/{id}/receipt、PUT /assignments/{id}/progress、GET /task-books/{id}/summary、/weekly-report）。验收：TaskIntegrationTest 7 例（三种分发条数/完成率逾期/周报 Markdown/重复发布/非法参数）。
> - W5-2 commit `3b0d95b`：ConversationService（createOrJoin 按 type+ref_id 复用会话、成员由 OWNER/MEMBER 推导、appendMessage 写 SYSTEM/TEXT/FILE 并推送、listMine 未读数=count(id > last_read_msg_id)、messagesAfter 增量拉取并推进游标、markRead）+ ConversationPushHub（按 /topic/conversation/{id} 维护强类型回调，无反射）+ NotifyWebSocketHandler/WebSocketConfig（/ws/notify，客户端 subscribe/unsubscribe 主题）+ ChatController（GET/POST /api/chat/conversations、messages、read）。worknexus-api/pom.xml 加 spring-boot-starter-websocket 4.2.0（已确认本地可解析）。验收：ChatIntegrationTest 4 例（会话复用/未读游标与增量/SYSTEM 消息/端点注册与 publish 回调）。
> - 全量回归：`bash mvn-local.sh test` 全模块通过（117 domain + 35 api = 152 用例），BUILD SUCCESS。
> - 端到端补验：起应用 provider=stub，用 stdlib WebSocket 客户端真实握手 /ws/notify（101）-> 订阅 /topic/conversation/11 -> REST POST 一条 TEXT 消息 -> 收到服务端推来的帧且 content 一致，证明 WS 推送链路真实可达（非仅 bean 级断言）。
> - 说明：本阶段通知落 notification 表，任务发布暂不自动写 SYSTEM 会话消息（设计 10.2 的三类状态变更联动留待 W6 演示串联时接）。

### W6 — 治理 + 部署 + 演示

| 工作单 | 目标 | 验收 |
|---|---|---|
| W6-1 | 审计日志 + 提效看板 + traceId 全链路 | 跨范围读审计可查，traceId 串联 |
| W6-3A | V3 `document_acl` 表 + AclService + 分享接口 + 方向校验 40303 + 统一异常处理 | ACL 授权/过期/回收 + 方向拒绝 40303 |
| W6-3B | 下发状态机 + 回执 + 通知审计 + 副本撤销 + 只读查看 40302 | 下发→确认→只读查看→撤销全链路 |
| W6-2A | fat jar + Dockerfile + docker-compose 四服务 + .env.example | `docker compose up` 四容器 Up、迁移成功 |
| W6-2B | MCP Server（POST /mcp，三工具） | JSON-RPC initialize/tools/list/tools/call 用例 |
| W6-2C | README + API.md + 演示脚本 + fixture | `bash scripts/demo.sh` 四条主线 DEMO OK |

> 注：W6 实施时由原 3 单拆为 6 单（W6-3 因 ACL 表缺失拆 A/B，W6-2 因容器/MCP/文档脚本拆 A/B/C）；W1-W5 另有 LLM 接入补丁 1 单（`2d95e3f`）。合计交付 20 个工作单。

> **W6 状态：已完成（2026-12-22）**。六单逐单验收、逐单提交推送。
> - W6-1 commit `5caaeda`：`TraceContext`（worknexus-common）+ `TraceIdFilter`（读/写 X-Trace-Id，finally 清理）+ `AuditService`/`MetricsService`（worknexus-pipeline）+ `AuditController`（GET /api/audit-logs、POST /api/audit-logs/cross-scope-read）+ `MetricsController`（GET /api/metrics/efficiency）；4 个流水线/导入 Controller 的 traceId 缺省回落 `TraceContext.current()`。验收：GovernanceIntegrationTest 4 例。
> - W6-3A commit `10873c0`：Flyway `V3__document_acl.sql` 补 `document_acl` 表（设计 4.3 引用但 37 表 DDL 缺失；表数断言同步 37 -> 38），`AclService`（grant/revoke/hasExplicitGrant/isExpired）、`DirectionChecker`（部门树 + 角色树严格祖先判定）、`ForbiddenException` + `GlobalExceptionHandler`（40303 -> 403）、`ShareController`（POST /api/documents/{id}/share 写 SHARE_GRANT 审计）、`SourceType.DISTRIBUTED_COPY`。验收：AclDirectionIntegrationTest 3 例。
> - W6-3B commit `cbbfc22`：`DistributionService`（PENDING -> ACCEPTED/REJECTED、ACCEPTED -> REVOKED；accept 授予 READ_ONLY ACL、withCopy 复制 document + 最新 data_record 为 DISTRIBUTED_COPY；revoke 回收 ACL 并把副本 document.status 置 REVOKED；方向拒绝写 DISTRIBUTE_DIRECTION_DENIED 审计后再抛 40303；非法迁移写 DISTRIBUTE_ILLEGAL_TRANSITION 审计；view 无显式授权抛 40302）+ `DistributionController`（distribute/accept/reject/revoke/mine/view）。验收：DistributionIntegrationTest 4 例。
> - W6-2A commit `c114db8`：`worknexus-api/pom.xml` 加 `spring-boot-maven-plugin`（fat jar 约 25MB）、根 `Dockerfile`（eclipse-temurin:25-jre，拷贝预构建 jar）、`.dockerignore`、`docker-compose.yml`（app/mysql/redis/minio 四服务 + mysql-data/minio-data 具名卷 + mysql healthcheck；minio 用 pgsty/minio:latest，因官方 minio/minio 在 Docker Hub 已下架）、`.env.example`（全占位）；`.gitignore` 放行 README.md / API.md。实测：`docker compose up -d --build` 四容器全部 Up，新库自动跑 V1/V2/V3 迁移，`GET :8081/api/metrics/efficiency` 返回 200。
> - W6-2B commit `9858c1f`：`McpController`（POST /mcp，JSON-RPC 2.0：initialize / notifications/initialized / tools/list / tools/call，三工具 submit_import、query_documents、create_task_draft；未知 method 返回 -32601）。验收：McpIntegrationTest 6 例。
> - W6-2C commit `1ecc8ef`：`README.md`、`API.md`、`scripts/demo.sh` + `scripts/demo-fixture.sql`（幂等演示数据 dept 1-3 / role CEO-VP-STAFF / user 101-104 / workspace 1 / category 1）。实测：起 fat jar（:18090）跑 `BASE_URL=http://localhost:18090 bash scripts/demo.sh` 四条主线全过并输出 DEMO OK（导入-流水线-归档、classify-smart needHuman=true -> 人工改判写 eval_dataset、任务模板-任务书-发布-回执-周报、下发-确认-只读查看 200-撤销后 403 40302-反向下发 403 40303-审计四行），收尾 MCP tools/list 三工具与看板 200。
> - 全量回归：`bash mvn-local.sh test` 全模块通过（117 domain + 52 api = 169 用例），BUILD SUCCESS。
> - 已知未串联项（保留说明）：设计 10.2 的三类状态变更自动写 SYSTEM 会话消息仍未接入业务路径，通知只落 notification 表；演示主线 2 用 classify-smart 的 needHuman -> 人工改判路径展示，未走 Agent 自动补救子分支。
> - W7-1 已翻转阶段 1 "不存原文件" 决策为保存原文件（MinIO 对象存储），并引入 V4 迁移（`file_asset.object_key` / `bucket`）与 `StorageService`（stub/MinIO）、`FileController`（上传/预签名下载/元数据）。

### 演示主线清单（四条）

1. **导入 → 无损重构 → 归档**：展示结构化重构 + 保真度。
2. **低置信 → Agent 补救 → 人工确认**：展示 Agent 闭环。
3. **任务书 → Agent 识别 → 分发回执**：展示任务协同。
4. **导入 → 下发 → 下级确认 → 只读查看 → 撤销**（D4 新增）：展示文档下发与分享的区分。

> **保底切线**（阶段 10 保留）：若 W3 末 Agent 效果不达标，冻结 Agent 自动写库（降级为"只诊断不写库"）；若 W5 协同做不完，会话只保留"任务会话 + 系统消息"。

### 未排期待办（W1-W6 外溢，未纳入 W6 验收）

> 以下是已识别但**没有**排进 W1-W6 验收范围的项，均未实现、无 commit。需要做时再单独开工作单。

| 编号 | 事项 | 现状 | 为什么没进 W6 |
|---|---|---|---|
| B-1 | 设计 10.2：重构完成/任务发布/复核结果三类状态变更自动写 SYSTEM 会话消息 | **W7-5 已完成（提交 `2e4a815`）**：`SystemMessageService` 自动写 TASK/REVIEW 绑定会话并补业务成员 | 已关闭 |
| B-2 | 演示主线 2 的 Agent 自动补救子分支 | **W7-6 已完成（提交 `e19f250`）**：demo 主线 2B 用非法 doc_type 触发 EXCEPTION 补救并打印 agent_run/agent_step 证据 | 已关闭 |
| B-3 | Redis / MinIO 实际接入 | MinIO **W7-1..W7-4 已完成**（对象存储 + 上传/下载/导入/快照/附件）；**用户决定 Redis 不做** | MinIO 已关闭，Redis 不再排期 |
| B-4 | Qdrant 相似检索 / 经验库向量检索 | **W8-2 已完成（提交 `f448f42`）**：本地 BGE-small-zh 512 维向量化，`SearchSimilarDocsTool` 接入真实召回，10 条中文样本 recall@3=1.0 | 已关闭 |
| B-5 | 20 并发导入压测与 P95 / Prometheus 指标暴露 | **W8-3 已完成（提交 `359b79e`）**：`/actuator/prometheus` 200，`scripts/loadtest.sh` 20 并发实测 P95=33.022ms、错误率 0% | 已关闭 |
| B-6 | `document_distribution.acl_id` 指向的分享记录仅在 accept 时生成，未做 share 到期定时回收任务 | **W8-1 已完成（提交 `88755e4`）**：`AclExpiryService` 定时/手动回收，`ACL_EXPIRE` 审计落库 | 已关闭 |

### W7 - 对象存储（大档）+ 验收补强（全部完成）

> 决策（2026-12-22）：翻转阶段 1 "原文件不保存" 为 "保存原文件 + 留存 Prompt/输出快照"，并纳入 MinIO 大档：原文件上传下载、导入链路打通、快照留存、回执/聊天附件，同时补收 W6 漏收的 B-1/B-2。Redis 与 Qdrant 暂不排期。
>
> 执行方式同 W1-W6：每单写 `docs/W7-x-TASK.md` -> 委派 Claude Code -> PM 亲自重跑验收与看 diff -> 逐单 commit + push。
> 存储实现策略：优先用 S3 兼容客户端（MinIO Java SDK 或 AWS SDK v2，先验证依赖可解析；若离线则用 JDK HttpClient + SigV4 兜底）；默认 provider 为内存桩保证 `bash mvn-local.sh test` 离线通过，`STORAGE_PROVIDER=minio` 切真 MinIO。所有密钥走 gitignored `.env`。

| 工作单 | 目标 | 关键改动 | 验收 | 依赖 |
|---|---|---|---|---|
| W7-1 | 存储地基 + 原文件上传/预签名下载 + 决策回写 | V4 迁移给 `file_asset` 加 `object_key`/`bucket`；`worknexus-infra` 加 `StorageService`（put/presign/delete）与 MinIO/桩双实现；`worknexus-api` 加 `POST /api/files/upload`（multipart，图片/视频/PDF）、`GET /api/files/{id}/url`（短期预签名）、`GET /api/files/{id}`；私有桶自动创建、对象键 `w/{workspaceId}/yyyyMM/{uuid}.{ext}`、multipart 大小上限 + `workspace.quota_bytes` 校验；DESIGN.md 297/354 与开发文档决策索引回写 | StorageIntegrationTest（桩：上传入库/预签名/删除/配额拒绝/非法类型拒绝）+ compose 起 MinIO 做真实上传下载手工验证 | 无 |
| W7-2 | 导入链路与原文件打通 | `POST /api/imports` 支持 `fileAssetId` 复用已上传对象（不再重复插 `file_asset`）；未传时保持旧 JSON 导入兼容；图片/视频可作为仅登记元数据的文件上传，不要求可解析文本 | ImportStorageIntegrationTest（带 fileAssetId 导入、无 fileAssetId 回归、四表事务）+ `scripts/demo.sh` 加"先上传再导入"步骤 | W7-1 |
| W7-3 | `task_step.snapshot_key` 快照留存 | 流水线 PARSE/RECONSTRUCT/VALIDATE/CLASSIFY 各步把 Prompt/输出文本写不可变对象快照（内容寻址 `snapshots/{taskId}/{step}-{hash}.txt`）并回写 `task_step.snapshot_key`；新增 `GET /api/tasks/{taskId}/snapshots/{step}` 读回；失败步骤也写输入快照 | SnapshotIntegrationTest（full pipeline 后每步 snapshot_key 非空且内容可复现）+ 看板/SSE 不受影响 | W7-1 |
| W7-4 | 回执附件与聊天 FILE 消息 | `TaskService.submitReceipt` 的 `attachmentsJson` 与聊天 `FILE` 消息绑定 `fileAssetId`，校验存在并返回预签名 URL；审计覆盖文件访问 | AttachmentIntegrationTest（回执附件、聊天 FILE 消息、无授权访问拒绝） | W7-1 |
| W7-5 | B-1 三类状态变更自动写 SYSTEM 会话消息 | 重构完成（PipelineOrchestrator）、任务发布（TaskService.publishBook）、复核结果（ReviewService.submit/approveAgent）同步写 SYSTEM 消息到绑定会话；失败记日志不阻断主链路 | SystemMessageIntegrationTest 3 例 + 真实进程验证 `GET /api/chat/conversations/{id}/messages` 出现 SYSTEM | 无（可与 W7-1 并行） |
| W7-6 | B-2 主线 2 走 Agent 补救 + 全链路回归 | demo 主线 2 构造校验失败样本，触发 Agent EXCEPTION 补救与重试，展示 `agent_run`/`agent_step` 证据；demo 加文件下载与快照展示；全量测试 + compose 四服务（含 MinIO）实测 | `bash mvn-local.sh test` 全绿、`bash scripts/demo.sh` 输出 DEMO OK、`docker compose up -d --build` 四容器 Up 且真实对象上传下载通过 | W7-1..W7-5 |

> 排期顺序：W7-1 -> W7-2/W7-3/W7-4（可串行，均依赖 W7-1）-> W7-6；W7-5 独立可插前。W7 完成后 B-1/B-2/B-3(MinIO) 关闭，B-3(Redis)、B-4(Qdrant)、B-5、B-6 仍为未排期。
>
> **W7-1 已完成（2026-12-22，commit `52c000d`）**：V4 加 `file_asset.object_key`/`bucket`（38 表不变）；`io.minio:minio:8.5.15` + `StorageService`/`InMemoryStorageService`（默认 stub 离线）/`MinioStorageService`（私有桶懒创建、SigV4 预签名）；`FileController` 的 `POST /api/files/upload`（扩展名/大小/`workspace.quota_bytes` 校验 + `FILE_UPLOAD` 审计）、`GET /api/files/{id}/url`、`GET /api/files/{id}`；决策回写。PM 验收：`bash mvn-local.sh test` 173 用例全绿（117 domain + 56 api，含 StorageIntegrationTest 4 例）；真实 MinIO 端到端（compose 起 `pgsty/minio:latest` + fat jar `STORAGE_PROVIDER=minio`）上传 218B PNG -> 预签名 URL -> 下载字节完全一致、元数据可读。
> **W7-2 已完成（2026-12-22，commit `2957b9a`）**：`ImportRequest.fileAssetId` + `ImportService` 复用已上传 `file_asset`（校验 `object_key` 非空、空元数据回填、不重复插行）、`payloadJson` 为空写 `{}` 支持图片/视频仅登记元数据；`API.md` 补 `/api/imports` 与 `/api/files` 三接口；`scripts/demo.sh` 主线 1 改为"先上传文本与 PNG -> 预签名 URL -> 带 fileAssetId 导入 -> 流水线"。顺带修复 `StorageIntegrationTest` 曾污染 demo workspace(id=1) 配额的测试隔离问题（迁到 99001 并 @AfterEach 清理，fixture 显式把 workspace 1 配额抬到 1GiB）。PM 验收：`bash mvn-local.sh test` 177 用例全绿（117 domain + 60 api，含 ImportStorageIntegrationTest 4 例）；起 fat jar 跑 `BASE_URL=http://localhost:18090 bash scripts/demo.sh` -> `DEMO OK`（文本 fileAssetId 502 与图片 503 上传/导入、图片仅登记文档 549、文本流水线 550/792/394 全通）。
> **W7-3 已完成（2026-12-22，commit `d510dcd`）**：`SnapshotService`（内容寻址 key `snapshots/{taskId}/{step}-{sha256前12位}.json`，序列化失败降级 String.valueOf，存储写失败 best-effort 不挂主链路）+ `PipelineOrchestrator.runStep` 成功/失败两路径均写快照并落 `task_step.snapshot_key` + `GET /api/tasks/{taskId}/snapshots/{step}` 读回接口 + `API.md` 更新。PM 验收：`bash mvn-local.sh test` 180 用例全绿（117 domain + 63 api，含 SnapshotIntegrationTest 3 例、AgentRuntimeIntegrationTest、PipelineIntegrationTest）；起 fat jar 跑 demo 输出 `DEMO OK`，实查 `GET /api/tasks/456/snapshots/RECONSTRUCT` 返回 `snapshots/456/RECONSTRUCT-e0938a62d9a4.json` 与完整输出 JSON。
> **W7-4 已完成（2026-12-22，commit `71701fe`）**：`FileAssetService`（校验 object_key 非空、兼容旧纯文件名附件、预签名、写 `FILE_ATTACH`/`FILE_URL_READ` 审计）；`TaskService.submitReceipt` 校验 attachments 中的 `fileAssetId`；`ConversationService` 对 FILE 消息强制 `fileAssetId` 并给 `MessageItem` 增加 `fileUrl`；`FileController./url` 可选 userId 与访问审计；`API.md` 同步。PM 验收：`bash mvn-local.sh test` 184 用例全绿（117 domain + 67 api，含 AttachmentIntegrationTest 4 例）；起 fat jar 跑 demo `DEMO OK`，真实上传 PNG(asset 675) -> 会话 138 发 FILE 消息 161 -> 返回 fileUrl 且 `GET messages` 读回同 URL。
> **W7-5 已完成（2026-12-22，commit `2e4a815`）**：B-1 补收：`SystemMessageService` 对重构完成（PipelineOrchestrator DONE）、任务发布（TaskService.publishBook）、复核结果（ReviewService.submit/approveAgent）自动写 SYSTEM 消息到 TASK/REVIEW 绑定会话，按业务 assignee/uploader 补会话成员，失败只记日志不阻断主链路，`API.md` 同步。PM 验收：`bash mvn-local.sh test` 188 用例全绿（117 domain + 71 api，含 SystemMessageIntegrationTest 4 例）；起 fat jar 跑 demo `DEMO OK`，HTTP 实测 `POST /api/chat/conversations` 加入 TASK/251 会话后 `GET messages` 返回 SYSTEM「任务发布：任务书 251 已发布给 1 人」。
> **W7-6 已完成（2026-12-22，commit `e19f250`）**：B-2 补收与收官：`scripts/demo.sh` 主线 2B 导入非法数字 doc_type，实测 `agent_run.trigger_reason=EXCEPTION`、`agent_step=2`、任务转 MANUAL_REVIEW，并打印 `VALIDATE` 快照；主线 1 增加预签名 URL 真实下载 + `cmp` 字节一致断言与 `RECONSTRUCT` 快照展示；`FileController` 补 stub 内存对象下载端点；`docker-compose.yml` 的 app 默认接 compose MinIO；`AgentRemediationIntegrationTest` 与 `StorageIntegrationTest` 新用例。PM 验收：`bash mvn-local.sh test` 190 用例全绿（117 domain + 73 api）；`bash -n scripts/demo.sh` 通过；起 fat jar 跑 `BASE_URL=http://localhost:18090 bash scripts/demo.sh` 输出 `DEMO OK` 且含「下载字节一致 sizeBytes=36」「trigger_reason=EXCEPTION, agent_step=2」「RECONSTRUCT/VALIDATE snapshotKey」；compose app/mysql/minio 三服务 Up（宿主 6380 被其他项目的 redis 占用，等效起 `worknexus-redis-alt` 于 6381 并 Up），另起 fat jar `STORAGE_PROVIDER=minio` 连 compose MinIO 实测上传 28B 文本 -> 预签名 URL -> 下载字节一致；容器与进程均已清理。至此 W7 六单全部完成，B-1/B-2 与 MinIO(B-3) 关闭，Redis/Qdrant/压测/ACL 回收仍未排期。

### W8 - 运维增强与检索增强（全部完成）

> 用户决策（2026-12-22）：Redis 不做；ACL 定时回收要做（W8-1）；Qdrant 与压测/Prometheus 均要做（W8-2/W8-3），embedding 用本地开源中文模型 BGE-small-zh（512 维，Apache-2.0，权重随 Maven 依赖下载到本机 .m2），运行时不联外网；默认 stub provider 保证离线测试全绿。
>
> 执行方式同 W1-W7：工作单落 `docs/W8-x-TASK.md` -> 委派 Claude Code -> PM 亲自重跑验收与看 diff -> 逐单 commit + push。

| 工作单 | 目标 | 关键改动 | 状态 |
|---|---|---|---|
| W8-1 | B-6 ACL 到期定时回收 | `AclExpiryService` 批量把到期 `document_acl` 从 ACTIVE 转 EXPIRED 并写 `ACL_EXPIRE` 审计；`@EnableScheduling` 定时扫描 + `POST /api/documents/acl/expire` 手动触发；查询时判过期保留双保险 | **已完成（commit `88755e4`）** |
| W8-2 | Qdrant 相似检索（已完成） | `EmbeddingService` 封装本地中文 BGE-small-zh（512 维，langchain4j 依赖，权重随 Maven 下载）；`VectorStoreService` 走 Qdrant REST（stub/qdrant 双 provider）；`SearchSimilarDocsTool` 替换 0 匹配桩；复核经验案例与归档文档向量化；compose 加 qdrant 服务；10 条标注样本 recall@3 >= 0.6 | **已完成（commit `f448f42`）** |
| W8-3 | 压测与 Prometheus（已完成） | actuator + micrometer-registry-prometheus 暴露 `/actuator/prometheus`；`scripts/loadtest.sh` 20 并发导入压测，输出 P50/P95/P99、错误率、吞吐 JSON；业务看板 `/api/metrics/efficiency` 保留 | **已完成（commit `359b79e`）** |

> **W8-1 已完成（2026-12-22，commit `88755e4`）**：`AclExpiryService` 批量把到期 ACTIVE 授权转 EXPIRED 并逐条写 `ACL_EXPIRE` 审计，`@EnableScheduling` 默认 60 秒扫描，`POST /api/documents/acl/expire` 手动触发；查询时判过期保留双保险。PM 验收：`bash mvn-local.sh test` 191 用例全绿（117 domain + 74 api，含 AclExpiryIntegrationTest 4 例）；起 fat jar 跑 `bash scripts/demo.sh` 输出 `DEMO OK`，新增 ACL 段实测 `expiredCount=1` 且到期回收后 `GET /api/documents/{id}/view?userId=104` 返回 403/40302；进程已清理。委派过程中生成的临时 `DemoRunnerTempTest.java` 已由 PM 删除，未入仓。
> **W8-2 已完成（2026-12-22，commit `f448f42`）**：`EmbeddingService` 封装本地中文 BGE-small-zh（512 维，Maven 权重随依赖下载）与 `VectorStoreService`（Qdrant REST、stub/qdrant 双 provider、失败降级）；`SearchSimilarDocsTool` 接入真实召回，`ReviewService.submit`/`ArchiveStage` 分别索引经验案例与文档文本；compose 加 qdrant 服务，README/API 与评测脚本同步。PM 验收：`bash mvn-local.sh test` 194 用例全绿（117 domain + 77 api，含 VectorSearchIntegrationTest 3 例），离线 `-o` 重跑通过；起 compose qdrant + fat jar（`VECTOR_PROVIDER=qdrant`）跑 demo `DEMO OK`，集合 `worknexus` 为 512 维 Cosine 且写入点位；`bash scripts/vector-eval.sh` 对 10 条中文样本 `recall@3=1.0000 (10/10) PASS`。实测首次评测因 Qdrant v1.20 查询 API 需 `query` 而非 `vector` 键返回 400，已由 Claude Code 修复后复测通过；fat jar 实测约 211MB（较之前约 +162MB，含 ONNX/tokenizer 传递依赖），README 已按实测修正。进程与容器已清理。
> **W8-3 已完成（2026-12-22，commit `359b79e`）**：api 引入 actuator + micrometer-registry-prometheus，`GET /actuator/prometheus` 暴露 JVM/HTTP 指标（带 `application=worknexus` 标签），原业务看板 `/api/metrics/efficiency` 保留；新增 `scripts/loadtest.sh` 支持并发/轮次/可选 P95 门槛，结果 JSON 只写临时目录。PM 验收：`bash mvn-local.sh test` 195 用例全绿（117 domain + 78 api，含 PrometheusIntegrationTest），`bash -n scripts/loadtest.sh` 通过；起 fat jar 实测 `/actuator/prometheus` HTTP 200 且含 `http_server_requests_seconds_bucket`；`BASE_URL=http://localhost:18090 CONCURRENCY=20 ROUNDS=100 bash scripts/loadtest.sh` 实测 100/100 成功、错误率 0%、P50=18.383ms、P95=33.022ms、P99=124.823ms、吞吐 10.188req/s；另以 `MAX_P95_MS=1` 验证门槛失败退出 1。进程已清理。至此 W8 三单全部完成，B-1..B-6 全部关闭（Redis 按用户决定不做）。

### W9 - 认证鉴权与部署可观测（全部完成）

> 用户决策（2026-12-23）：先做 W9-0 到 W9-3；本轮已全部完成。

- **W9-0 compose 回归验收（已完成，commit `07642e6`）**：将独立容器 `worknexus-mysql` 的数据卷（222.5MB）迁入 compose 项目 `worknexus` 的 `worknexus_mysql-data`，并把 `docker-compose.yml` mysql 端口对齐到 3307，使 `worknexus-mysql-1` 与 `worknexus-minio-1` 同属 `worknexus` 项目、`worknexus_default` 网络；删除多余的旧容器和备份卷；`scripts/demo.sh` 默认 `DB_CONTAINER` 同步改为 `worknexus-mysql-1`。PM 验收：`STORAGE_PROVIDER=minio` 起 fat jar 连 compose MySQL + MinIO 跑 `demo.sh` 输出 `DEMO OK`（下载字节一致 sizeBytes=36、快照读回、Agent EXCEPTION 补救、ACL 到期回收 403），MinIO `worknexus` 桶内确认有真实对象文件。
- **W9-1 登录鉴权与 RBAC 落地（已完成，commit `31168a7`）**：V5 迁移给 `user` 加 `password_hash` 列（不含任何口令/哈希值）；JDK PBKDF2WithHmacSHA256 加盐哈希 + 常量时间比对；HMAC-SHA256 签名令牌（uid/username/exp）；`POST /api/auth/login`、`GET /api/auth/me`；`AuthFilter` 与 `RbacPolicy` 按 method+path 校验 `doc:read`/`doc:write`/`doc:distribute`/`task:write`/`user:manage`/`role:manage`，支持角色树继承与 DENIED 剔除，401/403 统一错误码 40100/40304；默认 `AUTH_ENABLED=false` 保证离线测试与 demo 零改动通过，启用后需令牌。`AuthIntegrationTest` 8 例。PM 验收：`bash mvn-local.sh test` 203 用例全绿（117 domain + 86 api），package BUILD SUCCESS；起 fat jar 设 `AUTH_ENABLED=true` 实测：无令牌 401/40100、错口令 401/40100、篡改令牌 401/40100、`boss`（CEO）登录 200 且 `/api/auth/me` 返回 7 权限、`staff` 访问 `/api/users` 403/40304、`boss` 通过 RBAC；V5 迁移在 dev 库执行成功；进程已清理。
- **W9-2 部署可观测与镜像瘦身（已完成，commit `4d85326`）**：`ExternalBgeSmallZhEmbeddingModel` 用 `OnnxBertBiEncoder(Path, Path, PoolingMode.CLS)` 从外挂路径加载权重（与原内置模型同 CLS 池化、512 维），`EmbeddingService` 按 `worknexus.vector.model-path` 切换并保留本地内置回退；Dockerfile 三阶段：alpine 解出 `bge-small-zh.onnx` + tokenizer（91MB）到外挂卷并从 jar 删除约 53MB 模型依赖，Spring Boot 4.2 用 `-Djarmode=tools extract` 拆四层，JRE 运行层按层 COPY；compose 加 `model-data` 卷与 `VECTOR_MODEL_PATH`，并新增 `prometheus`（9090）、`grafana`（3000，口令来自 `.env` 的 `GRAFANA_ADMIN_PASSWORD`）与 `monitoring/` 告警规则/看板。PM 验收：`bash mvn-local.sh test` 204 用例全绿（117 domain + 87 api，含 `ExternalEmbeddingModelTest` 一致性与 512 维断言），package BUILD SUCCESS；`docker compose -p worknexus up -d --build app prometheus grafana qdrant` 六容器 Up，应用 `/actuator/health` 与 `/actuator/prometheus` 200，`worknexus_model-data` 卷内权重 91MB，Prometheus 目标 `worknexus=up` 且 3 条告警规则加载成功，Grafana `/api/health` 200 且自动配置 Prometheus 数据源与 WorkNexus 看板；compose app 跑 `vector-eval.sh` 得 recall@3=1.0000 (10/10) PASS，外挂权重起本地 fat jar 跑 `demo.sh` 输出 `DEMO OK`（真实 MinIO 下载 + Qdrant 召回）。实测 Spring Boot 4.2 移除 `layertools` 改用 `tools` jarmode，且 `alpine:3` 拉取超时改用本地 `alpine:latest`，均已修正；compose 内 app 的预签名 URL 指向内部主机名 `minio`，宿主直接跑 demo 需把 `MINIO_ENDPOINT` 指到 `http://localhost:9000`。验证进程与新增容器已停止，mysql/minio 保持运行。
- **W9-3 性能深挖（已完成，commit `73d9ebc`）**：`application.yml` 新增 7 项 `spring.datasource.hikari` 参数（可由 `DB_POOL_*` 覆盖，默认 `maximum-pool-size=30`、`minimum-idle=10`、`connection-timeout=10000ms`）；新增 `scripts/loadtest-matrix.sh` 并发梯度脚本、`HikariConfigTest` 与入仓 `PERFORMANCE.md` 调优报告。PM 验收：`bash mvn-local.sh test` 205 用例全绿（117 domain + 88 api），package 与 `bash -n scripts/loadtest-matrix.sh` 通过；真实 MySQL 上跑 20/50/100 × 100 请求矩阵与 400 请求 @100 并发持续负载，调优前（`DB_POOL_MAX=10`）持续负载 P95=307.914ms / P99=1888.915ms / 吞吐 13.013 req/s、Hikari active 峰值 10 且 pending=2；调优后（`DB_POOL_MAX=30`）P95=21.469ms（降约 93%）/ P99=63.678ms（降约 97%）/ 吞吐 13.529 req/s、active 峰值 1 且 pending=0；两组均 0% 错误、无连接超时、`Threads_running` 2-6、`innodb_trx` 无 LOCK WAIT，定位真实瓶颈为 MySQL `innodb_flush_log_at_trx_commit=1` 下每请求 4 行单事务提交开销，而非连接池容量或行锁。进程已清理，mysql/minio 保持运行。至此 W9 四单全部完成。

### W10 - 前端页面设计开发（全部完成）

> 用户决策（2026-12-23）：风格选 StyleKit `dashboard-layout` 骨架 + `corporate-clean` 组件（表格局部 `data-dense`），技术栈 Vue 3 + Vite + JavaScript（`<script setup>`）；按每阶段 1-2 个模块细分为 W10-0 到 W10-10，规格见 `docs/FRONTEND-SPEC.md`（gitignored 工作文档）。

- **W10-0 前端骨架与风格系统（已完成，commit `9674cdc`）**：新增 `frontend/` Vite 工程（Vue 3 + vue-router 4），`vite.config.js` 代理 `/api`、`/mcp`、`/actuator`、`/ws` 到 `localhost:18090`；`tokens.css` 以 CSS 变量落地 `corporate-clean` 色板/圆角/阴影/200ms 过渡与 2px 偏移焦点环，以及 `dashboard-layout` 深色 256px 侧栏与 64px 顶栏；`AppShell.vue` 固定侧栏 + 分组导航 + `aria-current` 高亮 + `<768px` 抽屉 + `/actuator/health` 状态指示；`api/client.js` 统一封装请求、401 事件、文件上传、MCP JSON-RPC 与 WebSocket 订阅；`.gitignore` 忽略 `frontend/node_modules/`、`frontend/dist/`。PM 验收：`npm run build` 成功（dist/index.html 495B、JS 100.44kB、CSS 8.01kB）；`npm run dev -- --port 5173` 实测 `/` 与 `/imports` 均 HTTP 200；浏览器实测 1280px 侧栏 256px/主区 1024px 无横向溢出、375px 抽屉展开与收起后 `x=-256`、无 JS 错误；`stylekit_lint_code(corporate-clean)` 15 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例全绿；敏感词扫描 CLEAN，无 node_modules/dist 入仓；验收 dev server 已按用户同意停止。
- **W10-1 登录/演示模式与总览看板（已完成，commit `1261237`）**：新增 `api/auth.js`、`stores/auth.js`（响应式鉴权状态，无 Pinia）、`views/LoginView.vue` 与 `views/DashboardView.vue`；路由守卫控制未登录跳转 `/login?redirect=...`，`AppShell.vue` 顶栏新增用户标识与退出按钮；总览以 4 列 KPI 网格展示 `GET /api/metrics/efficiency` 的 10 项指标（比例字段按 0-1 与百分比兼容并在 title 标注原始值）、紧凑审计表与快捷入口，含加载/错误重试/空态。PM 验收：`npm run build` 成功（JS 117.66kB、CSS 18.42kB）；`npm run dev -- --port 5173` 实测 `/login` 与 `/` 均 HTTP 200；浏览器实测未登录访问 `/` 跳 `/login`、空提交显示 VALIDATION、演示模式进入后 10 张 KPI 与真实后端一致（任务总数 1、成功率 0%、复核率 100%、Agent 闭环率 100%）、1280/1024/768/767/640/375 六档无横向溢出且栅格 4/4/2/2/2/1、退出后重载仍门禁；另起 `AUTH_ENABLED=true` 后端实测真实登录令牌注入后顶栏显示 `boss` 且 KPI 10 张加载成功、无效令牌触发 401 清除并跳登录页；`stylekit_lint_code(corporate-clean)` 21 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例全绿；敏感词扫描 CLEAN，验证进程与临时凭据文件已清理。
- **W10-2 文件上传与导入登记（已完成，commit `83df929`）**：新增 `api/imports.js`（`uploadFile`、`getFileUrl`、`createImport`）与 `views/ImportsView.vue`，`/imports` 路由切换到真实页面；上传原文件后展示 `fileAssetId`/`fileName`/`mime`/`sizeBytes`/`objectKey` 并维护会话内紧凑表格，支持获取预签名下载链接；导入登记支持「复用已上传文件」（`UPLOAD_DOC`）与「结构化导入」（`IMPORT_STRUCT`，JSON 校验），展示 `documentId`/`dataRecordId` 与 `{code, message}` 错误提示。PM 验收：`npm run build` 成功（JS 130.45kB、CSS 22.78kB）；`npm run dev -- --port 5173` `/imports` HTTP 200；浏览器实测演示模式登录后真实上传 `wn-w102-probe.json`（fileAssetId=2998、76B、application/json）成功、获取 300 秒预签名链接成功、复用上传文件导入返回 `documentId=3128, dataRecordId=3652`、非法 JSON 显示 `VALIDATION`、结构化导入返回 `dataRecordId=3653`（`documentId=null` 符合接口契约）、1280/1024/768/767/640/375 六档无横向溢出且栅格 2/2/1/1/1/1；`stylekit_lint_code(corporate-clean)` 37 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例全绿；敏感词扫描 CLEAN，验收服务与临时探针文件已清理。
- **W10-3 流水线执行、SSE 进度与步骤快照（已完成，commit `fc8a189`）**：新增 `api/pipeline.js`（`runFullPipeline`、`runClassifyOnly`、`runClassifySmart`、`subscribeProgress`、`getStepSnapshot`），扩展 `ImportsView.vue` 增加流水线面板：导入登记成功后自动带入 `dataRecordId`，支持执行完整流水线 / 仅分类归档 / 智能分类试探；通过 `EventSource` 订阅 `GET /api/pipeline/tasks/{taskId}/progress` 的 `progress` 事件（2.5s 上限自动关闭并如实提示同步执行下无进度事件），随后按模式拉取 `GET /api/tasks/{taskId}/snapshots/{step}` 展示不可变步骤快照与 40001 缺失提示。PM 验收：`npm run build` 成功（JS 137.03kB、CSS 24.41kB）；`npm run dev -- --port 5173` `/imports` HTTP 200；浏览器实测结构导入 `dataRecordId=3689` → 完整流水线 `taskId=953` 返回 `PARSE/RECONSTRUCT/VALIDATE` 三张快照（`snapshots/953/PARSE-2f330d17c345.json` 等）并列出 `CLASSIFY/ARCHIVE` 的 `40001 no snapshot`（VALIDATE 后转人工复核）、仅分类归档 `taskId=954` 与智能分类 `categoryId=null, basisType=null, confidence=0, needHuman=true` 均渲染正常、历史记录 `dataRecordId=3652` 后端 500 时前端显示 `Internal Server Error` 错误条、1280/1024/768/767/640/375 六档无横向溢出且快照栅格 2/2/2/1/1/1；`stylekit_lint_code(corporate-clean)` 50 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例全绿；敏感词扫描 CLEAN，验收服务与临时探针文件已清理。
- **W10-2 补丁 + W10-4 人工复核队列（已完成，commit `7e95b4b`、`a06877c`）**：`ImportsView.vue` 补齐上传元数据展示（fileAssetId/fileName/mime/sizeBytes/objectKey/bucket 与表格列）及导入元数据校验（fileName/mime/sizeBytes 必填、正整数校验、UTF-8 字节大小）；新增 `api/reviews.js`（`listReviews`、`submitReview`、`approveAgent`）与 `views/ReviewsView.vue`，`/reviews` 路由切换到真实页面：状态筛选（PENDING/HANDLED/APPROVED）、紧凑复核表、人工改判表单（humanPayload / correctedCategoryId / ruleExpr 均做 JSON 与数值校验）与「采纳 Agent 结果」按钮，处理结果与错误条常驻页面顶部（列表刷新后仍可见），并刷新列表。PM 验收：`npm run build` 成功（JS 148.28kB、CSS 30.18kB）；`npm run dev -- --port 5173` `/reviews` 与 `/imports` HTTP 200；浏览器实测 PENDING 列表显示 `#575 dataRecordId=3761 AGENT_FAIL`、非法 humanPayload 显示 `VALIDATION`、提交改判返回 HANDLED 且列表移出 PENDING、`采纳 Agent 结果` 返回 `status=APPROVED, evalDatasetId=null` 并常驻提示、HANDLED 筛选显示 574/575、APPROVED 筛选显示 576、六档宽度无横向溢出且 `action-grid` 为 2 列（≥900）/ 1 列（≤900）；增强后的 `/imports` 回归实测上传 `wn-w104-probe.json`（69B）展示 6 项元数据并自动回填导入表单、导入 `documentId=3241, dataRecordId=3799`、完整流水线 `taskId=1002` 返回 3 张快照；`stylekit_lint_code(corporate-clean)` 35 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例全绿；敏感词扫描 CLEAN，验收服务与临时探针文件已清理。
- **W10-5 文档与 ACL（已完成，commit `04e3ba3`）**：新增 `api/documents.js`（`shareDocument`、`distributeDocument`、`acceptDistribution`、`rejectDistribution`、`revokeDistribution`、`listMyDistributions`、`viewDocument`、`expireAcl`）与 `views/DocumentsView.vue`，`/documents` 路由切换到真实页面：分享授权（含 `expiresAt` 格式校验 `yyyy-MM-dd HH:mm:ss`）、只读查看（展示 id/title/docType/status/categoryId/dataRecordId/confidence/payload）、文档下发（`withCopy`、逗号分隔多目标、方向校验 40303）、我的下发（收到/发出 box 切换、接收/拒绝/撤销行操作 + 操作人 userId）、ACL 到期回收按钮。PM 验收：`npm run build` 成功（JS 164.41kB、CSS 34.89kB）；`npm run dev -- --port 5173` `/documents` HTTP 200；浏览器真实链路（documentId=3269，种子用户 boss=101/mid=102/staff=103/peer=104）：分享未来到期 `aclId=315` 后 103 只读查看成功返回 `dataRecordId=3834 payload={"amount":100,"doc_type":"周报表"}`；101→103 下发 `ids=175`（DOWNWARD、withCopy）→ 103 接收后 `ACCEPTED、copyDocumentId=3270、aclId=316`；101 发出箱撤销后 `REVOKED`、副本文档 3270 状态 `REVOKED`、ACL 316 `REVOKED`；再下发 `ids=176` → 103 拒绝后 `REJECTED`；103→101 下发被拒并显示 `40303 禁止下级向上级下发文档`；过期分享 `aclId=317`（expiresAt=2026-12-23 00:00:00）查看返回 `40302 无只读访问授权`、点击到期回收返回 `expiredCount=1`（DB 中 ACL 317 置 EXPIRED 并写 revoked_at，audit_log 出现 `ACL_EXPIRE/DOCUMENT/3269`）；非法 expiresAt 显示 `VALIDATION`；1280/1024/768/767/640/375 六档无横向溢出、`two-col` 2 列（≥1023）/1 列（≤1023）、`meta-grid` 3 列/1 列；`stylekit_lint_code(corporate-clean)` 40 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例全绿；敏感词扫描 CLEAN，验收服务与临时探针文件已清理。备注：`mvn-local.sh test` 直连 `worknexus` 库并会重置业务表为夹具数据，属既有行为。
- **W10-6 任务书模板/发布 + 进度/回执/周报（已完成，commit `8e431b5`）**：新增 `api/tasks.js`（`createTemplate`、`createBook`、`publishBook`、`updateProgress`、`submitReceipt`、`getSummary`、`getWeeklyReport`）与 `views/TasksView.vue`，`/tasks` 路由切换到真实页面：任务书模板（itemsJson JSON 数组校验）、创建任务书（周期 yyyy-MM-dd 校验）、发布（BY_PERSON/BY_POSITION/BY_DEPT + targetIds 正整数列表，结果展示 bookId/status/targetUserCount/assignmentCount/notificationCount，并提示发布响应不含 assignmentId、需查 `task_assignment` 获取）、进度更新（status 枚举 + progress 0-100）、回执提交（attachmentsJson JSON 数组校验）、汇总与周报（total/doneCount/completionRate/overdueCount + receiptSummary 表格 + Markdown 周报原文与下载按钮）。备注：委派桥接极小 `plan` 探活 1800s 超时，本阶段由 PM 按 work order 亲自实现并亲自验收。PM 验收：`npm run build` 成功（JS 186.55kB、CSS 39.36kB）；`npm run dev -- --port 5173` `/tasks` HTTP 200；浏览器真实链路：创建模板 `id=590`、创建任务书 `bookId=539`、BY_PERSON 发布给 101/102 返回 `PUBLISHED, targetUserCount=2, assignmentCount=4, notificationCount=2`（DB `task_assignment` 1371-1374、通知 2 条）、更新 1371 为 `DONE 100`、提交回执 `receiptId=183`（DB `task_receipt` 落库 content/[]）、汇总 `total=4, doneCount=1, completionRate=25.00%, overdueCount=0, receiptSummary=101`、周报 Markdown 含标题/周期/汇总/责任人与 DONE 100% 回执行；BY_DEPT 下发部门 1 生成 `bookId=540`，解析用户 101 与 104（4 条分派、2 条通知）；夹具任务书 538 汇总 `total=2, doneCount=1, completionRate=50.00%, overdueCount=1`；前端校验：itemsJson 非数组、periodStart 格式、targetIds 含非法项、attachmentsJson 非法 JSON 均显示 `VALIDATION`，progress=150 被原生 0-100 约束拦截；1280/1024/768/767/640/375 六档无横向溢出、`two-col` 2/2/1/1/1/1 列、`meta-grid` 宽屏 3 列 / 375 为 1 列、周报 `<pre>` 无横向溢出；`stylekit_lint_code(corporate-clean)` 40 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例（117 domain + 88 api）全绿；敏感词扫描 CLEAN，验收服务与临时日志已清理。
- **W10-7 会话消息 + WebSocket 实时通知 + FILE 下载（已完成，commit `a246f87`）**：新增 `api/chat.js`（`listConversations`、`createConversation`、`listMessages`、`sendMessage`、`markRead`、`subscribeConversation` 包装 `client.js` 的 `wsSubscribe`）与 `views/ChatView.vue`，`/chat` 路由切换到真实页面：会话列表与创建/加入会话、消息增量拉取（after 游标，FILE 行提供预签名「下载文件」链接）、发送消息（TEXT/FILE/SYSTEM，FILE 显示 fileAssetId 与 300 秒 fileUrl 链接）、WebSocket 连接/订阅/断开与状态徽标 + 最近 50 条推送事件 JSON、标记已读。修复两处自查问题：WebSocket 先于 HTTP 响应到达时不再覆盖已拉取消息的服务器 createdAt；发送消息后改为 `after=0` 全量刷新消息列表（避免游标竞态漏掉历史消息）。备注：本阶段委派桥接仍不可用，由 PM 按 work order 亲自实现并亲自验收；Docker Desktop 期间退出，已重新启动并用 `docker start worknexus-mysql-1 worknexus-minio-1` 复用既有容器（`docker compose up` 因 `.env` 缺 `MYSQL_ROOT_PASSWORD`、`GRAFANA_ADMIN_PASSWORD` 插值变量会报错，待后续补齐）。PM 验收：`npm run build` 成功（JS 204.36kB、CSS 44.83kB）；`npm run dev -- --port 5173` `/chat` HTTP 200；真实 `/api/files/upload` 上传 `wn-w107-probe.txt` 得 `fileAssetId=3189`（49B、object_key 非空）；浏览器真实链路：刷新会话列表初始空态「该用户暂无会话」→ 创建 DIRECT 会话 `conversationId=1152`（自动回填并出现在列表）→ 连接 WebSocket 状态 `open` → 发送 TEXT `messageId=1175` 收到推送事件（payload 含 messageId/conversationId/senderId/content/msgType/fileAssetId）→ 切换 msgType=FILE 自动出现 fileAssetId 输入框，发送 `messageId=1176` 返回 `fileAssetId=3189` 与预签名 `fileUrl`，消息表出现「下载文件」链接 → 用该 URL 下载 49 字节与探针文件逐字节一致（sha256 前缀 `bafdf9cc85af`）→ 标记已读 `status=OK`（DB `conversation_member.last_read_msg_id` 随拉取推进到 1178，`message` 1175-1178 落库，`audit_log` 出现 `FILE_ATTACH / operator 1 / FILE / 3189`）→ 增量拉取 `after=1175` 合并返回 1176 → 断开后状态 `closed`；前端校验：TEXT 空内容与 FILE 缺 fileAssetId 均显示 `VALIDATION`；1280/1024/768/767/640/375 六档页面无横向溢出、`two-col` 2/2/1/1/1/1 列、宽表在 `.table-scroll` 内滚动；`stylekit_lint_code(corporate-clean)` 49 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例（117 domain + 88 api）全绿；敏感词扫描 CLEAN，验收服务与临时文件已清理。
- **W10-8 审计日志 + 评测跑批（已完成，commit `edd091c`）**：新增 `api/audit.js`（`listAuditLogs`、`recordCrossScopeRead`）、`api/eval.js`（`runEval`）与 `views/AuditView.vue`、`views/EvalView.vue`，`/audit` 与 `/eval` 路由从 StubView 切换到真实页面：审计日志按 traceId/operatorId/targetType/targetId/limit（默认 50，1-200 校验）查询并倒序展示 8 列；跨范围读取登记（operatorId/targetType/targetId/dataScope/purpose，空 purpose 校验拦截）展示返回 id；评测跑批（promptVersion/model/holdoutOnly）以 `.meta-grid` 展示 11 个返回值并附指标释义与 400/409 说明。备注：委派桥接仍不可用，由 PM 按 work order 亲自实现并亲自验收。PM 验收：`npm run build` 成功（JS 218.69kB、CSS 51.66kB）；`/audit` 与 `/eval` dev 均 HTTP 200；浏览器真实链路：审计空查询显示「共 0 条 / 没有匹配的审计日志」→ 登记跨范围读取空 purpose 显示 `VALIDATION`，合法提交返回 `id=1599`，按 `operatorId=101&targetType=DOCUMENT&limit=10` 查询得到 `共 1 条`（`1599 / 101 / CROSS_SCOPE_READ / DOCUMENT / 3269 / DEPT / W10-8 验收跨范围读取 / traceId ee4a8298da99456a`）；评测空白 model 显示 `VALIDATION`，`w10-8-pv1 / stub-model` 跑批返回 `id=352, datasetSize=1, fidelity=1, classifyAccuracy=1, reviewRate=1, agentClosureRate=0, costPerDoc=0, p95Ms=0, baselineRunId=350`（DB `eval_run` 352-358 链式落库，最新 358 基线 357）；1280/1024/768/767/640/375 六档两页均无横向溢出、`two-col` 2/2/1/1/1/1 列、评测 `meta-grid` 宽屏 3 列 / 375 为 1 列；`stylekit_lint_code(corporate-clean)` 43 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例（117 domain + 88 api）全绿；敏感词扫描 CLEAN，验收服务与临时日志已清理。
- **W10-9 Agent / MCP 控制台（已完成，commit `8789744`）**：新增 `api/agent.js`（`initializeMcp`、`listTools`、`callTool`，复用 `client.js` 的 `mcp` helper）与 `views/AgentView.vue`，`/agent` 路由从 `StubView` 切换到真实页面：左栏打开即并发调用 `initialize` + `tools/list`，展示 3 个工具（`submit_import`、`query_documents`、`create_task_draft`）的描述/必填项/输入 schema 与协议信息（`protocolVersion 2024-11-05`、`server worknexus 0.1.0`、`endpoint POST /mcp`）；右栏 `tools/call` 下拉选工具（自动回填示例模板）、JSON 对象参数校验（空/非法 JSON/非对象均 `VALIDATION`）、结果展示 isError/耗时/格式化文本。备注：委派桥接仍不可用，由 PM 按工作单亲自实现并验收。PM 验收：`npm run build` 成功（JS 226.88kB、CSS 55.97kB）；`/agent` dev HTTP 200；浏览器真实链路：自动加载 3 个工具（61 ms）、协议信息完整；未选工具显示 `VALIDATION`；`query_documents` `{keyword:"",limit:3}` 返回 `isError=false`、39 ms、JSON 含文档 `3382`；`create_task_draft` 返回 `templateId=621`（DB `task_template` 621 名称 `W10-9 MCP 草稿`、created_by 101、items_json 落库）；`submit_import` 返回 `documentId=3383, dataRecordId=3976, traceId=a9349cafe58a4aff`（DB `document` 3383 `wn-w109-mcp.txt`、`data_record` 3976）；工具级错误：`create_task_draft` 缺 name 返回 `isError=true` 文本 `name is required`；参数非法 JSON / 数组 / 空分别显示 `VALIDATION`；另实测 `submit_import` 缺 `fileName` 后端仍接受并创建 `documentId=3384`（title/doc_type 为 NULL，后端未校验 fileName，属既有后端缺口，本阶段不改后端，记录待后续）；六档宽度（1280/1024/768/767/640/375）无横向溢出、`two-col` 2/2/1/1/1/1 列、结果 `<pre>` 无内部溢出；`stylekit_lint_code(corporate-clean)` 46 类无 forbidden 违规；`bash mvn-local.sh test` 205 用例（117 domain + 88 api）全绿；敏感词扫描 CLEAN，验收服务与临时日志已清理。
- **W10-10 全站端到端联调、修复与 README 前端章节（已完成，commit `9a5a919`）**：修复 W10-9 发现的后端缺口——`McpController.submit_import` 缺 `fileName` 时抛出 `fileName is required`（工具返回 `isError=true`），并在 `McpIntegrationTest` 新增 `shouldRejectSubmitImportWithoutFileName` 用例；移除已无路由引用的 `StubView.vue` 与路由 import；`README.md` 新增「C. 前端控制台（frontend/）」章节（技术栈、`npm install` / `npm run dev` / `npm run build`、`WORKNEXUS_BACKEND_URL` 代理覆盖、10 条路由页面表、登录态与错误处理约定）、技术栈补前端条目、目录结构补 `frontend/` 子树。PM 亲自验收：`npm run build` 成功（JS 226.88kB、CSS 55.97kB）；`bash mvn-local.sh test` 206 用例（117 domain + 89 api）全绿；`AUTH_ENABLED=false` 启动 18090 + 5173，演示模式登录后浏览器逐页走通 `/`、`/imports`、`/reviews`、`/documents`、`/tasks`、`/chat`、`/audit`、`/eval`、`/agent` 共 9 页：全部无 error-banner、1280 宽度无横向溢出、总览 KPI 加载（任务总数 1、复核率 100%、Agent 闭环率 100%）、顶栏显示「后端在线 / 演示模式」；`/reviews` 切 HANDLED 显示夹具条目 `648 / 3412 / 4012 / CLASSIFY_UNCERTAIN / HANDLED`；`/agent` 以 `submit_import` 缺 `fileName` 调用显示 `isError=true` 文本 `fileName is required`（curl 直调 `/mcp` 同样返回该文本）；后端日志 0 条 ERROR/Exception。鉴权联调：另起 `AUTH_ENABLED=true` 的 18091 + `WORKNEXUS_BACKEND_URL=http://localhost:18091` 的 5174，无令牌访问 `/api/metrics/efficiency` 与伪造令牌均返回 `401 / 40100`，错口令登录 `401 / 40100 用户名或口令错误`，`staff` 登录 `200`（userId 103、roles `['STAFF']`、5 项权限）、`/api/auth/me` 200、`staff` 调 `POST /api/users` 返回 `403 / 40304 权限不足`、`boss` 登录 `CEO` 7 项权限且 `POST /api/users` 通过过滤器返回 404、`/mcp` 无令牌 200；浏览器 5174 无令牌访问 `/` 跳 `/login?redirect=/`，空表单提交显示 `VALIDATION`，伪造令牌进 `/` 触发 401 后自动清令牌并回到 `/login?redirect=/`，注入 `staff` 会话后总览加载且顶栏显示 `staff`，`/documents` 以 103 向 101 下发被拒并显示 `40303 禁止下级向上级下发文档`。收尾：5173/5174/18090/18091 已释放，临时鉴权变量文件、令牌文件与日志已删除，`git status` 干净。备注：验收期间 `github.com:443` 直连不可达，改用 GitHub Git Data API（blob → tree → commit → 更新 ref）推送同一提交对象，远端 `master = 9a5a919` 与本地 SHA 一致。

---

### Z - 开发完成后整备阶段（全部完成，2026-12-24）

> W1–W10 功能开发收口后进入交付态整备，只做基线体检、缺口收敛、交付链路复验与归档，不新增业务功能。工作单 `docs/Z-READINESS-PLAN.md`、体检证据 `docs/Z-READINESS-AUDIT.md`、最终报告 `docs/Z-READINESS-REPORT.md`（均为 gitignored 工作文档）。

| 阶段 | 内容 | 验收证据 |
|---|---|---|
| Z1 基线体检 | 只读核对后端/前端、敏感文件、文档一致性、残留进程 | `bash mvn-local.sh test` BUILD SUCCESS（206 用例：117 domain + 89 api，1分27秒）；`npm run build` 成功（JS 226.88kB / CSS 55.97kB）；`docker compose config --quiet` OK；敏感扫描 CLEAN；无残留端口；发现 4 项偏差 D1–D4 |
| Z2 缺口收敛 | 逐单 commit + push 关闭 D1–D4 | D1 经 GitHub API 实测远端已是 `9f0150f`，刷新本地滞后 `origin/master` 引用后 `0 0`；D2 `b6c4fb7`（W10 标题「全部完成」）；D3 `5de9e7d`（README 目录树补 `loadtest-matrix.sh`）；D4 `59e9095`（PERFORMANCE 补实测机器配置）；每次提交敏感检查 CLEAN，API 推送后远端 SHA 与本地一致 |
| Z3 交付链路复验 | 真实服务复验打包、演示、向量召回、前端 | `bash mvn-local.sh -DskipTests package` BUILD SUCCESS（fat jar 215M）；`bash scripts/vector-eval.sh` `recall@3=1.0000 (10/10) PASS`；`BASE_URL=http://localhost:18090 bash scripts/demo.sh` 输出 `DEMO OK`（预签名下载 36 B 字节一致、主线 2B `trigger_reason=EXCEPTION/agent_step=2`、应用日志 0 ERROR）；前端 5173 演示模式进 `/` 加载 10 张 KPI 与后端一致、0 console error；验收进程与 qdrant 已清理 |
| Z4 归档 | 状态回写、最终报告与远端一致性核对 | 本节点；远端 `master` 与本地 HEAD 一致，`git status` 干净 |

**已知缺口与未排期项**：①Z1 记录 D5（`target/` 遗留 2 份已删除探针类的过期 surefire 报告，属 gitignored 构建产物，实际测试 206）与 D6（`.gitignore` 忽略 `docs/` 与多数 md，既有约定），仅记录不改；②Redis 按用户决定不接入（已于 `1b85220` 删除容器、匿名卷与 compose 服务）；③Prometheus 无 Alertmanager，告警只在 `/alerts` 显示，不发通知；④模型网关/向量/存储默认 `stub`，生产需切 `http` / `qdrant` / `minio` 并配 `.env`。

### F - 功能完善阶段（依据 `docs/IMPLEMENTATION-PLAN.md` F1-F7）

> 按《我的需求设计.md》把控制台 demo 完善为「带社交论坛性质、唯一顶级账户、三层账户统一基座、智能体助手」的企业内部平台。工作单 `docs/IMPLEMENTATION-PLAN.md`（gitignored），实施按阶段门推进，代码由 Claude Code 编写、Hermes 负责规格、验收与提交推送。

| 阶段 | 内容 | 验收证据 |
|---|---|---|
| F2-BE 唯一顶级账户 bootstrap（已完成，commit `2065f24`） | `CeoInitializer` 去掉启动插号逻辑并移除 `@EventListener`，由 `@Import(CeoInitializer.class)` 供 bootstrap 复用；新增 `V6__unique_top_admin.sql`（`user.is_top_admin` + 唯一索引 `uk_user_top_admin`，NULL 不互斥）；新增 `GET /api/bootstrap/state`、`POST /api/bootstrap/top-admin`（PBKDF2 哈希、事务内建 CEO 角色/根部门/用户/角色绑定/审计、409 `40901` 幂等拒绝）；`AuthFilter` 放行两入口；`API.md` 补接口与错误码；新增 `BootstrapIntegrationTest` | 启动 MySQL 后 `bash mvn-local.sh test` BUILD SUCCESS（212 用例：117 domain + 95 api，Flyway 6 迁移校验通过）；真实 HTTP：空库 `GET /api/bootstrap/state` 返回 `{"initialized":false,"topAdminExists":false}`，`POST /api/bootstrap/top-admin` 返回 200 并创建 CEO 用户（验收后已清理探针账号，恢复空顶级状态）；二次创建、登录与数据库唯一约束由 `BootstrapIntegrationTest` 覆盖；后端日志 0 ERROR/Exception |
| F2-FE 初始展示页与首次创建闭环（已完成，commit `da88f8b`） | 新增 `frontend/src/api/bootstrap.js`（会话缓存状态）、`frontend/src/views/WelcomeView.vue`（6 张功能卡、Hero、CTA、玻璃质感与响应式，无新依赖）；`/welcome` 免登录独立展示；`router/index.js` 首次访问未初始化重定向 `/welcome`；`App.vue` 将 `/login` 与 `/welcome` 同为全屏独立页；`LoginView.vue` 未初始化时进入「创建顶级账户」模式（创建后自动登录），已初始化时禁用演示模式 | `npm run build` 成功（64 modules，JS 235.92kB / CSS 64.37kB）；真实服务 18090 + 5173 浏览器实测：`/` 自动跳 `/welcome`、6 张功能卡与主 CTA「创建顶级账户，开启系统」可见、点击跳 `/login?setup=1` 显示「创建顶级账户」与真实姓名字段、演示按钮隐藏、0 console error；验收进程与容器已清理，本地与远端 `master` 一致 |

**F2 与计划书的口径差异**：原计划 `/bootstrap` 独立向导页合并进 `/login?setup=1`（减少首次访问跳转）；`tokens.css` 全站视觉体系重建与 `AppShell` 三账户统一基座分别留到 F5、F3，本阶段不提前改其余 9 个既有页面。

| F3-BE 账号分发、层级与顶级控制台（已完成，commit `88b6d11`） | `V7__f3_console.sql` 插入 `top:console` 权限并授予 CEO；`RbacService.UserAccess`、`AuthService.LoginResult`/`Profile` 增加 `tier`（TOP/UPPER/LOWER）；`RbacPolicy` 对 `/api/console/**` 要求 `top:console`；新增 `ConsoleController`/`ConsoleService`（概览、用户列表、分发 UPPER/LOWER、启停、审批列表、最近审计）与 `ApprovalController`/`ApprovalService`（提交申请、顶级审批），分发时写 `approval`/`audit_log`；新增 `ConsoleIntegrationTest` | 启动 MySQL 后 `bash mvn-local.sh test` BUILD SUCCESS（219 用例：117 domain + 102 api，Flyway 7 迁移校验通过）；`AUTH_ENABLED=true` 真实 HTTP 矩阵：bootstrap 创建顶级 -> `tier=TOP`；顶级分发 UPPER（VP）/LOWER（STAFF）200，创建 tier=TOP 400 `40001`；UPPER/LOWER 登录 `tier` 正确且 `/api/console/summary` 与创建账号均 403 `40304`；LOWER 提交审批 PENDING、UPPER 审批 403、顶级审批 APPROVED；验收账号已清理，恢复空顶级状态 |
| F3-FE 统一基座与顶级控制台页面（已完成，commit `948958a`） | `api/auth.js` 透传 `tier`；新增 `api/console.js` 与 `views/ConsoleView.vue`（概览 8 卡、账号分发表单与表格、审批记录、最近审计）；`router/index.js` 加 `/console`（`requiresTier: 'TOP'`）；`AppShell.vue` 单一共享布局，仅 TOP 额外显示「顶级控制台」入口、顶栏显示层级标签，其余菜单与按钮三种账户完全一致 | `npm run build` 成功（67 modules，JS 249.88kB / CSS 68.97kB）；真实服务 18090 + 5173 浏览器三层实测：TOP 显示「顶级」徽标与 `/console` 入口，控制台加载概览统计 8/2/3/3、用户表、审批与审计、0 error-banner；UPPER/LOWER 顶栏显示「上级/下级」、9 条相同导航、无控制台入口，直接访问 `/console` 被重定向到 `/`、0 error-banner；验收进程与容器已清理，本地与远端 `master` 一致 |
| F4-BE 论坛主干、通知中心与领域事件（已完成，commit `5e8b0cc`） | `V8__f4_forum.sql` 新增 `forum_topic`/`post`/`post_comment`/`post_reaction` 并写入 3 个默认话题；`domain.event` 新增 `ReconstructFinishedEvent`/`ClassifiedEvent`/`ReviewCorrectedEvent` 并在 `PipelineOrchestrator`/`SmartClassifyService`/`ReviewService` 发布；新增 `NotificationService`/`NotificationController`/`NotificationEventListener`（`/api/notifications` 列表、未读数、单条已读、全部已读，监听器异常不外抛）；新增 `ForumService`/`ForumController`/`ForumNotFoundException`（话题、发帖、详情、评论 `@` 写 MENTION 通知、点赞幂等、关键词检索，可见性统一判定：COMPANY 全员、DEPT 同部门子树且查看者层级权重不低于作者、PRIVATE 仅作者，不可见统一 404 `40402`）；`/api/forum/**` 与 `/api/notifications/**` 仅要求登录 | 启动 MySQL 后 `bash mvn-local.sh test` BUILD SUCCESS（227 用例：117 domain + 110 api，含新增 `ForumIntegrationTest` 5 例与 `NotificationIntegrationTest` 3 例，Flyway 8 迁移校验通过，`SchemaMigrationTest` 表数 38 -> 42）；真实 HTTP 矩阵 33 项全过：TOP/UPPER/LOWER/跨分支四类账号验证 DEPT 上下级互见规则与 PRIVATE 仅本人、点赞两次幂等计数 1、取消后减 1、评论 `@f4_staff` 只写一条 MENTION 且 payload 为结构化 JSON、未读 +1 -> 单条已读 -1 -> 全部已读 0、读他人通知 404 `40401`、关键词检索对不可见帖不命中、空标题 400 `40001`；验收数据（4 个账号、4 帖、5 评论、2 点赞、5 条通知、3 审批、临时部门）已 SQL 清理，系统恢复首次访问状态 |

| F4-FE 动态流、通知中心与首屏卡片（已完成，commit `8a883fd`） | 新增 `api/forum.js`、`api/notifications.js`、`views/FeedView.vue`（发帖表单+话题/关键词筛选+帖子卡+点赞+展开评论并 `@` 同事+话题概览与发布须知）、`views/InboxView.vue`（未读数徽标、全部/未读切换、单条已读、全部标为已读）；`router/index.js` 加 `/feed` 与 `/inbox`；`AppShell.vue` 协同分组加入「动态」「通知」并显示未读角标（挂载与路由切换刷新、`worknexus:unread-changed` 事件同步）；`DashboardView.vue` 顶部加助手输入框占位卡片与「与我有关」未读通知卡片，接口失败静默降级 | `npm run build` 成功（73 modules，JS 271.33kB / CSS 84.84kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测（下级 f4_staff）：`/feed` 导航含「动态」「通知1」，列表只出现本人可见的 3 条帖子（上级 DEPT 帖不出现），界面发帖「界面发帖验收F4」后刷新仍在、点赞计数 0 -> 1、展开评论发送 `@f4_vp` 后评论出现并落库；切换上级 f4_vp：`/inbox` 显示「未读 1」与提及行，点击行变已读（未读 0、导航角标消失），「全部标为已读」对 2 条未读生效且服务端 `unreadCount=0`；总览页显示「智能体助手」输入框占位与「与我有关 未读 2」及两条提及；360/480/768/1024/1440/1920 六档宽度 `scrollWidth == clientWidth` 无横向溢出，0 error-banner、0 console error；验收数据已 SQL 清理，验收进程与容器已清理，本地与远端 `master` 一致 |
| F5-BE 智能体助手会话、提交处理、结果确认与权限过滤检索（已完成，commit `86d72ec`） | `V9__f5_assistant.sql` 新增 `assistant_session`/`assistant_message`/`assistant_result`；`ReviewService` 新增 `STATUS_REJECTED` 与 `reject(reviewId, reason)`；新增 `com.worknexus.api.assistant` 的 `AssistantController`/`AssistantService`/`AssistantException`/`AssistantConflictException`（会话增查、提问检索并按 TOP/上传者/有效 ACL/部门子树四级过滤、`submit` 走 `ImportService`+`PipelineOrchestrator`、`results/{id}` 采纳/改判/驳回、`results/pending`、`results/{id}/steps`、`categories`、`tools`；写 `ASSISTANT_SUBMIT/ACCEPT/REVISE/REJECT` 审计；会话与结果仅本人可见，越权 404 `40403`，重复确认 409 `40902`，参数错 400 `40001`）；`API.md` 补第 15 章 | 启动 MySQL 后 `bash mvn-local.sh test` BUILD SUCCESS（234 用例：117 domain + 117 api，含新增 `AssistantIntegrationTest` 7 例，Flyway 9 迁移校验通过，`SchemaMigrationTest` 表数 42 -> 45）；真实 HTTP 探针 59 项全过：主链路 40 项（会话/提问/越权/空与超长提问/提交文本 `PENDING_CONFIRM`+`traceId`/步骤与快照正文/采纳/重复确认 409/改判回流 `eval_dataset`/驳回后复核行 `REJECTED`）、检索权限过滤 7 项（LOWER 只见本部门树文档、加 `document_acl` 后可见、ACL 过期后不可见、UPPER 与 TOP 全见、`filteredOut` 计数）、上传文件路径 12 项（`/api/files/upload` 取 `fileAssetId` -> `submit` 201 -> 步骤含 `PARSE/RECONSTRUCT/VALIDATE` -> 快照可读 -> 采纳 -> 二次上传改判后 `eval_dataset.gold_category_id` 与返回 `categoryId` 一致） |
| F5-FE 助手页、首屏直达、全站视觉精修与三步轻引导（已完成，commit `5af2ec1`，修复 `e9b6f9e`） | 新增 `api/assistant.js`、`views/AssistantView.vue`（两栏会话与对话、文件拖拽与选择上传、结果卡片采纳/改判/驳回、步骤轨迹与快照正文查看、路由 `q` 自动提问并清参）、`components/OnboardingGuide.vue`（三步轻引导，`localStorage` 键 `worknexus_onboarding_done_v1`）；`router/index.js` 加 `/assistant-hub`；`AppShell.vue` 工作台分组加「助手」并做品牌区/导航/顶栏毛玻璃视觉精修；`tokens.css` 新增间距/圆角/阴影/渐变/过渡变量与 `.page-shell`/`.state-empty`/`.btn-*`/`.chip`/`.badge-*`/`.card-soft` 等通用类；`DashboardView.vue` 助手输入框直达助手页并加「待确认的助手结果」列表；`FeedView.vue` 加「让助手帮你处理」输入条；修复 `e9b6f9e`：快照正文先写入响应式副本再变更，否则加载完成后界面停在「快照加载中」 | `npm run build` 成功（78 modules，JS 304.35kB / CSS 104.18kB；新增视图 0 处硬编码色值，仅允许的半透明遮罩 `rgba(15,23,42,0.45)`）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测（下级 f5_staff）：总览输入框发送 -> 跳 `/assistant-hub` 清 query 并自动提问出回复；动态页「让助手帮你处理」同样直达；新建会话 -> 提交文本 -> 结果卡片待确认 + `traceId` -> 展开步骤见 `PARSE/RECONSTRUCT/VALIDATE` 与 Agent 补救 -> 查看快照正文在 `<pre>` 渲染（修复前卡在加载中）；改判选新建分类「界面改判类目F5」徽标变已改判并显示回流文案；拖拽文件显示「松开即可上传给助手」遮罩，drop 后 `files/upload` 200 与 `submit` 201 生成新结果卡并可驳回；再次提交后采纳显示已采纳；总览「与我有关」出现「待确认的助手结果」；三步轻引导 Esc 可关、点「开始使用」写标记后刷新不再弹出；360/480/768/1024/1440/1920 六档 `scrollWidth == clientWidth`，768/480 会话栏折叠为原生 select；总览/助手/动态/通知四页 0 console error、0 error-banner；`stylekit` lint（`corporate-clean`）96 个 class 0 违规；验收数据（3 账号、12 份文档、10 条 `file_asset`、会话与结果、审计 24 条、通知 12 条、审批 4 条、3 个分类）已 SQL 清理，系统回到无顶级账户的首次访问状态，验收进程与容器已清理 |
| F6-BE 个人空间、资料库、导出二次确认、分类标签、冻结保留集与逾期提醒（已完成，commit `fa03787`） | `V10__f6_me_export.sql` 新增 `export_request` 表，给 `eval_dataset` 加 `frozen`、给 `task_assignment` 加 `overdue_notified`（表数 45 -> 46）；`PhoneCipher` AES/GCM 加密手机号（`phone` 仅存脱敏值、`phone_cipher` 存二进制密文，密钥取 `worknexus.phone.cipher-key` / 环境变量 `PHONE_CIPHER_KEY`，仅开发占位默认值）；`BootstrapService`/`ConsoleService` 支持可选 `phone`；新增 `MeService`/`MeController`（个人资料、完整手机号解密并写 `PHONE_DECRYPT` 审计、谁看过来自 `CROSS_SCOPE_READ` 审计、我的待办）、`ProfileController`（他人名片必须声明 `purpose` 并写 `CROSS_SCOPE_READ` 审计，TOP 全范围、UPPER 部门树、LOWER 403 `40304`）、`ExportService`/`ExportController`（创建 201 `PENDING_CONFIRM`，显式确认后生成 CSV 并写 `DATA_EXPORT` 审计，10 分钟过期，重复确认 409 `40902`）、`LibraryService`/`LibraryController`（我的文件/共享给我/我发起的下发/助手产出）、`ConsoleContentService`/`ConsoleContentController`（仅 TOP 的分类树、标签、文档标签、20% 冻结保留集）；`TaskOverdueEvent` + `TaskOverdueService`（定时 + `POST /api/tasks/overdue/scan` 幂等） + `NotificationEventListener` 写 `TASK_OVERDUE` 通知；`EvalService.loadSamples(false)` 跳过冻结样本；统一异常码 400 `40001`/403 `40304`/404 `40403`/409 `40902`/409 `40903`；`API.md` 补第 16 章 | `bash mvn-local.sh test` BUILD SUCCESS（238 用例：117 domain + 121 api，含新增 `F6IntegrationTest` 4 例，Flyway 10 迁移校验通过，`SchemaMigrationTest` 表数 46）；真实 HTTP 探针 38 项全过：脱敏与解密、名片缺用途 400/越权 403/`CROSS_SCOPE_READ` 谁看过、导出申请 201/确认 CSV/重复确认 409/撤销/列表、资料库四页、我的待办与逾期扫描 2 条并生成 `TASK_OVERDUE` 通知、分类与标签增删改及重名 409 `40903`、LOWER 访问控制台 403 `40304`、冻结 20% 与解冻、审计日志含 `PHONE_DECRYPT`/`DATA_EXPORT`/`CROSS_SCOPE_READ` |
| F6-FE 我的资料、我的任务、个人中心与旧 10 页下沉（已完成，commit `6516706`） | 新增 `api/me.js`、`api/library.js`、`api/exports.js`、`api/consoleContent.js`，`client.js` 加 `del`；新增 `views/LibraryView.vue`（我的文件/共享给我/我发起的下发/助手产出四标签页 + 导出二次确认弹窗与导出记录）、`views/MyTasksView.vue`（待开始/进行中/已完成/已逾期统计卡、逾期筛选、进度与回执操作、任务书管理入口）、`views/MeView.vue`（个人资料、查看完整手机号留痕、谁看过我的信息、仅 TOP 可见的分类树/标签/冻结保留集维护）；`AppShell.vue` 一级导航收敛为「工作台（总览/助手）/协同（动态/通知/会话）/我的（我的资料/我的任务/个人中心）/顶级管理（顶级控制台）」；`router/index.js` 旧 6 条路径重定向到 `/assistant-hub`、`/library`、`/me`，删除旧 6 个视图文件 | `npm run build` 成功（71 modules，JS 257.76kB / CSS 83.82kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测：下级 `f6_staff` 导航无顶级管理，资料库导出弹窗核对条数后点击「确认并下载 CSV」生成 `my_files-13.csv` 并写审计，我的任务显示已逾期 1 条，个人中心查看完整手机号显示明文且「谁看过我的信息」列出 `f6_vp` 的用途声明，6 条旧路径全部重定向；顶级 `f6_ceo` 可见「顶级管理」并在个人中心完成冻结 20%（保留集 1/已冻结 1）、解冻、新增与删除标签；360/480/768/1024/1440/1920 六档四页 `scrollWidth == clientWidth`，0 error-banner；个人中心截图视觉复核 8/10（无错位重叠，仅次要灰字与重复标题等细节）；验收数据（4 个 `f6_%` 账号及其导出/审计/通知/任务书/模板/标签/评测行）已 SQL 清理，系统与 F5 收尾状态一致，验收进程与容器已清理 |

| F6.1-BE 流水线检查点与断点续跑（已完成，commit `d87f179`） | `V11__f61_pipeline_checkpoint.sql` 仅新建 `pipeline_checkpoint` 表（`task_id` 主键、`payload_json`、`updated_at`，表数 46 -> 47）；新增 `PipelineCheckpoint` record（可 Jackson 反序列化，含 `parsed`/`reconstructedText`/`validate`/`classification`/`validateRetries`/`completedSteps`/`lastError`）与 `CheckpointRepository`（`INSERT ... ON DUPLICATE KEY UPDATE`）；改造 `PipelineOrchestrator` 每步 SUCCESS 后写检查点，续跑按 `completedSteps` 跳过已完成 Stage、复用快照输出、不重复发布 `ReconstructFinishedEvent`/`ClassifiedEvent`，ARCHIVE 前查 `archive_record` 保证幂等，`transition` 幂等并沿主干合法边推进，VALIDATE 补救次数沿用 `validateRetries`；`PipelineController` 新增 `GET /api/pipeline/tasks?limit=50`、`GET /api/pipeline/tasks/{taskId}/checkpoint`、`POST /api/pipeline/tasks/{taskId}/resume`（404 `40403`、409 `40902`）；`AssistantController` 补 `@Import(CheckpointRepository.class)`；新增 `PipelineResumeIntegrationTest` 4 例；`API.md` 补第 17 章 | `bash mvn-local.sh test` BUILD SUCCESS（242 用例：117 domain + 125 api，含新增 `PipelineResumeIntegrationTest` 4 例，Flyway 11 迁移校验通过，`SchemaMigrationTest` 表数 47）；真实 HTTP 探针 14 项全过：任务列表与 `completedSteps`、checkpoint 404 `40403`、resume 404 `40403`、全链路 5 步 DONE、DONE 续跑 409 `40902`、模拟中断在 ARCHIVE 前（状态 CLASSIFYING / `pendingSteps=['ARCHIVE']`）后 `POST resume` 回到 DONE 且 5 步齐全，PARSE/RECONSTRUCT/VALIDATE/CLASSIFY 各只执行 1 次、归档记录恰为 1 条 |
| F6.1-FE 流水线断点续跑控制台（已完成，commit `77e1710`） | `api/pipeline.js` 追加 `listPipelineTasks(limit=50)`、`getPipelineCheckpoint(taskId)`、`resumePipeline(taskId)`；新增 `views/PipelineView.vue`（任务列表、5 步芯片状态、开始/结束时间、终态禁用「终态」按钮、非终态「从断点继续」按钮、刷新与成功/错误提示，仅用现有 CSS 变量与通用类）；`AppShell.vue` 工作台分组加「流水线」入口；`router/index.js` 加 `/pipeline` 路由；`.gitignore` 加 `.idea/` | `npm run build` 成功（73 modules，JS 261.36kB / CSS 85.79kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测：顶级账号导航出现「流水线」并进入 `/pipeline`，任务列表显示 5 个步骤芯片与「终态」按钮；模拟中断后页面出现「从断点继续」，点击后提示「任务 1397 已从断点继续，当前状态 DONE，已完成 5 步」且列表刷新为 DONE/终态；360/480/768/1024/1440/1920 六档 `scrollWidth == clientWidth` 无横向溢出，0 error-banner；截图视觉复核布局整齐、芯片单行无裁切；验收数据（`f61_%` 账号、探针文档与任务、检查点、归档、审计、通知）已 SQL 清理，系统与 F6 收尾状态一致，验收进程与容器已清理 |

| F7 全链路验收、文档状态回写与交付整备（已完成） | README 修正过时内容：MySQL 端口 `3308` -> `3307`、Flyway 迁移清单由 V1–V5 改为 V1–V11、前端路由表由旧 10 页改为当前 14 个页面、目录树 `views/` 注释同步；`docs/IMPLEMENTATION-PLAN.md` 回写 F1–F7 状态、各阶段提交与证据、遗留与未排期项；未改任何业务源码 | `bash mvn-local.sh test` BUILD SUCCESS（242 用例：117 domain + 125 api，Flyway 11 校验通过，表数 47）；`bash mvn-local.sh -DskipTests package` BUILD SUCCESS；`npm run build` 成功（73 modules，JS 261.36kB / CSS 85.79kB）；`bash scripts/vector-eval.sh` 输出 `recall@3=1.0000 (10/10)` 与 `PASS`；`BASE_URL=http://localhost:18090 bash scripts/demo.sh` 输出 `DEMO OK`；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测：`/welcome` -> `/bootstrap` 创建唯一顶级账户 `f7_ceo` 自动登录、`/console` 正常、助手页问答与提交文本生成待确认结果卡片、`/library` 导出申请核对 1 条后确认下载 `my_files-20.csv`（状态 `CONFIRMED` 且审计留痕）、`/feed`/`/inbox`/`/me`/`/my-tasks`/`/pipeline` 均加载正常、六档宽度 360/480/768/1024/1440/1920 关键页面 `scrollWidth == clientWidth` 无横向溢出、0 console error 与 0 error-banner；验收与演示数据已 SQL 清理（保留 4 个演示基础用户、1 份 `vector.csv`、1 个基础分类，无顶级账户），18090/5173 无监听、MySQL/MinIO/Qdrant 已停止；敏感扫描 CLEAN，本地与远端一致 |

| R1 总览快捷入口与审计链接修正（已完成） | `frontend/src/views/DashboardView.vue`：`quickLinks` 改为 `/pipeline` 流水线、`/assistant-hub` 智能体助手、`/library` 我的资料、`/tasks` 任务书；引入 `authStore`，审计区「查看全部」改为仅 `authStore.user.tier === 'TOP'` 时显示并指向 `/console`；新增 `docs/REMAINING-TASKS.md` 盘点 F7 收口后待办（R1 小改、R2 界面入口恢复、R3 导航缺口、R4 视觉打磨、R5 真实数据、R6 大项 backlog） | `npm run build` 成功（73 modules，JS 261.46kB / CSS 85.79kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测顶级账号登录后总览 4 张快捷卡片 href 与标题分别为 `/pipeline`、`/assistant-hub`、`/library`、`/tasks`，审计区链接为 `/console` 且文案「查看全部」，0 error-banner；验收账号 `r1_probe` 与审计/通知数据已 SQL 清理（`user` 4、顶级账户 0、`audit_log` 0），18090/5173 无监听，MySQL/MinIO/Qdrant 已停止 |

| R2 恢复人工复核、分享与下发、评测入口与任务书导航（已完成） | 新增 `frontend/src/components/ReviewPanel.vue`（复用 F6 删除的 `ReviewsView`，去掉页头）、`SharePanel.vue`（复用 `DocumentsView`）、`EvalPanel.vue`（复用 `EvalView`）；`PipelineView.vue` 加「处理任务 / 人工复核」页签并读 `query.tab`；`LibraryView.vue` 加「分享与下发」页签并读 `query.tab`、跳过计数徽标；`ConsoleView.vue` 加「评测」区块与副标题；`AppShell.vue` 协同分组补「任务书」；`router/index.js` `/reviews` -> `/pipeline?tab=reviews`、`/documents` -> `/library?tab=share`、`/eval` -> `/console`，`/pipeline` 标题改为「流水线」；新增 `docs/R2A-FRONTEND-TASK.md`、`docs/R2B-FRONTEND-TASK.md`，更新 `docs/REMAINING-TASKS.md` | `npm run build` 成功（82 modules，JS 291.11kB / CSS 98.65kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测顶级账号登录后：导航出现「任务书」指向 `/tasks`；打开 `/reviews` 落到 `/pipeline?tab=reviews` 且「人工复核」页签激活、显示状态筛选与复核列表（0 条无报错）；打开 `/documents` 落到 `/library?tab=share` 且「分享与下发」页签激活、显示文档分享/文档下发/我的下发面板；打开 `/eval` 落到 `/console` 并显示「评测」区块与评测跑批表单；全程 0 error-banner；验收账号 `r1_probe` 与审计/通知数据已 SQL 清理（`user` 4、顶级账户 0、`audit_log` 0），18090/5173 无监听，MySQL/MinIO/Qdrant 已停止 |

| R4 欢迎页动效、登录页视觉升级、面板去技术化文案与清理死模块（已完成） | `WelcomeView.vue` 加 hero/功能卡片/底部面板入场淡入上移、光晕漂浮、reduced-motion 关闭；`LoginView.vue` 改统一渐变背景与光晕、桌面两栏（左侧品牌主张与要点、右侧玻璃感卡片）、渐变主按钮、入场动效、页脚、reduced-motion，登录提示去掉 `AUTH_ENABLED` 等开发术语（表单逻辑与字段 id 未动）；`SharePanel.vue`/`EvalPanel.vue`/`ReviewPanel.vue` 说明、字段标签、校验提示与表格列头改中文，去掉接口路径与状态码黑话，`SharePanel` 挂载时用 `authStore.user.userId` 带入当前登录人编号；删除无人引用的 `frontend/src/api/audit.js`；新增 `docs/R4A-FRONTEND-TASK.md`、`docs/R4B-FRONTEND-TASK.md` | `npm run build` 成功（83 modules，JS 292.10kB / CSS 103.25kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173 浏览器实测：`/welcome` 计算样式确认 hero-title 与 feature-card 为 fade-up 动画、aura 为 aura-float 动画，六档宽度（360/480/768/1024/1440/1920）`scrollWidth == clientWidth` 无横向溢出；`/login` 实测 1024/1440/1920 显示左侧展示区（flex）、768/480/360 隐藏（none），卡片宽 420/328，主按钮为渐变，页脚为「WorkNexus · 企业智能协同平台」，六档无溢出；登录后 `/library?tab=share` 五个默认编号输入框均带入当前用户编号 996454，面板内无 `/api/` 与 SHARE_GRANT/40303 等字样；`/console` 评测区块无 `/api/`、`409`、`eval_run` 字样；`/pipeline?tab=reviews` 无 `/api/`；全程 0 error-banner；验收账号 `r1_probe` 与审计/通知数据已 SQL 清理（`user` 4、顶级账户 0、`audit_log` 0），18090/5173 无监听，MySQL/MinIO/Qdrant 已停止 |

| R5 提效看板演示数据脚本（已完成） | 新增 `scripts/demo-metrics-seed.sql`（固定 id 段 900001 起，先清后插：40 份「演示-」文档与 data_record、40 条 process_task（32 DONE / 4 FAILED / 2 MANUAL_REVIEW / 2 RUNNING）、188 条 task_step、10 条 review_queue、24 条 agent_run（15 SUCCESS / 5 ESCALATED / 4 FAILED）、48 条 agent_step）与 `scripts/demo-metrics-seed.sh`（读 `.env` 的 `DB_PASSWORD`，支持 `--reset` 只清演示数据，打印与 `MetricsService.efficiency()` 同口径汇总，设置 `BASE_URL` 时额外打印接口 JSON）；README 补脚本说明与目录树；新增 `docs/R5-SEED-TASK.md` | `bash scripts/demo-metrics-seed.sh` 连跑两次，汇总行一致：`totalTasks=40 successRate=0.8000 reviewCount=10 reviewRate=0.2500 agentRunCount=24 agentClosureRate=0.6250 totalTokens=447000 totalCost=2.4000 p95DurationMs=381000`；`--reset` 后 `process_task` 为 0，再执行恢复为 40；库内核对 `user` 4、`document` 41（原有 `vector.csv` 4019 保留 + 40 份演示文档）、`task_step` 188、`review_queue` 10、`agent_run` 24、`agent_step` 48；真实服务 18090（`AUTH_ENABLED=true`）+ 5173：`GET /api/metrics/efficiency` 返回 `totalTasks 40 / successRate 0.8 / reviewCount 10 / reviewRate 0.25 / agentRunCount 24 / agentSuccessCount 15 / agentClosureRate 0.625 / totalTokens 447000 / totalCost 2.4 / p95DurationMs 381000`，浏览器登录后总览看板显示 40、80%、10、25%、24、15、62.5%、447,000、2.40、381,000 ms，0 error-banner；验收账号 `r1_probe` 与审计/通知已清理（`user` 4、顶级账户 0），演示数据保留，18090/5173 无监听，MySQL/MinIO/Qdrant 已停止 |

| R6-1 LLM 任务项识别（已完成） | 后端：`ModelGateway` 新增 `extractTaskItems(String)` 与 `TaskItemDraft(title, description, dueHint)`；`StubModelGateway` 按换行/分号切段、去编号符号、标题取前 40 字、识别「X月X日」与「今天/明天/本周X/下周X/月底」截止提示，最多 50 条，空结果抛异常；`HttpModelGateway` 用 `model-small` 走 `chatForJson` 解析 `items` 并过滤空标题，异常或空回退桩；新增 `TaskDraftController`（`@Import(ModelGatewayConfig.class)`，`POST /api/tasks/task-books/draft-items`，空文本 400 `40001`、超 2000 字 400 `40001`，不写库不写审计）；新增 `TaskDraftIntegrationTest` 6 例。前端：`api/tasks.js` 增 `draftTaskItems(text)`；`TasksView.vue` 模板面板加「智能拆解」区域（`#tpl-draft-text`、可编辑草稿行、删除、应用到任务项回填 `templateItemsJson`、模板面板说明改中文）；无新迁移、无新表 | `bash mvn-local.sh test` BUILD SUCCESS：117 domain + 131 api = 248 用例，其中 `TaskDraftIntegrationTest` 6 例全过；`bash mvn-local.sh -pl worknexus-api -am package -DskipTests` 成功；`npm run build` 成功（82 modules，JS 295.64kB / CSS 103.95kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173：`POST /api/tasks/task-books/draft-items` 传三行含编号与符号文本返回 3 条（`3月15日前提交报销单` dueHint `3月15日`、`本周五完成周报` dueHint `本周五`、`整理归档材料` dueHint null），空白文本返回 400；浏览器登录进 `/tasks`，填同样文字点「智能拆解」出现 3 条可编辑草稿，点「应用到任务项」后 `itemsJson` 回填 3 条且说明含「（建议截止：3月15日）」，填模板名后点「创建模板」成功（id=866，库中 `task_template` 该行 `items_json` 3 条）；验收后库已清理并重灌 R5 演示数据（`user` 4、顶级 0、`process_task` 40、`review_queue` 10、`agent_run` 24、`task_template` 0），发现 `mvn test` 会清掉业务表演示数据，需重跑 `scripts/demo-metrics-seed.sh` 恢复；18090/5173 无监听 |

| R6-2 RAG 知识问答（已完成） | 后端：`ModelGateway` 新增 `answerWithCitations(question, contexts)` 与 `RagAnswer(answer, cited)`；`StubModelGateway` 逐行截断 80 字并标 `[编号]`、无命中回「没有找到你有权限查看的相关资料。」；`HttpModelGateway` 用 `model-large` 走 `chatForJson` 要求 `{answer,cited}`，异常或空回答回退桩；`AssistantService` 构造器追加 `ModelGateway` 与 `AuditService`，新增 `ragAsk(userId, question)` 复用 `retrieve`（向量+关键词召回与 `canView` 权限过滤）、写审计 `ASSISTANT_RAG_ASK`（`target_type=ASSISTANT_RAG`、`data_scope=SELF`、`purpose` 取问题前 120 字），不写会话与消息；`AssistantController` `@Import` 补 `AuditService`，新增 `POST /api/assistant/rag/ask`；新增 `RagIntegrationTest` 5 例。前端：`api/assistant.js` 增 `ragAsk`；`AssistantView.vue` 输入区加「处理资料 / 查资料」模式切换、`ragBusy/ragResult/ragError`、主按钮在查资料模式改文案并调接口、消息列表上方新增查资料结果卡片（回答、引用列表、过滤提示、清空结果）；`API.md` 第 19 章 | `bash mvn-local.sh test` BUILD SUCCESS：117 domain + 136 api = 253 用例，其中 `RagIntegrationTest` 5 例全过（顶级命中写审计、A 部门命中、B 部门被过滤 `filteredOut>=1`、空问题 400 `40001`、超长 400、未登录 401）；`package -DskipTests` 成功；`npm run build` 成功（82 modules，JS 297.78kB / CSS 104.59kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173：`POST /api/assistant/rag/ask` 问「演示-周报」返回回答「根据资料整理：[1]《演示-周报-37》…」与 5 条引用（`LEXICAL`，分数 0.5），`audit_log` 出现 2 条 `ASSISTANT_RAG_ASK`（`target_type=ASSISTANT_RAG`，`purpose=演示-周报`）；浏览器登录助手页点击「查资料」模式主按钮变「查资料」，提问后出现「查资料结果」卡片（回答 + 5 条引用 + 清空结果按钮），0 error-banner；验收后已清理测试与探测数据（含助手会话/结果/消息表）并重灌 R5 演示数据（`user` 4、顶级 0、`process_task` 40、`review_queue` 10、`agent_run` 24、`audit_log` 0、`assistant_session` 0）；18090/5173 无监听 |

| R6-3 网关缓存、限流与告警（已完成） | 新增 `GatewayProperties`（`worknexus.gateway.cache.enabled/ttl-ms`、`rate-limit.enabled/login-per-minute/default-per-minute`，`application.yml` 补可被环境变量覆盖的配置段）；新增 `RateLimitFilter`（`@Order(HIGHEST_PRECEDENCE+30)`，仅 POST：`/api/auth/login` 10/分钟、`/api/assistant/**` 与 `/api/files/upload` 60/分钟，键为已登录用户 `user:<id>` 否则 `ip:<X-Forwarded-For 或 remoteAddr>`，本机回环不豁免，内存令牌桶按容量/60 每秒补充，超限返回 429 + `Retry-After` + `{"code":"42901","message":"操作过于频繁，请稍后再试"}` 并累加 `worknexus_ratelimit_rejected_total{path}`）；新增 `ResponseCacheFilter`（`@Order(+40)`，仅缓存 GET `/api/metrics/efficiency`、`/api/console/summary`、`/api/forum/topics` 的 200 JSON，缓存键含用户维度与查询串，命中 `X-Cache: HIT` 未命中 `MISS`，任意非 GET 清空缓存，TTL 过期与超 2000 条清理）；`TraceIdFilter`/`AuthFilter` 仅加 `@Order`（+10/+20）；`monitoring/alerts.yml` 增 `HighRateLimitRejection` 规则；`frontend/src/api/client.js` 429 统一友好文案；新增 `GatewayFilterUnitTest` 5 例与 `GatewayIntegrationTest` 2 例，新增 `worknexus-api/src/test/resources/application.properties` 在测试环境默认关闭限流与缓存；`API.md` 第 20 章 | `bash mvn-local.sh test` BUILD SUCCESS：117 domain + 143 api = 260 用例，其中 `GatewayFilterUnitTest` 5 例（含 127.0.0.1 无代理头登录同样被限流）、`GatewayIntegrationTest` 2 例全过；`promtool check rules /alerts.yml` 输出 `SUCCESS: 4 rules found`；`npm run build` 成功（82 modules，JS 297.86kB / CSS 104.59kB）；真实服务 18090（`AUTH_ENABLED=true`）：登录顶级账号后 `GET /api/metrics/efficiency` 两次响应头依次 `X-Cache: MISS`、`X-Cache: HIT`，`GET /api/console/summary` 同样 MISS 后 HIT；用 `X-Forwarded-For: 10.7.7.7` 连续 11 次 POST `/api/auth/login` 错误口令，前 10 次 401、第 11 次 429 响应体 `{"code":"42901","message":"操作过于频繁，请稍后再试"}`、第 12 次 `Retry-After: 5`、`Content-Type: application/json;charset=UTF-8`，`/actuator/prometheus` 出现 `worknexus_ratelimit_rejected_total{application="worknexus",path="login"} 2.0`；验收后已清理账号与审计并重灌 R5 演示数据（`user` 4、顶级 0、`process_task` 40、`audit_log` 0），18090/5173 无监听 |

| R6-4 自然语言查询 DSL（已完成） | 后端：`ModelGateway` 新增 `translateQuery(question, today)` 与 `QueryDsl(entity, metric, field, filters:[Filter(field,op,value)], groupBy)`；`StubModelGateway` 按关键词识别实体（任务/待办走 TASK）、SUM 金额、doc_type/状态/本月/上月筛选与分组（doc_type/category_id/status/assignee_id）；`HttpModelGateway` 用 `model-small` 要求输出 JSON DSL，异常/空实体回退桩；新增 `QueryNlService`（静态 `validate` 校验实体/metric/字段白名单/op/条数/分组合法性，`nlQuery` 翻译->校验->参数化 SQL，DOCUMENT 非顶级限制部门子树/上传者/未过期 ACL、TASK 非顶级限制 `assignee_id`，SUM 取 `data_record.payload $.amount`，写审计 `NL_QUERY_RUN`，返回 `QueryResult(dsl, columns, rows, rowCount, traceId)`）与 `QueryNlController`（`@Import(ModelGatewayConfig, AuditService)`，`POST /api/query/nl`，未登录 401、空问题 400 `40001`）；新增 `QueryNlServiceTest` 12 例与 `QueryNlIntegrationTest` 6 例。前端：新增 `api/query.js` 的 `nlQuery`；`DashboardView.vue` 新增「一句话查数」卡片（输入框、查询按钮、分组/数值表格、可展开解析结果）；`API.md` 第 21 章 | `bash mvn-local.sh test` BUILD SUCCESS：117 domain + 161 api = 278 用例，`QueryNlServiceTest` 12 例与 `QueryNlIntegrationTest` 6 例全过（A 员工「本月报销单总金额」=300.50 只算本部门两份、B 部门 999 不计；「各类型文档数量」A 员工 2、TOP 3；「未完成任务数」A 员工 1、TOP 2；空问题 400 `40001`、未登录 401、审计 `NL_QUERY_RUN` 落库）；`package -DskipTests` 成功；`npm run build` 成功（83 modules，JS 299.72kB / CSS 106.24kB）；真实服务 18090（`AUTH_ENABLED=true`）+ 5173：给两份演示报销单 data_record 临时写入 amount 128.50 与 200.00，TOP 账号 `POST /api/query/nl` 实测「各类型文档数量」返回 发票/合同/周报/报销单 各 10，「本月报销单总金额」返回 `328.50` 且 DSL 带 `doc_type=报销单` 与 `created_at 2026-12-01~2026-12-31`，「未完成任务数」返回 0，「报销单文档数量」返回 10；浏览器总览页「一句话查数」输入「各类型文档数量」点查询出现 4 行表格（发票/合同/周报/报销单 各 10）与「查看解析结果」，最近审计出现 4 条 `NL_QUERY_RUN`，0 error-banner；验收后已清理账号/审计并重灌演示数据（`user` 4、顶级 0、`process_task` 40、`audit_log` 0、演示 payload 还原为仅 title），18090/5173 无监听 |

| R6-5 OCR 与表格还原服务化（已完成） | 新增 `ocr/` 边车（`ocr_service.py`：Flask 监听 8866，`GET /health`、`POST /ocr`，`group_into_rows`/`build_result` 行归并与表格行还原；引擎最终采用 `rapidocr-onnxruntime==1.4.4`（内置 PP-OCR 中文模型，onnxruntime 推理），原因：paddlepaddle 2.6.2 + paddleocr 2.7.3 在本机 Docker Desktop VM 初始化时 SIGILL 崩溃且导入 pyclipper 报 zlib 错，改用同源 PP-OCR 模型经 onnxruntime 运行；`ocr/Dockerfile`、`ocr/test_grouping.py`、`ocr/README.md`）；新增 `worknexus-infra` 的 `com.worknexus.infra.ocr`：`OcrProvider`、`OcrResult`、`StubOcrProvider`、`HttpOcrProvider`（POST `{endpoint}/ocr`，任何异常 warn 后返回空结果不阻断）、`OcrConfig`（`worknexus.ocr.provider=stub|http`、`endpoint`、`timeout-ms`，`application.yml` 补配置段）；`worknexus-infra/pom.xml` 增 `spring-web` 依赖；`ParseStage` 构造器注入 `(JdbcTemplate, OcrProvider, StorageService)`：文档为 `image/*` 且 payload 尚无 `ocrText` 时取对象存储字节调用 OCR，合并写入 `ocrText` 与 `tableRows` 并作为新 payload，非图片或 OCR 为空保持原逻辑，已有 `ocrText` 跳过；`OcrRegionTool` 支持 `imageBase64` 调 provider；`ToolRegistry` 注入可空 `OcrProvider`；四个 `@Import(ParseStage)` 的控制器补 `OcrConfig`（ClassifyOnly/SmartClassify 同时补 `StorageConfig`）；`docker-compose.yml` 新增 `ocr` 服务（build ./ocr，8866，healthcheck）与 app 的 `OCR_PROVIDER=${OCR_PROVIDER:-http}`/`OCR_ENDPOINT`/`OCR_TIMEOUT_MS` 及 depends_on；`AssistantView.vue` 提示文案补图片扫描件 OCR 说明；`README.md`、`API.md` 第 22 章、`ocr/README.md` 同步为 RapidOCR 口径 | `bash mvn-local.sh test` BUILD SUCCESS：117 domain + 165 api = 282 用例，`OcrProviderUnitTest` 3 例、`OcrParseIntegrationTest` 1 例全过；`package -DskipTests` 成功；`npm run build` 成功（JS 299.77kB / CSS 106.24kB）；`python -m py_compile ocr/ocr_service.py ocr/test_grouping.py` 退出 0；`docker compose -p worknexus config -q` 通过；镜像 `worknexus-ocr` 构建成功（2.76GB，旧 Paddle 版；RapidOCR 版重建后 `docker compose -p worknexus up -d --build ocr` 成功，`worknexus-ocr-1` healthy）；容器内 `python -m unittest test_grouping -v` 4 例 OK；真实请求 `POST http://localhost:8866/ocr` 传 900x320 表格图片（项目/金额/日期、差旅报销 128.50 2026-12-05、办公用品 56.00 2026-12-08）返回 `text` 三行、`lines` 三条、`tables` 3 行 3 列全部正确；端到端：后端 18090 以 `OCR_PROVIDER=http OCR_ENDPOINT=http://localhost:8866 STORAGE_PROVIDER=minio AUTH_ENABLED=true` 启动，上传 r65_table.png（fileAssetId 4458）并 `POST /api/imports`（documentId 900919、dataRecordId 900889）再 `POST /api/pipeline/full`（taskId 900418），PARSE 成功且 `data_record.payload` 变为含 `ocrText`（三行识别文本）与 `tableRows`（3x3 单元格），任务最终 MANUAL_REVIEW；验收后清理上传与导入数据并重灌 R5 演示数据（`user` 4、顶级 0、`process_task` 40、`document` 40、`audit_log` 0），18090/5173 无监听，`worknexus-ocr-1`、mysql、minio 保持运行；环境说明：Docker Desktop 原手动代理 127.0.0.1:7892 已不可用导致镜像构建无法联网，已将 Docker Desktop 代理模式改为 system（原配置备份在 `settings-store.json.bak-r65`）并重启引擎 |

| R6 整体验收（R6-1 到 R6-5 收口，已完成） | 未改业务代码，仅按 `docs/R6-ACCEPTANCE-TASK.md` 复验五个子阶段并回写台账；本轮未新增提交内的业务改动（验收数据与文档回写见本行） | `bash mvn-local.sh test` BUILD SUCCESS：117 domain + 165 api = 282 用例；`package -DskipTests` 成功；`npm run build` 成功（JS 299.77kB / CSS 106.24kB）；后端 18090（`STORAGE_PROVIDER=minio`、`OCR_PROVIDER=http`、`OCR_ENDPOINT=http://localhost:8866`，不开鉴权）执行 `BASE_URL=http://localhost:18090 bash scripts/demo.sh` 输出 `DEMO OK`（末尾提效看板 totalTasks 43 / successRate 0.744 / agentClosureRate 0.7）；改用 `AUTH_ENABLED=true` + 5173 浏览器回归：总览 10 张 KPI 显示 40 / 80% / 10 / 25% / 24 / 15 / 62.5% / 447,000 / 2.40 / 381,000ms，「一句话查数」问「各类型文档数量」给出 发票/合同/周报/报销单 各 10 四行表格；`/tasks` 模板面板「智能拆解」三行文字拆出 3 条草稿并「应用到任务项」回填 itemsJson（说明含「（建议截止：3月15日）」）；助手页「查资料」模式问「演示-周报」出现「查资料结果」卡片与 5 条词法引用；接口层 `GET /api/metrics/efficiency` 连续两次 `X-Cache` 为 MISS 后 HIT，`X-Forwarded-For: 10.7.7.8` 连打 11 次错误登录前 10 次 401、第 11 次 429，`http://localhost:8866/health` 返回 `{"status":"UP"}`；OCR 端到端上传表格图（fileAssetId 4499）导入并 `POST /api/pipeline/full` 后 `data_record.payload` 含三行 `ocrText` 与 3x3 `tableRows`；全程 0 error-banner；验收后清理临时账号/审计/助手会话与上传数据并重灌演示数据（`user` 4、顶级 0、`process_task` 40、`document` 40、`audit_log` 0），18090/5173 无监听，mysql/minio/ocr 容器保持运行 |

| FE-A 设计基座与统一控件（前端风格重绘第一阶段，已完成） | 新增 `frontend/src/components/ui/BaseSelect.vue` 与 `frontend/src/styles/ui.css`（`main.js` 引入）；`tokens.css` 新增控件/弹层/浅底变量并把 `--focus-ring-offset` 改为 `-2px` 内缩焦点；12 处原生 `<select>` 全部替换为 `BaseSelect`（保留原 id、v-model、disabled、aria-label、选项取值与回调） | 前端构建成功：86 modules / JS 312.01 kB / CSS 117.30 kB；`grep` 校验 `frontend/src` 除 `BaseSelect.vue` 外无 `<select>`/`<option>`，新文件无硬编码十六进制颜色；浏览器实测（1440 宽顶级账号）：`/console` `#cu-tier` 触发器高 40、隐藏原生 select `aria-hidden=true`、弹出层 `role=listbox` 挂在 body 且 `position:fixed`、选项 `aria-selected` 唯一、点选后隐藏 select 值与触发器文字同步、点外部关闭；`/tasks` `#publish-mode` 由 BY_PERSON 切到 BY_POSITION 两端值同步；`#progress-status` 键盘 ArrowDown 打开（`aria-activedescendant` 生效）、ArrowDown+Enter 选到 DONE、Escape 关闭并回焦；`/feed`、`/me`、`/library?tab=share`、`/pipeline?tab=reviews`、`/chat`、`/助手-hub` 弹层均在视口内且点外部关闭；480 宽移动端会话下拉触发器宽 312 高 40、弹层 312 宽在视口内；360/768/1440 无横向溢出，全程 0 console error；验收后已停 18090/5173 并还原临时改动 |

| FE-B 页面产品化重绘（前端风格重绘第二阶段，已完成） | 改 `TasksView.vue`（任务项改可增删移的编辑表格为主输入，JSON 移入默认折叠的「高级：直接编辑 JSON」区且双向同步，创建人自动预填当前用户，智能拆解回填清单，发布/进度/回执/汇总全部中文标签且去掉接口路径与 SQL，创建任务书后自动把编号填入发布表单）、`ConsoleView.vue`（部门改统一自绘下拉，选项来自用户列表部门与个人资料部门名，角色/审批/审计动作与对象中文映射）、`DashboardView.vue`（KPI 2 行 5 列共 10 张无空位，新增任务状态分布条与任务成功率圆环，审计表头中文、对象中文）、`ReviewPanel/SharePanel/EvalPanel`（状态与原因中文映射、SharePanel 文档下拉只取共享文档行的 documentId 避免误用 fileId 并自动预填当前用户编号、EvalPanel 去掉 holdoutOnly 英文标签）；Hermes 复核时修正分布条只画已完成/未完成两段并把待复核数量单独标注，避免与 KPI 复核任务数不一致 | `npm run build` 成功：86 modules / JS 327.44 kB / CSS 120.41 kB；可见文本扫描 6 个文件无接口路径、SQL、`itemsJson`、`templateId`、`bookId=`、`assignmentId=`、`holdoutOnly` 等残留（仅脚本区提交载荷保留字段名）；浏览器实测（1440 宽顶级账号，0 console error）：`/tasks` 可见文本 0 泄漏、`#tpl-creator`/`#book-creator` 预填 998310、任务项表格 2 行→添加 3 行→删除回 2 行→下移首行变「周报」→智能拆解 3 条并应用为 3 行、`#tpl-items` 位于折叠的 details 内；`/` KPI 网格 5 列 10 张分两行（纵坐标 346/478）、分布条图例「已完成 32 / 未完成 8」+ 待复核 10 项单独标注、成功率圆环 80%、审计表头「编号/操作/操作人/对象/数据范围/用途/追踪号」、768 宽 3 列 / 360 宽 2 列均无横向溢出；`/console` 部门为自绘下拉（选项 不指定部门/root（1）/部门 #2/部门 #3）、层级触发器显示「下级」、页面无 `/api/` 与 UPPER/LOWER；`/pipeline?tab=reviews` 无 PENDING/HANDLED/APPROVED/documentId 残留；`/library?tab=share` 自动预填 4 个当前用户编号且无 `boss=101`、`(sent)` 等示例残留；`/console` 评测无 holdoutOnly 残留；验收后已还原测试账号口令、清审计并停 18090/5173 |

| FE-C 全站一致性巡检与收尾（前端风格重绘第三阶段，已完成） | 改剩余 12 个文件：`ChatView.vue`、`AssistantView.vue`、`PipelineView.vue`、`LibraryView.vue`、`MeView.vue`、`MyTasksView.vue`、`FeedView.vue`、`InboxView.vue`、`AppShell.vue`、`WelcomeView.vue`、`LoginView.vue`、`OnboardingGuide.vue`；统一页头/卡片 `ui-card`/表格 `ui-table`/输入 `ui-input`/按钮与页签样式，流水线状态与步骤 chip 中文化（解析/重构/校验/分类/归档，运行中/待人工复核/失败等），聊天页删除大段接口说明改中文产品文案，助手页 traceId 改「追踪号」并清理英文字段名，资料库导出确认范围与数据范围中文化，个人中心冻结样本说明改中文并去掉 is_holdout/holdoutOnly，动态可见范围与通知/会话/消息类型中文映射；AppShell 导航补 hover/focus-visible 过渡，登录/欢迎/引导卡片按钮对齐共享控件；不改接口、路由、权限与元素 id | 构建成功：86 modules / JS 331.59 kB / CSS 116.72 kB；源码可见文案扫描 12 个文件无 `/api/`、SQL、`DATA_EXPORT`、`traceId 可追溯`、`is_holdout`、`holdoutOnly` 等模板残留（仅脚本区 `documentId`/`conversationId`/`msgType` 等字段读取）；浏览器实测：未登录 `/welcome`、`/login` 无泄漏无报错无横向溢出；登录后对 `/`、`/pipeline`、`/pipeline?tab=reviews`、`/library`、`/library?tab=share`、`/tasks`、`/my-tasks`、`/me`、`/feed`、`/inbox`、`/chat`、`/助手-hub`、`/console` 共 13 条路由在 360/480/768/1024/1440/1920 六档宽度共 78 次加载全部 `scrollWidth <= clientWidth + 1`、0 个 `.error-banner`、0 条 console error；1440 宽页面可见正文扫描无 `/api/`、`Unauthorized`、`40302`、`eval_run`、`holdoutOnly`；人工查看 `/chat` 与 `/pipeline` 截图确认卡片/表格/页签/状态徽标风格统一；验收后已还原测试账号口令、清审计并停 18090/5173 |

## 14. 测试策略

| 层级 | 内容 | 工具 |
|---|---|---|
| 单元测试 | 状态机迁移、权限判定、保真度算法、脱敏 | JUnit 5 + Mockito |
| 集成测试 | 导入事务、两条流水线、Agent 循环、分发 | Spring Boot Test + Testcontainers |
| 评测回归 | 保真度 + 5 项指标，Prompt/模型变更跑基线对比 | `POST /eval/runs` + CI 门禁 |
| 压测 | 20 并发导入，P95 统计 | JMeter / wrk + 埋点 |

**验收原则**：每个工作单贴真实运行输出，不接受"已完成"口头结论。数字（保真度、复核率、成本、P95）来自真实评测与压测，口径自洽。

---

## 15. 决策索引（阶段 1-10 速查）

| 阶段 | 主题 | 一句话结论 |
|---|---|---|
| 1 | 数据地基 | 原文件入 MinIO、不去重；三表同事务；import_operation 持久化；缺表补齐 |
| 2 | 权限组织 | 可配置树状角色 + CEO；两棵树；继承+裁剪；approval/position 表；递归无层级限制 |
| 3 | 主干流水线 | LLM/Agent 主干必经；两模式分叉；VALIDATE 查信息无损；保真度；状态机规则 |
| 4 | 分类归档 | 结构化条件表达式存 JSON；多规则按 sort 取第一条；三级策略；主分类树+多维标签 |
| 5 | Agent 层 | 统一智能处理层三场景；15 工具共享；trigger_reason 区分；映射存 payload；trace 记摘要 |
| 6 | 评测回流 | 保真度=映射覆盖率；6 指标；60-100 份含 20% 保留集；回归阻断 |
| 7 | 任务协同 | items_json 数组；三种分发；完成率口径；Markdown 周报；主管确认后发布 |
| 8 | 会话通知 | WS+增量拉取；系统消息自动写；游标算未读；成员由业务对象推导 |
| 9 | 非功能 | 应用内事件起步；真实压测 20 并发；AES 加密+脱敏；traceId 全链路；compose 四服务 |
| 10 | 闭环验收 | 错误码表；5 领域事件；前端主链路；compose 配置；三条演示主线（补充后四条，见第 15 章） |

---

## 16. 附录：术语表

| 术语 | 含义 |
|---|---|
| 保真度 | 重构结果能还原原文原始信息的比例，用「原文片段→字段映射」覆盖率计算 |
| 无损重构 | 把原始信息全量转成结构化数据、不丢原始含义（阶段 3） |
| 对象绑定会话 | 任务/文档/复核单各有会话线程，消息天然带业务上下文（决策一） |
| 数据范围 | SELF/DEPT/DEPT_TREE/ALL，由 MyBatis 拦截器统一注入（阶段 2） |
| 资源 ACL | 单文档显式授权给个人，带到期回收（v1 最小版，阶段 2） |
| trigger_reason | agent_run 区分重构/例外/任务识别三场景的字段（阶段 5） |
| 保留集 | 20% 不参与任何调参的评测样本（阶段 6） |
| 断点续跑 | 从最后成功步骤的下一步恢复，不重跑已成功步骤（阶段 3） |

---

*文档状态：v1.6 · 依据 DESIGN.md v1.5 设计定稿 · W1-W6 已完成 · W7 大档对象存储与验收补强已规划（未开工）*
