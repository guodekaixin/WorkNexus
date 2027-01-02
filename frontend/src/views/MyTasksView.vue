<script setup>
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { getMyTasks } from '../api/me'
import { updateProgress, submitReceipt } from '../api/tasks'

const STATUS_LABELS = {
  TODO: '待开始',
  DOING: '进行中',
  DONE: '已完成',
  BLOCKED: '受阻',
}

const loading = ref(false)
const error = ref(null)
const notice = ref('')
const counts = ref({ todo: 0, doing: 0, done: 0, blocked: 0, overdue: 0 })
const items = ref([])
const filter = ref('ALL')
const activeAction = ref(null)
const progressInput = ref(0)
const receiptInput = ref('')
const actionError = ref(null)

const filteredItems = computed(() => {
  if (filter.value === 'ALL') return items.value
  if (filter.value === 'OVERDUE') return items.value.filter((item) => item.overdue)
  return items.value.filter((item) => item.status === filter.value)
})

const cards = computed(() => [
  { key: 'TODO', label: '待开始', value: counts.value.todo || 0 },
  { key: 'DOING', label: '进行中', value: counts.value.doing || 0 },
  { key: 'DONE', label: '已完成', value: counts.value.done || 0 },
  { key: 'OVERDUE', label: '已逾期', value: counts.value.overdue || 0, danger: true },
])

function describeError(cause) {
  return (cause && cause.message) || '请求失败，请稍后重试'
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').replace(/\.\d+$/, '')
}

async function loadTasks() {
  loading.value = true
  error.value = null
  try {
    const data = await getMyTasks()
    counts.value = (data && data.counts) || counts.value
    items.value = data && Array.isArray(data.items) ? data.items : []
  } catch (cause) {
    error.value = describeError(cause)
    items.value = []
  } finally {
    loading.value = false
  }
}

function openProgress(item) {
  activeAction.value = { id: item.assignmentId, kind: 'progress' }
  progressInput.value = Number(item.progress || 0)
  receiptInput.value = ''
  actionError.value = null
  notice.value = ''
}

function openReceipt(item) {
  activeAction.value = { id: item.assignmentId, kind: 'receipt' }
  progressInput.value = 100
  receiptInput.value = item.receiptText || ''
  actionError.value = null
  notice.value = ''
}

function closeAction() {
  activeAction.value = null
  actionError.value = null
}

async function submitAction() {
  if (!activeAction.value) return
  actionError.value = null
  try {
    if (activeAction.value.kind === 'progress') {
      await updateProgress(activeAction.value.id, { progress: Number(progressInput.value) })
      notice.value = '进度已更新。'
    } else {
      await submitReceipt(activeAction.value.id, {
        progress: 100,
        receiptText: receiptInput.value.trim(),
      })
      notice.value = '回执已提交。'
    }
    closeAction()
    await loadTasks()
  } catch (cause) {
    actionError.value = describeError(cause)
  }
}

onMounted(loadTasks)
</script>

