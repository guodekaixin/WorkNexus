<script setup>
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { get } from '../api/client'
import { getNotifications } from '../api/notifications'
import { nlQuery } from '../api/query'
import { getPendingResults } from '../api/assistant'
import { authStore } from '../stores/auth'

const router = useRouter()

const loading = ref(true)
const error = ref(null)
const metrics = ref(null)
const auditLogs = ref([])

const NOTIFICATION_TYPE_LABELS = {
  MENTION: '提及',
  PIPELINE_RECONSTRUCTED: '重构完成',
  DOC_CLASSIFIED: '分类完成',
  REVIEW_CORRECTED: '复核改判',
}

function notificationTypeText(type) {
  return NOTIFICATION_TYPE_LABELS[type] || type || '-'
}

function formatNotificationTime(value) {
  if (value === null || value === undefined || value === '') return '-'
  const text = String(value).replace('T', ' ')
  const match = text.match(/^(\d{4})-(\d{2})-(\d{2})[ ](\d{2}):(\d{2})/)
  if (match) return `${match[2]}-${match[3]} ${match[4]}:${match[5]}`
  return text.replace(/\.\d+$/, '')
}

const assistantInput = ref('')

function handleAssistantSend() {
  const q = assistantInput.value.trim()
  if (!q) return
  router.push({ path: '/assistant-hub', query: { q } })
}

const PENDING_STATUS_LABELS = {
  PENDING_CONFIRM: '待确认',
  CONFIRMED: '已采纳',
  REVISED: '已改判',
  REJECTED: '已驳回',
  FAILED: '处理失败',
}
const PENDING_STATUS_CLASSES = {
  PENDING_CONFIRM: 'pending-status--pending',
  CONFIRMED: 'pending-status--confirmed',
  REVISED: 'pending-status--revised',
  REJECTED: 'pending-status--rejected',
  FAILED: 'pending-status--failed',
}

function pendingStatusText(status) {
  return PENDING_STATUS_LABELS[status] || status || '-'
}

function pendingStatusClass(status) {
  return PENDING_STATUS_CLASSES[status] || 'pending-status--rejected'
}

function truncateSummary(summary) {
  if (summary === null || summary === undefined) return ''
  const text = String(summary).trim()
  return text.length > 60 ? `${text.slice(0, 60)}...` : text
}

const pendingItems = ref([])
const pendingLoading = ref(false)

async function loadPending() {
  pendingLoading.value = true
  try {
    const data = await getPendingResults()
    pendingItems.value = Array.isArray(data) ? data.slice(0, 3) : []
  } catch {
    pendingItems.value = []
  } finally {
    pendingLoading.value = false
  }
}

const relatedLoading = ref(false)
const relatedItems = ref([])
const relatedUnreadCount = ref(0)

async function loadRelated() {
  relatedLoading.value = true
  try {
    const data = await getNotifications({ unreadOnly: true, page: 1, size: 3 })
    const items = data && Array.isArray(data.items) ? data.items : []
    relatedItems.value = items.slice(0, 3)
    const count = Number(data && data.unreadCount)
    relatedUnreadCount.value = Number.isFinite(count) && count > 0 ? Math.floor(count) : 0
  } catch {
    relatedItems.value = []
    relatedUnreadCount.value = 0
  } finally {
    relatedLoading.value = false
  }
}

const nlQuestion = ref('')
const nlBusy = ref(false)
const nlError = ref(null)
const nlResult = ref(null)

const NL_COLUMN_LABELS = {
  label: '分组',
  value: '数值',
}

function nlColumnLabel(column) {
  return NL_COLUMN_LABELS[column] || column
}

async function handleNlQuery() {
  const question = nlQuestion.value.trim()
  if (!question) {
    nlError.value = '请输入要查询的问题'
    nlResult.value = null
    return
  }
  nlBusy.value = true
  nlError.value = null
  try {
    nlResult.value = await nlQuery(question)
  } catch (cause) {
    nlError.value = (cause && cause.message) || '查询失败，请稍后重试'
    nlResult.value = null
  } finally {
    nlBusy.value = false
  }
}

