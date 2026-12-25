<script setup>
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { listPipelineTasks, resumePipeline } from '../api/pipeline'
import ReviewPanel from '../components/ReviewPanel.vue'

const route = useRoute()
const activeTab = ref(route.query.tab === 'reviews' ? 'reviews' : 'tasks')

const STEPS = ['PARSE', 'RECONSTRUCT', 'VALIDATE', 'CLASSIFY', 'ARCHIVE']
const TERMINAL_STATUSES = ['DONE', 'FAILED', 'MANUAL_REVIEW']

const loading = ref(false)
const error = ref(null)
const notice = ref('')
const tasks = ref([])
const resumingId = ref('')

function describeError(cause) {
  return (cause && cause.message) || '请求失败，请稍后重试'
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').replace(/\.\d+$/, '')
}

function isTerminal(status) {
  return TERMINAL_STATUSES.includes(String(status || '').toUpperCase())
}

function statusClass(status) {
  switch (String(status || '').toUpperCase()) {
    case 'DONE':
      return 'badge-success'
    case 'FAILED':
      return 'badge-danger'
    case 'MANUAL_REVIEW':
      return 'badge-warning'
    case 'RUNNING':
    case 'IN_PROGRESS':
      return 'badge-info'
    default:
      return ''
  }
}

function completedSet(task) {
  return new Set(Array.isArray(task && task.completedSteps) ? task.completedSteps : [])
}

async function loadTasks() {
  loading.value = true
  error.value = null
  try {
    const data = await listPipelineTasks()
    tasks.value = Array.isArray(data && data.items) ? data.items : []
  } catch (cause) {
    error.value = describeError(cause)
    tasks.value = []
  } finally {
    loading.value = false
  }
}

async function handleResume(task) {
  if (!task || !task.taskId || isTerminal(task.status)) return
  resumingId.value = task.taskId
  error.value = null
  notice.value = ''
  try {
    const result = await resumePipeline(task.taskId)
    const steps = Array.isArray(result && result.completedSteps) ? result.completedSteps.length : 0
    notice.value = `任务 ${task.taskId} 已从断点继续，当前状态 ${(result && result.status) || '-'}，已完成 ${steps} 步。`
    await loadTasks()
  } catch (cause) {
    error.value = describeError(cause)
  } finally {
    resumingId.value = ''
  }
}

onMounted(loadTasks)
</script>

<template>
  <div class="page-shell f61-pipeline">
    <header class="page-head">
      <h1 class="page-title">流水线</h1>
      <p class="page-subtitle">查看处理任务进度与断点续跑，处理人工复核改判与 Agent 建议采纳。</p>
    </header>

    <div class="tabs" role="tablist">
      <button
        type="button"
        class="tab-btn"
        :class="{ active: activeTab === 'tasks' }"
        @click="activeTab = 'tasks'"
      >
        处理任务
      </button>
      <button
        type="button"
        class="tab-btn"
        :class="{ active: activeTab === 'reviews' }"
        @click="activeTab = 'reviews'"
      >
        人工复核
      </button>
    </div>

    <section v-if="activeTab === 'tasks'" class="card list-card">
      <div class="list-head">
        <h2>处理任务</h2>
        <button type="button" class="btn btn-ghost" :disabled="loading" @click="loadTasks">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>

      <div v-if="error" class="state-error" role="alert">{{ error }}</div>
      <div v-if="notice" class="f61-notice" role="status">{{ notice }}</div>

      <div v-if="loading" class="state-loading">加载中…</div>
      <div v-else-if="tasks.length === 0" class="state-empty">暂无流水线任务。</div>
      <div v-else class="task-list">
        <article v-for="task in tasks" :key="task.taskId" class="task-row">
          <div class="task-main">
            <div class="row task-title-row">
              <span class="mono task-id">{{ task.taskId }}</span>
              <span class="badge" :class="statusClass(task.status)">{{ task.status || '-' }}</span>
            </div>
            <div class="row task-meta muted">
              <span>文档：{{ task.documentId ?? '-' }}</span>
              <span>数据记录：{{ task.dataRecordId ?? '-' }}</span>
            </div>
            <div class="step-chips" aria-label="已完成步骤">
              <span
                v-for="step in STEPS"
                :key="step"
                class="chip step-chip"
                :class="{ 'step-chip--done': completedSet(task).has(step) }"
              >
                {{ step }}
              </span>
            </div>
            <div class="row task-meta muted">
              <span>开始：{{ formatTime(task.startedAt) }}</span>
              <span>结束：{{ formatTime(task.finishedAt) }}</span>
            </div>
          </div>
          <div class="task-actions">
            <button
              v-if="isTerminal(task.status)"
              type="button"
              class="btn btn-ghost"
              disabled
            >
              终态
            </button>
            <button
              v-else
              type="button"
              class="btn btn-primary"
              :disabled="resumingId === task.taskId"
              @click="handleResume(task)"
            >
              {{ resumingId === task.taskId ? '续跑中…' : '从断点继续' }}
            </button>
          </div>
        </article>
      </div>
    </section>

    <ReviewPanel v-if="activeTab === 'reviews'" />
  </div>
</template>

<style scoped>
.f61-pipeline {
  min-width: 0;
}
.tabs {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-bottom: var(--space-4);
}
.tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 34px;
  padding: 0 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}
.tab-btn.active {
  border-color: var(--color-primary);
  background: var(--color-accent-soft);
  color: var(--color-primary);
}
.list-card {
  padding: var(--space-4);
}
.list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-3);
}
.list-head h2 {
  margin: 0;
  font-size: 15px;
}
.f61-notice {
  margin-bottom: var(--space-3);
  padding: var(--space-3);
  border: 1px solid color-mix(in srgb, var(--color-success) 30%, transparent);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--color-success) 8%, transparent);
  color: var(--color-success);
  font-size: 13px;
}
.task-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  margin-top: var(--space-3);
}
.task-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
}
.task-main {
  flex: 1 1 320px;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.task-title-row {
  flex-wrap: wrap;
}
.task-id {
  font-size: 13px;
  font-weight: 600;
  overflow-wrap: anywhere;
}
.task-meta {
  flex-wrap: wrap;
  font-size: 12px;
}
.step-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.step-chip {
  opacity: 0.65;
}
.step-chip--done {
  opacity: 1;
  border-color: color-mix(in srgb, var(--color-success) 40%, transparent);
  background: color-mix(in srgb, var(--color-success) 10%, transparent);
  color: var(--color-success);
}
.task-actions {
  flex-shrink: 0;
}
.badge-success {
  background: color-mix(in srgb, var(--color-success) 12%, transparent);
  color: var(--color-success);
}
.badge-danger {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}
.badge-warning {
  background: color-mix(in srgb, var(--color-warning) 12%, transparent);
  color: var(--color-warning);
}
.badge-info {
  background: var(--color-accent-soft);
  color: var(--color-primary);
}
</style>
