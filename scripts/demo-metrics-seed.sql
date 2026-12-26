-- WorkNexus 提效看板演示数据（可重复执行：先按固定 id 段清理旧演示数据，再插入）
-- 仅涉及演示固定 id 段，不删除范围以外的任何行：
--   document 900001-900040 / data_record 900001-900040 / process_task 900001-900040
--   review_queue 900101-900110 / agent_run 900201-900224
-- 用法：bash scripts/demo-metrics-seed.sh
-- 或：docker exec -i worknexus-mysql-1 mysql -uroot -p*** worknexus < scripts/demo-metrics-seed.sql

SET NAMES utf8mb4;

-- [CLEANUP-START]
DELETE FROM agent_step WHERE run_id BETWEEN 900201 AND 900224;
DELETE FROM review_queue WHERE id BETWEEN 900101 AND 900110;
DELETE FROM agent_run WHERE id BETWEEN 900201 AND 900224;
DELETE FROM task_step WHERE task_id BETWEEN 900001 AND 900040;
DELETE FROM archive_record WHERE document_id BETWEEN 900001 AND 900040;
DELETE FROM process_task WHERE id BETWEEN 900001 AND 900040;
DELETE FROM data_record WHERE id BETWEEN 900001 AND 900040;
DELETE FROM document WHERE id BETWEEN 900001 AND 900040;
-- [CLEANUP-END]

-- [INSERT-START]
-- 1. document：40 条，doc_type 按 周报/报销单/合同/发票 轮换，status 与任务一致
INSERT INTO document (id, file_asset_id, workspace_id, doc_type, title, status, category_id, confidence, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 40
)
SELECT
  900000 + n,
  NULL,
  1,
  ELT(1 + MOD(n - 1, 4), '周报', '报销单', '合同', '发票'),
  CONCAT('演示-', ELT(1 + MOD(n - 1, 4), '周报', '报销单', '合同', '发票'), '-', n),
  CASE
    WHEN n <= 32 THEN 'DONE'
    WHEN n <= 36 THEN 'FAILED'
    WHEN n <= 38 THEN 'MANUAL_REVIEW'
    ELSE 'RUNNING'
  END,
  CASE WHEN MOD(n - 1, 4) = 0 THEN 1 ELSE NULL END,
  ROUND(0.90 + MOD(n - 1, 10) * 0.01, 4),
  DATE_SUB(NOW(), INTERVAL n DAY)
FROM seq;

-- 2. data_record：40 条，与文档同序号一一对应
INSERT INTO data_record (id, document_id, workspace_id, schema_code, payload, source_type, version, is_latest, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 40
)
SELECT
  900000 + n,
  900000 + n,
  1,
  'DEMO_DOC',
  JSON_OBJECT('title', CONCAT('演示文档 ', n)),
  'UPLOAD_DOC',
  1,
  1,
  DATE_SUB(NOW(), INTERVAL n DAY)
FROM seq;

-- 3. process_task：40 条，1-32 DONE，33-36 FAILED，37-38 MANUAL_REVIEW，39-40 RUNNING
INSERT INTO process_task (id, document_id, data_record_id, pipeline_code, status, trace_id, tokens, cost, started_at, finished_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 40
)
SELECT
  900000 + n,
  900000 + n,
  900000 + n,
  'FULL_PIPELINE',
  CASE
    WHEN n <= 32 THEN 'DONE'
    WHEN n <= 36 THEN 'FAILED'
    WHEN n <= 38 THEN 'MANUAL_REVIEW'
    ELSE 'RUNNING'
  END,
  CONCAT('demo-metrics-', LPAD(n, 3, '0')),
  1200 + (n - 1) * 90,
  ROUND(0.0100 + (n - 1) * 0.0020, 4),
  DATE_SUB(NOW(), INTERVAL n HOUR),
  CASE
    WHEN n <= 32 THEN DATE_ADD(DATE_SUB(NOW(), INTERVAL n HOUR), INTERVAL (40 + n * 11) SECOND)
    WHEN n <= 36 THEN DATE_ADD(DATE_SUB(NOW(), INTERVAL n HOUR), INTERVAL ((n - 32) * 40 + 60) SECOND)
    WHEN n <= 38 THEN DATE_ADD(DATE_SUB(NOW(), INTERVAL n HOUR), INTERVAL (300 + (n - 37) * 60) SECOND)
    ELSE NULL
  END