const quickLinks = [
  { to: '/pipeline', title: '流水线', desc: '查看处理任务进度，中断后从断点继续' },
  { to: '/assistant-hub', title: '智能体助手', desc: '提问、上传文件，提交文本生成待确认结果' },
  { to: '/library', title: '我的资料', desc: '查看可访问文档、共享与下发，发起导出申请' },
  { to: '/tasks', title: '任务书', desc: '发布任务书并跟踪进度回执' },
]

const PERCENT_KEYS = new Set(['successRate', 'reviewRate', 'agentClosureRate'])

function formatCount(raw) {
  if (raw === null || raw === undefined || raw === '') return '—'
  const value = Number(raw)
  if (!Number.isFinite(value)) return String(raw)
  return value.toLocaleString('en-US')
}

function formatCost(raw) {
  if (raw === null || raw === undefined || raw === '') return '—'
  const value = Number(raw)
  if (!Number.isFinite(value)) return String(raw)
  const abs = Math.abs(value)
  const digits = abs > 0 && abs < 1 ? 4 : 2
  return value.toFixed(digits)
}

function formatDuration(raw) {
  if (raw === null || raw === undefined || raw === '') return '—'
  const value = Number(raw)
  if (!Number.isFinite(value)) return String(raw)
  return `${formatCount(value)} ms`
}

/**
 * Backend ratios are 0-1; some deployments may report percentages directly.
 * Values within [0, 1] are treated as ratios, others as already-percent.
 */
function formatPercent(raw) {
  if (raw === null || raw === undefined || raw === '' || Number.isNaN(Number(raw))) {
    return { text: '—', title: `原始值: ${raw === null || raw === undefined ? '无' : raw}` }
  }
  const value = Number(raw)
  if (!Number.isFinite(value)) {
    return { text: String(raw), title: `原始值: ${raw}` }
  }
  const isRatio = value >= 0 && value <= 1
  const percent = isRatio ? value * 100 : value
  return {
    text: `${Number(percent.toFixed(2))}%`,
    title: `原始值: ${raw}（${isRatio ? '0-1 比例' : '百分比'}）`,
  }
}

const kpiDefs = [
  { key: 'totalTasks', label: '任务总数', format: formatCount, sub: '已登记的处理任务' },
  { key: 'successRate', label: '任务成功率', format: null, sub: '已完成任务 / 任务总数' },
  { key: 'reviewCount', label: '复核任务数', format: formatCount, sub: '进入人工复核队列' },
  { key: 'reviewRate', label: '复核率', format: null, sub: '复核任务 / 任务总数' },
  { key: 'agentRunCount', label: 'Agent 运行次数', format: formatCount, sub: '累计 Agent 执行' },
  { key: 'agentSuccessCount', label: 'Agent 成功次数', format: formatCount, sub: '状态为成功' },
  { key: 'agentClosureRate', label: 'Agent 闭环率', format: null, sub: '成功运行 / 运行总数' },
  { key: 'totalTokens', label: 'Token 总消耗', format: formatCount, sub: 'Agent 运行累计' },
  { key: 'totalCost', label: '累计成本', format: formatCost, sub: 'Agent 运行成本合计' },
  { key: 'p95DurationMs', label: 'P95 处理耗时', format: formatDuration, sub: '任务耗时第 95 百分位' },
]

const kpiCards = computed(() => {
  const data = metrics.value || {}
  return kpiDefs.map((def) => {
    const raw = data[def.key]
    if (PERCENT_KEYS.has(def.key)) {
      const info = formatPercent(raw)
      return {
        key: def.key,
        label: def.label,
        sub: def.sub,
        display: info.text,
        title: info.title,
      }
    }
    const missing = raw === null || raw === undefined || raw === ''
    return {
      key: def.key,
      label: def.label,
      sub: def.sub,
      display: def.format(raw),
      title: `原始值: ${missing ? '无' : raw}`,
    }
  })
})

