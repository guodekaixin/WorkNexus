<script setup>
import { computed, onMounted, ref } from 'vue'
import { getNotifications, markAllRead, markRead } from '../api/notifications'

const TYPE_LABELS = {
  MENTION: '提及',
  PIPELINE_RECONSTRUCTED: '重构完成',
  DOC_CLASSIFIED: '分类完成',
  REVIEW_CORRECTED: '复核改判',
}
const UNREAD_CHANGED_EVENT = 'worknexus:unread-changed'

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function isAuthError(cause) {
  return Boolean(cause && cause.status === 401)
}

function typeText(type) {
  return TYPE_LABELS[type] || type || '-'
}

function formatTime(value) {
  if (value === null || value === undefined || value === '') return '-'
  const text = String(value).replace('T', ' ')
  const match = text.match(/^(\d{4})-(\d{2})-(\d{2})[ ](\d{2}):(\d{2})/)
  if (match) return `${match[2]}-${match[3]} ${match[4]}:${match[5]}`
  return text.replace(/\.\d+$/, '')
}

const filter = ref('all')
const items = ref([])
const unreadCount = ref(0)
const loading = ref(false)
const error = ref(null)
const actionError = ref(null)
const busyIds = ref(new Set())
const markingAll = ref(false)
const isUnreadFilter = computed(() => filter.value === 'unread')

function emitUnreadChange() {
  if (typeof window === 'undefined' || typeof window.dispatchEvent !== 'function') return
  window.dispatchEvent(
    new CustomEvent(UNREAD_CHANGED_EVENT, { detail: { unreadCount: unreadCount.value } }),
  )
}

function applyUnreadCount(value) {
  const num = Number(value)
  unreadCount.value = Number.isFinite(num) && num > 0 ? Math.floor(num) : 0
  emitUnreadChange()
}

async function loadList() {
  loading.value = true
  error.value = null
  try {
    const data = await getNotifications({
      unreadOnly: isUnreadFilter.value,
      page: 1,
      size: 20,
    })
    items.value = data && Array.isArray(data.items) ? data.items : []
    if (data && data.unreadCount !== undefined && data.unreadCount !== null) {
      applyUnreadCount(data.unreadCount)
    }
  } catch (cause) {
    items.value = []
    if (isAuthError(cause)) {
      applyUnreadCount(0)
    } else {
      error.value = describeError(cause)
    }
  } finally {
    loading.value = false
  }
}

function switchFilter(next) {
  if (filter.value === next) return
  filter.value = next
  actionError.value = null
  loadList()
}

function isBusy(id) {
  return busyIds.value.has(id)
}

function setBusy(id, busy) {
  const next = new Set(busyIds.value)
  if (busy) next.add(id)
  else next.delete(id)
  busyIds.value = next
}

async function handleRead(item) {
  if (!item || item.read || isBusy(item.id)) return
  actionError.value = null
  setBusy(item.id, true)
  try {
    const result = await markRead(item.id)
    item.read = result && result.read !== undefined ? Boolean(result.read) : true
    if (result && result.unreadCount !== undefined && result.unreadCount !== null) {
      applyUnreadCount(result.unreadCount)
    } else {
      applyUnreadCount(Math.max(0, unreadCount.value - 1))
    }
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    setBusy(item.id, false)
  }
}

async function handleMarkAllRead() {
  if (markingAll.value || unreadCount.value <= 0) return
  actionError.value = null
  markingAll.value = true
  try {
    const result = await markAllRead()
    applyUnreadCount(result && result.unreadCount !== undefined ? result.unreadCount : 0)
    items.value = items.value.map((item) => ({ ...item, read: true }))
    await loadList()
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    markingAll.value = false
  }
}

onMounted(loadList)
</script>