<template>
  <div class="page-shell f6-tasks">
    <header class="page-head">
      <h1 class="page-title">我的任务</h1>
      <p class="page-subtitle">查看分派给你的任务书事项、截止时间与回执状态；逾期事项会自动提醒。</p>
    </header>

    <div class="count-grid">
      <button
        v-for="card in cards"
        :key="card.key"
        type="button"
        class="card ui-card count-card"
        :class="{ active: filter === card.key, danger: card.danger }"
        @click="filter = filter === card.key ? 'ALL' : card.key"
      >
        <span class="count-label">{{ card.label }}</span>
        <strong class="count-value">{{ card.value }}</strong>
      </button>
    </div>

    <div v-if="notice" class="f6-notice">{{ notice }}</div>
    <div v-if="error" class="state-error">{{ error }}</div>

    <section class="card ui-card list-card">
      <div class="list-head">
        <h2>任务清单</h2>
        <div class="row">
          <RouterLink to="/tasks" class="btn btn-ghost">任务书管理</RouterLink>
          <button type="button" class="btn btn-ghost" @click="loadTasks">刷新</button>
        </div>
      </div>

      <div v-if="loading" class="state-loading">加载中…</div>
      <div v-else-if="filteredItems.length === 0" class="state-empty">当前筛选下没有任务。</div>
      <div v-else class="task-list">
        <article v-for="item in filteredItems" :key="item.assignmentId" class="task-row">
          <div class="task-main">
            <div class="row task-title-row">
              <strong>{{ item.title || '未命名事项' }}</strong>
              <span class="badge" :class="{ 'badge-danger': item.overdue }">
                {{ item.overdue ? '已逾期' : STATUS_LABELS[item.status] || item.status }}
              </span>
              <span v-if="item.bookTitle" class="muted task-book">{{ item.bookTitle }}</span>
            </div>
            <p v-if="item.description" class="task-desc">{{ item.description }}</p>
            <div class="row task-meta muted">
              <span>截止：{{ formatTime(item.dueAt) }}</span>
              <span>进度：{{ item.progress || 0 }}%</span>
              <span v-if="item.receiptAt">回执：{{ formatTime(item.receiptAt) }}</span>
            </div>
            <p v-if="item.receiptText" class="task-receipt">回执说明：{{ item.receiptText }}</p>
          </div>
          <div class="row task-actions" v-if="item.status !== 'DONE'">
            <button type="button" class="btn btn-ghost" @click="openProgress(item)">更新进度</button>
            <button type="button" class="btn btn-primary" @click="openReceipt(item)">提交回执</button>
          </div>
        </article>
      </div>
    </section>

    <section v-if="activeAction" class="card ui-card action-card" role="dialog" aria-label="任务操作">
      <h2>{{ activeAction.kind === 'progress' ? '更新进度' : '提交回执' }}</h2>
      <div class="action-body">
        <label class="f6-label">
          进度（0-100）
          <input v-model.number="progressInput" class="f6-input ui-input" type="number" min="0" max="100" />
        </label>
        <label v-if="activeAction.kind === 'receipt'" class="f6-label">
          回执说明
          <textarea v-model="receiptInput" class="f6-input f6-textarea ui-textarea" rows="3" placeholder="填写完成情况或阻碍说明" />
        </label>
      </div>
      <div v-if="actionError" class="state-error">{{ actionError }}</div>
      <div class="row">
        <button type="button" class="btn btn-primary" @click="submitAction">保存</button>
        <button type="button" class="btn btn-ghost" @click="closeAction">取消</button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.f6-tasks {
  min-width: 0;
}
.count-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--space-3);
}
.count-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-4);
  text-align: left;
  cursor: pointer;
  transition:
    border-color var(--transition-base),
    background-color var(--transition-base),
    box-shadow var(--transition-base);
}
.count-card:hover {
  border-color: var(--color-border-strong);
}
.count-card:focus-visible {
  border-color: var(--color-primary);
}
.count-card.active {
  border-color: var(--color-primary);
  background: var(--color-accent-soft);
}
.count-card.danger .count-value {
  color: var(--color-danger);
}
.count-label {
  color: var(--color-text-muted);
  font-size: 12px;
}
.count-value {
  font-size: 24px;
  line-height: 1.1;
}
.list-card,
.action-card {
  padding: var(--space-4);
}
.list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-3);
}
.list-head h2,
.action-card h2 {
  margin: 0;
  font-size: 15px;
}
.task-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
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
  flex: 1 1 280px;
  min-width: 0;
}
.task-title-row {
  flex-wrap: wrap;
}
.task-book,
.task-meta {
  font-size: 12px;
}
.task-desc,
.task-receipt {
  margin: 6px 0 0;
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.5;
}
.task-actions {
  flex-shrink: 0;
}
.badge-danger {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}
.f6-notice {
  padding: var(--space-3);
  border: 1px solid color-mix(in srgb, var(--color-success) 30%, transparent);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--color-success) 8%, transparent);
  color: var(--color-success);
  font-size: 13px;
}
.action-body {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  margin: var(--space-3) 0;
}
.f6-label {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
.f6-input {
  min-height: 36px;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  font-size: 13px;
  font-family: inherit;
}
.f6-textarea {
  resize: vertical;
}
@media (max-width: 720px) {
  .count-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