const isEmpty = computed(() => {
  if (!metrics.value || typeof metrics.value !== 'object') return true
  return Object.keys(metrics.value).length === 0
})

function badgeClass(action) {
  const value = String(action || '').toUpperCase()
  if (/(DENIED|REJECT|FAIL|DELETE|REVOKE|ERROR)/.test(value)) return 'badge--danger'
  if (/(CROSS_SCOPE|EXPIRE|WARN|DISABLE)/.test(value)) return 'badge--warning'
  if (/(SUCCESS|CREATE|APPROVE|DONE|COMPLETE|UPLOAD|LOGIN)/.test(value)) return 'badge--success'
  return 'badge--neutral'
}

const AUDIT_ACTION_LABELS = {
  ACL_EXPIRE: '回收过期授权',
  APPROVAL_DECIDE: '审批处理',
  CLASSIFY: '文档分类',
  CLASSIFY_UNCERTAIN: '分类待确认',
  CROSS_SCOPE_READ: '跨范围查看',
  DATA_EXPORT: '数据导出',
  DISTRIBUTE: '下发文档',
  DISTRIBUTE_DIRECTION_DENIED: '下发方向被拒绝',
  DOCUMENT_VIEW: '查看文档',
  FILE_UPLOAD: '上传文件',
  LOGIN: '登录',
  LOGIN_FAILED: '登录失败',
  SHARE_GRANT: '授予只读权限',
  TASK_PUBLISHED: '发布任务书',
  TOP_ADMIN_CREATED: '创建顶级管理员',
  TOP_DECIDE_APPROVAL: '审批处理',
  TOP_DISTRIBUTED_ACCOUNT: '分发账号',
  TOP_TOGGLE_USER_STATUS: '启停账号',
}

const AUDIT_TARGET_LABELS = {
  ACL: '授权',
  APPROVAL: '审批单',
  DEPT: '部门',
  DISTRIBUTION: '下发记录',
  DOCUMENT: '文档',
  EXPORT: '导出申请',
  FILE: '文件',
  POSITION: '岗位',
  REVIEW: '复核单',
  ROLE: '角色',
  TASK: '任务',
  USER: '用户',
}

function actionText(action) {
  if (action === null || action === undefined || action === '') return '未知操作'
  return AUDIT_ACTION_LABELS[action] || String(action)
}

function formatTarget(log) {
  if (!log) return '—'
  const rawType = log.targetType || ''
  const type = AUDIT_TARGET_LABELS[rawType] || rawType || ''
  const hasId = log.targetId !== undefined && log.targetId !== null
  if (!type && !hasId) return '—'
  if (!hasId) return type
  return type ? `${type} #${log.targetId}` : `#${log.targetId}`
}

function numericMetric(raw) {
  if (raw === null || raw === undefined || raw === '') return null
  const value = Number(raw)
  return Number.isFinite(value) ? value : null
}

const successPercent = computed(() => {
  const raw = metrics.value && metrics.value.successRate
  if (raw === null || raw === undefined || raw === '' || Number.isNaN(Number(raw))) return null
  const value = Number(raw)
  if (!Number.isFinite(value) || value < 0) return null
  const percent = value >= 0 && value <= 1 ? value * 100 : value
  return Math.min(100, Math.max(0, percent))
})

const successPercentText = computed(() => {
  if (successPercent.value === null) return '—'
  return `${Number(successPercent.value.toFixed(2))}%`
})

const ringBackground = computed(() => {
  if (successPercent.value === null) {
    return 'conic-gradient(var(--color-surface-muted) 0% 100%)'
  }
  const pct = Number(successPercent.value.toFixed(2))
  return `conic-gradient(var(--color-success) 0 ${pct}%, var(--color-surface-muted) ${pct}% 100%)`
})

const reviewCountValue = computed(() => {
  const raw = numericMetric((metrics.value || {}).reviewCount)
  return raw === null ? null : Math.max(0, Math.round(raw))
})