FROM seq;

-- 4. task_step：DONE 5 步，FAILED 4 步（CLASSIFY 失败），MANUAL_REVIEW 4 步，RUNNING 2 步
INSERT INTO task_step (task_id, step_name, status, duration_ms, err_msg, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 40
),
steps(s, step_name) AS (
  SELECT 1, 'PARSE'
  UNION ALL SELECT 2, 'RECONSTRUCT'
  UNION ALL SELECT 3, 'VALIDATE'
  UNION ALL SELECT 4, 'CLASSIFY'
  UNION ALL SELECT 5, 'ARCHIVE'
)
SELECT
  t.id,
  st.step_name,
  CASE
    WHEN t.id BETWEEN 900033 AND 900036 AND st.s = 4 THEN 'FAILED'
    WHEN t.id >= 900039 AND st.s = 2 THEN 'RUNNING'
    ELSE 'SUCCESS'
  END,
  800 + MOD((t.id - 900000) * 137 + st.s * 211, 5201),
  CASE
    WHEN t.id BETWEEN 900033 AND 900036 AND st.s = 4 THEN '演示：分类置信度不足'
    ELSE NULL
  END,
  DATE_ADD(t.started_at, INTERVAL ((st.s - 1) * 15 + MOD(t.id - 900000, 11)) SECOND)
FROM seq
JOIN process_task t ON t.id = 900000 + seq.n
JOIN steps st ON st.s <= CASE
  WHEN seq.n <= 32 THEN 5
  WHEN seq.n <= 38 THEN 4
  ELSE 2
END
ORDER BY t.id, st.s;

-- 5. review_queue：10 条，前 4 条 PENDING，后 6 条 HANDLED
INSERT INTO review_queue (id, document_id, data_record_id, reason, assignee_id, status, human_payload, created_at, handled_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 10
)
SELECT
  900100 + n,
  900000 + n,
  900000 + n,
  ELT(1 + MOD(n - 1, 4), 'LOW_CONF', 'RULE_FAIL', 'CLASSIFY_UNCERTAIN', 'AGENT_FAIL'),
  101,
  CASE WHEN n <= 4 THEN 'PENDING' ELSE 'HANDLED' END,
  CASE WHEN n > 4 THEN JSON_OBJECT('note', '演示改判') ELSE NULL END,
  DATE_SUB(NOW(), INTERVAL n DAY),
  CASE WHEN n > 4 THEN DATE_ADD(DATE_SUB(NOW(), INTERVAL n DAY), INTERVAL 2 HOUR) ELSE NULL END
FROM seq;

-- 6. agent_run：24 条，1-15 SUCCESS，16-20 ESCALATED，21-24 FAILED
INSERT INTO agent_run (id, task_id, trigger_reason, plan, max_steps, used_steps, status, total_tokens, total_cost, started_at, finished_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 24
)
SELECT
  900200 + n,
  900000 + n,
  CASE WHEN n <= 16 THEN 'RECONSTRUCT' ELSE 'EXCEPTION' END,
  CAST('{}' AS JSON),
  3,
  1 + MOD(n - 1, 3),
  CASE
    WHEN n <= 15 THEN 'SUCCESS'
    WHEN n <= 20 THEN 'ESCALATED'
    ELSE 'FAILED'
  END,
  8000 + n * 850,
  ROUND(0.0500 + n * 0.0040, 4),
  DATE_SUB(NOW(), INTERVAL n HOUR),
  DATE_ADD(DATE_SUB(NOW(), INTERVAL n HOUR), INTERVAL (20 + MOD(n * 7, 71)) SECOND)
FROM seq;

-- 7. agent_step：每条 agent_run 2 步
INSERT INTO agent_step (run_id, seq, thought, tool_name, tool_args, duration_ms, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 24
),
steps(s) AS (
  SELECT 1 UNION ALL SELECT 2
)
SELECT
  r.id,
  st.s,
  '演示步骤',
  CASE WHEN st.s = 1 THEN 'search_docs' ELSE 'classify_doc' END,
  CAST('{}' AS JSON),
  300 + MOD(seq.n * 53 + st.s * 211, 1201),
  DATE_ADD(r.started_at, INTERVAL st.s * 10 SECOND)
FROM seq
JOIN agent_run r ON r.id = 900200 + seq.n
CROSS JOIN steps st
ORDER BY r.id, st.s;
-- [INSERT-END]