<template>
  <section class="inbox-view">
    <header class="inbox-header">
      <div class="inbox-title-row">
        <h1 class="page-title">通知</h1>
        <span class="unread-badge">未读 {{ unreadCount }}</span>
      </div>
      <p class="page-subtitle">提及、重构、分类与复核动态都会汇总到这里</p>
    </header>

    <section class="card inbox-card" aria-label="通知列表">
      <div class="inbox-toolbar">
        <div class="filter-tabs" role="group" aria-label="通知筛选">
          <button
            type="button"
            class="tab-btn"
            :class="{ 'is-active': filter === 'all' }"
            :aria-pressed="filter === 'all'"
            @click="switchFilter('all')"
          >
            全部
          </button>
          <button
            type="button"
            class="tab-btn"
            :class="{ 'is-active': filter === 'unread' }"
            :aria-pressed="filter === 'unread'"
            @click="switchFilter('unread')"
          >
            未读
          </button>
        </div>
        <button
          type="button"
          class="btn btn-small"
          :disabled="unreadCount <= 0 || markingAll"
          @click="handleMarkAllRead"
        >
          {{ markingAll ? '处理中...' : '全部标为已读' }}
        </button>
      </div>

      <div v-if="error" class="error-banner state-error" role="alert">
        <span v-if="error.code" class="error-code font-mono">{{ error.code }}</span>
        <span>{{ error.message }}</span>
      </div>
      <div v-if="actionError" class="error-banner state-error" role="alert">
        <span v-if="actionError.code" class="error-code font-mono">{{ actionError.code }}</span>
        <span>{{ actionError.message }}</span>
      </div>

      <p v-if="loading" class="empty-hint loading-hint state-loading">加载中...</p>
      <template v-else>
        <p v-if="!items.length" class="empty-hint empty-text state-empty">
          {{ isUnreadFilter ? '没有未读通知' : '暂无通知' }}
        </p>
        <ul v-else class="inbox-list">
          <li v-for="item in items" :key="item.id">
            <button
              type="button"
              class="inbox-row"
              :class="{ 'is-unread': !item.read }"
              :disabled="item.read || isBusy(item.id)"
              @click="handleRead(item)"
            >
              <span v-if="!item.read" class="unread-dot" aria-hidden="true"></span>
              <span v-else class="read-dot" aria-hidden="true"></span>
              <span class="inbox-row-main">
                <span class="inbox-row-top">
                  <span class="type-tag">{{ typeText(item.type) }}</span>
                  <span class="inbox-item-title">{{ item.title }}</span>
                </span>
                <span class="inbox-item-time font-mono">{{ formatTime(item.createdAt) }}</span>
              </span>
            </button>
          </li>
        </ul>
      </template>
    </section>
  </section>
</template>

<style scoped>
.inbox-view {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.inbox-header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.inbox-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.page-title {
  color: var(--color-text);
  font-size: 22px;
  font-weight: 700;
}

.page-subtitle,
.empty-hint {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.unread-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}

.inbox-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
  min-width: 0;
}

.inbox-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.filter-tabs {
  display: inline-flex;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  overflow: hidden;
}

.tab-btn {
  min-height: 32px;
  padding: 0 12px;
  border: 0;
  background: var(--color-card);
  color: var(--color-text-secondary);
  font-size: 13px;
  transition:
    background-color var(--transition-base),
    color var(--transition-base);
}

.tab-btn + .tab-btn {
  border-left: 1px solid var(--color-border);
}

.tab-btn:hover {
  background: #f1f5f9;
}

.tab-btn.is-active {
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.btn-small {
  min-height: 32px;
  padding: 0 12px;
  font-size: 12px;
}

.btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.loading-hint,
.empty-text {
  padding: 20px 16px;
  text-align: center;
}

.inbox-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.inbox-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  text-align: left;
  transition:
    background-color var(--transition-base),
    border-color var(--transition-base);
}

.inbox-row:hover {
  border-color: var(--color-border-strong);
  background: var(--color-background);
}

.inbox-row:disabled {
  opacity: 1;
  cursor: default;
}

.inbox-row.is-unread {
  border-color: rgba(59, 130, 246, 0.35);
  background: #f8fbff;
}

.unread-dot {
  flex-shrink: 0;
  width: 8px;
  height: 8px;
  margin-top: 6px;
  border-radius: 50%;
  background: var(--color-primary);
}

.read-dot {
  flex-shrink: 0;
  width: 8px;
  height: 8px;
  margin-top: 6px;
}

.inbox-row-main {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1;
  min-width: 0;
}

.inbox-row-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  min-width: 0;
}

.type-tag {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
  white-space: nowrap;
}

.inbox-item-title {
  min-width: 0;
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.inbox-item-time {
  color: var(--color-text-muted);
  font-size: 11px;
}

.error-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
  padding: 10px 12px;
  border: 1px solid rgba(220, 38, 38, 0.28);
  border-radius: var(--radius-md);
  background: var(--color-danger-soft);
  color: var(--color-danger);
  font-size: 13px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.error-banner span {
  min-width: 0;
  overflow-wrap: anywhere;
}

.error-code {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(220, 38, 38, 0.14);
  font-size: 12px;
  font-weight: 600;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 639px) {
  .inbox-card {
    padding: 16px;
  }
}
</style>