const statusSegments = computed(() => {
  const data = metrics.value || {}
  const total = numericMetric(data.totalTasks)
  if (total === null || total <= 0) return []
  const percent = successPercent.value
  const segments = []
  let used = 0
  if (percent !== null) {
    const done = Math.min(total, Math.max(0, Math.round((total * percent) / 100)))
    if (done > 0) {
      segments.push({
        key: 'done',
        label: '已完成',
        value: done,
        percent: (done / total) * 100,
        color: 'var(--color-success)',
      })
    }
    used += done
  }
  const rest = Math.max(0, total - used)
  if (rest > 0) {
    const label = percent !== null ? '未完成' : '全部任务'
    segments.push({
      key: 'open',
      label,
      value: rest,
      percent: (rest / total) * 100,
      color: 'var(--color-accent)',
    })
  }
  return segments
})


function shortTrace(traceId) {
  if (!traceId) return '—'
  const text = String(traceId)
  if (text.length <= 14) return text
  return `${text.slice(0, 8)}...${text.slice(-4)}`
}

async function loadDashboard() {
  loading.value = true
  error.value = null
  try {
    const [metricsData, logs] = await Promise.all([
      get('/metrics/efficiency'),
      get('/audit-logs', { limit: 5 }),
    ])
    metrics.value = metricsData && typeof metricsData === 'object' ? metricsData : {}
    auditLogs.value = Array.isArray(logs) ? logs.slice(0, 5) : []
  } catch (cause) {
    error.value = {
      code: cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : '',
      message: (cause && cause.message) || '加载看板数据失败，请稍后重试',
    }
    metrics.value = null
    auditLogs.value = []
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadDashboard()
  loadRelated()
  loadPending()
})
</script>

