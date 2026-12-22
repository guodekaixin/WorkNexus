package com.worknexus.domain.state;

/**
 * 轻量任务对象，仅承载状态机测试所需字段（对应 process_task 表核心列）。
 */
public class ProcessTask {

    private Long id;
    private PipelineCode pipelineCode;
    private TaskStatus status;

    public ProcessTask() {
    }

    public ProcessTask(Long id, PipelineCode pipelineCode, TaskStatus status) {
        this.id = id;
        this.pipelineCode = pipelineCode;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public PipelineCode getPipelineCode() {
        return pipelineCode;
    }

    public void setPipelineCode(PipelineCode pipelineCode) {
        this.pipelineCode = pipelineCode;
    }

    public TaskStatus getStatus() {
        return status;
    }

    public void setStatus(TaskStatus status) {
        this.status = status;
    }
}
