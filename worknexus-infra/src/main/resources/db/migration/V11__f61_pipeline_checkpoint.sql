-- F6.1: 流水线断点续跑检查点（每个 FULL_PIPELINE 任务一行，保存各阶段中间产物快照）
CREATE TABLE pipeline_checkpoint (
  task_id BIGINT NOT NULL PRIMARY KEY COMMENT '引用 process_task.id',
  payload_json TEXT NOT NULL COMMENT 'PipelineCheckpoint JSON 快照',
  updated_at DATETIME NOT NULL
);