<template>
  <section class="dashboard-view">
    <header class="dashboard-header">
      <h1 class="dashboard-title">总览</h1>
      <p class="dashboard-subtitle">提效看板与最近审计动态</p>
    </header>

    <section class="card assistant-card" aria-labelledby="assistant-title">
      <div class="assistant-head">
        <h2 id="assistant-title" class="section-title">智能体助手</h2>
        <p class="assistant-desc">把难处理的文档或数据交给助手：整理、分类并给出可确认的结果</p>
      </div>
      <div class="assistant-row">
        <input
          v-model="assistantInput"
          class="assistant-input"
          type="text"
          placeholder="例如：帮我整理这份周报里的待办事项"
          aria-label="智能体助手输入"
          @keydown.enter.prevent="handleAssistantSend"
        />
        <button
          type="button"
          class="btn btn-primary"
          :disabled="!assistantInput.trim()"
          @click="handleAssistantSend"
        >
          发送
        </button>
      </div>
    </section>
    <RouterLink to="/assistant-hub" class="assistant-link">
      去助手页处理文件
    </RouterLink>

    <div v-if="loading" class="state-panel card" role="status" aria-live="polite">
      <span class="spinner" aria-hidden="true"></span>
      <p class="state-title">正在加载看板数据...</p>
    </div>

    <div v-else-if="error" class="state-panel state-panel--error card" role="alert">
      <p class="state-title">看板数据加载失败</p>
      <p class="state-text">
        <span v-if="error.code" class="state-code font-mono">{{ error.code }}</span>
        {{ error.message }}
      </p>
      <button type="button" class="btn btn-primary retry-button" :disabled="loading" @click="loadDashboard">
        重试
      </button>
    </div>

    <div v-else-if="isEmpty" class="state-panel card">
      <p class="state-title">暂无看板数据</p>
      <p class="state-text">当前还没有可统计的任务或 Agent 运行记录。</p>
      <button type="button" class="btn retry-button" @click="loadDashboard">刷新</button>
    </div>

    <template v-else>
      <section class="kpi-section" aria-label="提效指标">
        <div class="kpi-grid">
          <article v-for="item in kpiCards" :key="item.key" class="card ui-card kpi-card">
            <p class="kpi-label">{{ item.label }}</p>
            <p class="kpi-value font-mono" :title="item.title">{{ item.display }}</p>
            <p class="kpi-sub">{{ item.sub }}</p>
          </article>
        </div>

        <div class="viz-grid">
          <article class="card ui-card viz-card" aria-labelledby="status-dist-title">
            <header class="viz-head">
              <h3 id="status-dist-title" class="viz-title">任务状态分布</h3>
              <p class="viz-desc">根据任务总数、复核任务数与任务成功率推算的近似分布</p>
            </header>
            <template v-if="statusSegments.length">
              <div
                class="dist-bar"
                role="img"
                :aria-label="statusSegments.map((seg) => `${seg.label} ${seg.value}`).join('，')"
              >
                <span
                  v-for="seg in statusSegments"
                  :key="seg.key"
                  class="dist-seg"
                  :style="{ width: `${seg.percent}%`, background: seg.color }"
                ></span>
              </div>
              <ul class="dist-legend">
                <li v-for="seg in statusSegments" :key="seg.key" class="dist-legend-item">
                  <span class="legend-dot" :style="{ background: seg.color }"></span>
                  <span class="legend-label">{{ seg.label }}</span>
                  <span class="legend-value font-mono">{{ seg.value }}</span>
                </li>
              </ul>
              <p v-if="reviewCountValue !== null" class="viz-desc">待复核任务：{{ reviewCountValue }} 项（单独统计，不占分布条）</p>
            </template>
            <p v-else class="viz-empty">暂无可统计的任务数据</p>
          </article>

          <article class="card ui-card viz-card ring-card" aria-labelledby="success-ring-title">
            <header class="viz-head">
              <h3 id="success-ring-title" class="viz-title">任务成功率</h3>
              <p class="viz-desc">已完成任务占任务总数的比例</p>
            </header>
            <div class="ring-wrap">
              <div
                class="ring"
                :style="{ background: ringBackground }"
                role="img"
                :aria-label="`任务成功率 ${successPercentText}`"
              >
                <div class="ring-inner">
                  <span class="ring-value font-mono">{{ successPercentText }}</span>
                </div>
              </div>
            </div>
          </article>
        </div>
      </section>
    </template>

    <section class="related-section card ui-card" aria-labelledby="related-title">
      <header class="section-head">
        <div class="related-head-text">
          <h2 id="related-title" class="section-title">与我有关</h2>
          <span class="related-unread">未读 {{ relatedUnreadCount }}</span>
        </div>
        <RouterLink to="/inbox" class="section-link">查看全部</RouterLink>
      </header>

      <p v-if="relatedLoading && pendingLoading" class="related-empty state-loading">加载中...</p>
      <template v-else>
        <div v-if="pendingItems.length" class="pending-block">
          <p class="pending-heading">待确认的助手结果</p>
          <ul class="related-list">
            <li v-for="item in pendingItems" :key="item.resultId">
              <RouterLink to="/assistant-hub" class="related-item">
                <span class="related-item-top">
                  <span class="badge pending-status" :class="pendingStatusClass(item.status)">
                    {{ pendingStatusText(item.status) }}
                  </span>
                  <span class="related-title">{{ item.fileName || '未命名文件' }}</span>
                  <span class="pending-summary">{{ truncateSummary(item.summary) || '-' }}</span>
                </span>
              </RouterLink>
            </li>
          </ul>
        </div>

        <ul v-if="relatedItems.length" class="related-list">
          <li v-for="item in relatedItems" :key="item.id">
            <RouterLink to="/inbox" class="related-item">
              <span class="related-item-top">
                <span class="status-badge badge--neutral related-type">
                  {{ notificationTypeText(item.type) }}
                </span>
                <span class="related-title">{{ item.title }}</span>
              </span>
              <span class="related-time font-mono">{{ formatNotificationTime(item.createdAt) }}</span>
            </RouterLink>
          </li>
        </ul>

        <p
          v-if="!relatedLoading && !pendingLoading && !relatedItems.length && !pendingItems.length"
          class="related-empty state-empty"
        >
          暂无未读提醒，去处理几份文件吧
        </p>
      </template>
    </section>

    <section class="card ui-card nl-card" aria-labelledby="nl-query-title">
      <header class="nl-head">
        <h2 id="nl-query-title" class="section-title">一句话查数</h2>
        <p class="nl-desc">用一句中文查询文档与任务统计，结果自动按你的数据范围过滤</p>
      </header>
      <div class="nl-row">
        <input
          id="nl-query-input"
          v-model="nlQuestion"
          class="nl-input"
          type="text"
          placeholder="例如：本月报销单总金额 / 各类型文档数量 / 未完成任务数"
          aria-label="一句话查数输入"
          @keydown.enter.prevent="handleNlQuery"
        />
        <button
          type="button"
          class="btn btn-primary"
          :disabled="nlBusy"
          @click="handleNlQuery"
        >
          {{ nlBusy ? '查询中...' : '查询' }}
        </button>
      </div>

      <div v-if="nlError" class="error-banner" role="alert">{{ nlError }}</div>

      <template v-if="nlResult">
        <div v-if="nlResult.rows && nlResult.rows.length" class="table-scroll">
          <table class="audit-table">
            <thead>
              <tr>
                <th v-for="column in nlResult.columns || []" :key="column" scope="col">
                  {{ nlColumnLabel(column) }}
                </th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, index) in nlResult.rows" :key="index">
                <td v-for="column in nlResult.columns || []" :key="column">
                  {{ row[column] ?? '-' }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="nl-empty">没有查询到数据</p>
        <details class="nl-details">
          <summary>查看解析结果</summary>
          <pre class="nl-dsl font-mono">{{ JSON.stringify(nlResult.dsl, null, 2) }}</pre>
        </details>
      </template>
    </section>

    <template v-if="!loading && !error && !isEmpty">
      <section class="audit-section card ui-card" aria-labelledby="recent-audit-title">
        <header class="section-head">
          <h2 id="recent-audit-title" class="section-title">最近审计</h2>
          <RouterLink
            v-if="authStore.user && authStore.user.tier === 'TOP'"
            to="/console"
            class="section-link"
          >
            查看全部
          </RouterLink>
        </header>

        <p v-if="!auditLogs.length" class="audit-empty">暂无审计记录，产生操作后会显示在这里</p>

        <div v-else class="table-scroll">
          <table class="audit-table ui-table">
            <thead>
              <tr>
                <th scope="col">编号</th>
                <th scope="col">操作</th>
                <th scope="col">操作人</th>
                <th scope="col">对象</th>
                <th scope="col">数据范围</th>
                <th scope="col">用途</th>
                <th scope="col">追踪号</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="log in auditLogs" :key="log.id">
                <td class="font-mono">{{ log.id ?? '—' }}</td>
                <td>
                  <span class="status-badge" :class="badgeClass(log.action)">
                    {{ actionText(log.action) }}
                  </span>
                </td>
                <td class="font-mono">{{ log.operatorId ?? '—' }}</td>
                <td>{{ formatTarget(log) }}</td>
                <td>{{ log.dataScope || '—' }}</td>
                <td class="cell-clip" :title="log.purpose || ''">{{ log.purpose || '—' }}</td>
                <td class="font-mono cell-clip" :title="log.traceId || ''">
                  {{ shortTrace(log.traceId) }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <section class="quick-section" aria-labelledby="quick-links-title">
      <h2 id="quick-links-title" class="section-title">快捷入口</h2>
      <div class="quick-grid">
        <RouterLink v-for="link in quickLinks" :key="link.to" :to="link.to" class="card quick-card">
          <span class="quick-card-title">{{ link.title }}</span>
          <span class="quick-card-desc">{{ link.desc }}</span>
          <span class="quick-card-arrow" aria-hidden="true">→</span>
        </RouterLink>
      </div>
    </section>
  </section>
</template>

<style scoped>
.dashboard-view {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.dashboard-header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.dashboard-title {
  color: var(--color-text);
  font-size: 22px;
  font-weight: 700;
}

.dashboard-subtitle {
  color: var(--color-text-secondary);
  font-size: 13px;
}

.assistant-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 18px;
  min-width: 0;
}

.assistant-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.assistant-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.assistant-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.assistant-input {
  flex: 1;
  min-width: 0;
  min-height: 38px;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  transition:
    border-color var(--transition-base),
    box-shadow var(--transition-base);
}

.assistant-input:hover {
  border-color: var(--color-text-muted);
}

.assistant-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.assistant-link {
  align-self: flex-start;
  margin-top: -12px;
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 500;
}

.assistant-link:hover {
  text-decoration: underline;
}

.related-section {
  padding: 18px;
  min-width: 0;
}

.pending-block {
  margin-bottom: 12px;
}

.pending-heading {
  margin-bottom: 8px;
  color: var(--color-text-muted);
  font-size: 12px;
  font-weight: 600;
}

.pending-status--pending {
  color: var(--color-warning);
  background: color-mix(in srgb, var(--color-warning) 14%, transparent);
}

.pending-status--confirmed {
  color: var(--color-success);
  background: color-mix(in srgb, var(--color-success) 14%, transparent);
}

.pending-status--revised {
  color: var(--color-primary);
  background: var(--color-accent-soft);
}

.pending-status--rejected {
  color: var(--color-text-muted);
  background: var(--color-surface-muted);
}

.pending-status--failed {
  color: var(--color-danger);
  background: var(--color-danger-soft);
}

.pending-summary {
  flex-basis: 100%;
  min-width: 0;
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.related-head-text {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-width: 0;
}

.related-unread {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}

.related-empty {
  padding: 12px 0;
  color: var(--color-text-muted);
  font-size: 13px;
  text-align: center;
}

.related-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.related-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 10px;
  padding: 10px 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  color: var(--color-text);
  min-width: 0;
  transition: border-color var(--transition-base);
}

.related-item:hover {
  border-color: var(--color-accent);
}

.related-item-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  flex: 1;
  min-width: 0;
}

.related-type {
  flex-shrink: 0;
}

.related-title {
  min-width: 0;
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.related-time {
  color: var(--color-text-muted);
  font-size: 11px;
  white-space: nowrap;
}

.state-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 40px 24px;
  text-align: center;
}

.state-panel--error {
  border-color: rgba(220, 38, 38, 0.3);
  background: var(--color-danger-soft);
}

.state-title {
  color: var(--color-text);
  font-size: 15px;
  font-weight: 600;
}

.state-text {
  max-width: 560px;
  color: var(--color-text-secondary);
  font-size: 13px;
  word-break: break-word;
}

.state-code {
  margin-right: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--color-danger-soft);
  color: var(--color-danger);
  font-size: 12px;
}

.retry-button {
  margin-top: 6px;
}

.spinner {
  width: 22px;
  height: 22px;
  border: 2px solid var(--color-border);
  border-top-color: var(--color-primary);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 16px;
}

.kpi-section {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.viz-grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
  gap: 16px;
}

.viz-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 18px;
  min-width: 0;
}

.viz-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.viz-title {
  color: var(--color-text);
  font-size: 14px;
  font-weight: 600;
}

.viz-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.viz-empty {
  padding: 12px 0;
  color: var(--color-text-muted);
  font-size: 13px;
  text-align: center;
}

.dist-bar {
  display: flex;
  width: 100%;
  height: 16px;
  border-radius: 999px;
  overflow: hidden;
  background: var(--color-surface-muted);
}

.dist-seg {
  height: 100%;
  min-width: 2px;
  transition: width var(--transition-base);
}

.dist-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.dist-legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--color-text-secondary);
  font-size: 12px;
}

.legend-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
}

.legend-value {
  color: var(--color-text);
  font-weight: 600;
}

.ring-card {
  align-items: stretch;
}

.ring-wrap {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 4px 0;
}

.ring {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 132px;
  height: 132px;
  border-radius: 50%;
}

.ring-inner {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 96px;
  height: 96px;
  border-radius: 50%;
  background: var(--color-card);
  box-shadow: inset 0 0 0 1px var(--color-border);
}

.ring-value {
  color: var(--color-text);
  font-size: 20px;
  font-weight: 700;
  line-height: 1.2;
}

.kpi-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 18px;
  min-width: 0;
}

.kpi-label {
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 600;
}

.kpi-value {
  overflow: hidden;
  color: var(--color-text);
  font-size: 24px;
  font-weight: 700;
  line-height: 1.2;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kpi-sub {
  color: var(--color-text-muted);
  font-size: 12px;
}

.section-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 600;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.section-link {
  font-size: 13px;
  font-weight: 500;
}

.section-link:hover {
  text-decoration: underline;
}

.audit-section {
  padding: 18px;
}

.audit-empty {
  padding: 16px 0;
  color: var(--color-text-muted);
  font-size: 13px;
  text-align: center;
}

.table-scroll {
  overflow-x: auto;
}

.audit-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.audit-table th,
.audit-table td {
  padding: 6px 10px;
  border-bottom: 1px solid var(--color-border);
  text-align: left;
  vertical-align: middle;
  white-space: nowrap;
}

.audit-table th {
  color: var(--color-text-muted);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.02em;
  background: var(--color-background);
}

.audit-table tbody tr:last-child td {
  border-bottom: none;
}

.audit-table tbody tr:hover {
  background: var(--color-surface-hover);
}

.audit-table td {
  color: var(--color-text-secondary);
}

.cell-clip {
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.status-badge {
  display: inline-flex;
  align-items: center;
  max-width: 180px;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.badge--neutral {
  background: #f1f5f9;
  color: var(--color-text-secondary);
}

.badge--success {
  background: rgba(22, 163, 74, 0.12);
  color: var(--color-success);
}

.badge--warning {
  background: rgba(217, 119, 6, 0.12);
  color: var(--color-warning);
}

.badge--danger {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.quick-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.quick-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.quick-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 16px 40px 16px 16px;
  color: var(--color-text);
  transition:
    border-color var(--transition-base),
    box-shadow var(--transition-base),
    transform var(--transition-base);
}

.quick-card:hover {
  border-color: var(--color-accent);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.08);
  transform: translateY(-1px);
}

.quick-card:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
}

.quick-card-title {
  color: var(--color-text);
  font-size: 14px;
  font-weight: 600;
}

.quick-card-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.45;
}

.quick-card-arrow {
  position: absolute;
  top: 50%;
  right: 16px;
  color: var(--color-accent);
  font-size: 16px;
  transform: translateY(-50%);
  transition: transform var(--transition-base);
}

.quick-card:hover .quick-card-arrow {
  transform: translate(2px, -50%);
}

.nl-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 18px;
  min-width: 0;
}

.nl-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.nl-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.nl-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.nl-input {
  flex: 1;
  min-width: 0;
  min-height: 38px;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  transition:
    border-color var(--transition-base),
    box-shadow var(--transition-base);
}

.nl-input:hover {
  border-color: var(--color-text-muted);
}

.nl-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.error-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid rgba(220, 38, 38, 0.28);
  border-radius: var(--radius-md);
  background: var(--color-danger-soft);
  color: var(--color-danger);
  font-size: 13px;
  line-height: 1.45;
}

.nl-empty {
  padding: 12px 0;
  color: var(--color-text-muted);
  font-size: 13px;
  text-align: center;
}

.nl-details {
  color: var(--color-text-secondary);
  font-size: 12px;
}

.nl-details summary {
  cursor: pointer;
  color: var(--color-primary);
  font-weight: 500;
}

.nl-dsl {
  margin-top: 8px;
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.5;
  overflow-x: auto;
  white-space: pre;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 1023px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .viz-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .quick-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 767px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 639px) {
  .quick-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .kpi-value {
    font-size: 22px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spinner {
    animation: none;
  }
}
</style>
