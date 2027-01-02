<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { fetchMe } from '../api/auth'
import {
  createConsoleUser,
  getConsoleApprovals,
  getConsoleAudit,
  getConsoleSummary,
  getConsoleUsers,
  setConsoleUserStatus,
} from '../api/console'
import { getProfile } from '../api/me'
import EvalPanel from '../components/EvalPanel.vue'
import BaseSelect from '../components/ui/BaseSelect.vue'

const TIER_LABELS = { TOP: '顶级', UPPER: '上级', LOWER: '下级' }
const tierOptions = [
  { value: 'UPPER', label: '上级' },
  { value: 'LOWER', label: '下级' },
]
const STATUS_LABELS = { ACTIVE: '启用', DISABLED: '停用' }
const APPROVAL_STATUS_LABELS = { PENDING: '待审批', APPROVED: '已通过', REJECTED: '已拒绝' }
const ROLE_LABELS = {
  CEO: '总经理',
  VP: '副总经理',
  DEPT_MANAGER: '部门经理',
  STAFF: '普通员工',
  ADMIN: '管理员',
  TOP_ADMIN: '顶级管理员',
}
const APPLY_TYPE_LABELS = {
  ROLE: '角色申请',
  DEPT: '部门申请',
  POSITION: '岗位申请',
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
  SHARE_GRANT: '授予只读权限',
  TASK_PUBLISHED: '发布任务书',
  TOP_ADMIN_CREATED: '创建顶级管理员',
  TOP_DECIDE_APPROVAL: '审批处理',
  TOP_DISTRIBUTED_ACCOUNT: '分发账号',
  TOP_TOGGLE_USER_STATUS: '启停账号',
  UNAUTHORIZED_ACCESS: '未授权访问',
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

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

function formatTime(value) {
  if (value === null || value === undefined || value === '') return '-'
  return String(value).replace('T', ' ').replace(/\.\d+$/, '')
}

function tierText(tier) {
  return TIER_LABELS[tier] || tier || '-'
}

function statusText(status) {
  return STATUS_LABELS[status] || status || '-'
}

function approvalStatusText(status) {
  return APPROVAL_STATUS_LABELS[status] || status || '-'
}

function applyTypeText(type) {
  return APPLY_TYPE_LABELS[type] || type || '-'
}

function auditActionText(action) {
  return AUDIT_ACTION_LABELS[action] || action || '-'
}

function formatRoles(roles) {
  if (!Array.isArray(roles) || !roles.length) return '-'
  return roles.map((code) => ROLE_LABELS[code] || code).join('、')
}

function formatPayload(payload) {
  if (payload === null || payload === undefined || payload === '') return '-'
  if (typeof payload === 'string') return payload
  try {
    return JSON.stringify(payload)
  } catch {
    return String(payload)
  }
}

function formatAuditTarget(row) {
  const type = row.targetType || ''
  const label = AUDIT_TARGET_LABELS[type] || type || '对象'
  const id = row.targetId === null || row.targetId === undefined ? '-' : row.targetId
  return `${label} #${id}`
}

// Overview
const summary = ref(null)
const summaryLoading = ref(false)
const summaryError = ref(null)

async function loadSummary() {
  if (summaryLoading.value) return
  summaryLoading.value = true
  summaryError.value = null
  try {
    summary.value = await getConsoleSummary()
  } catch (cause) {
    summaryError.value = describeError(cause)
  } finally {
    summaryLoading.value = false
  }
}

const summaryCards = computed(() => {
  const data = summary.value || {}
  const counts = data.tierCounts || {}
  return [
    { key: 'userCount', label: '用户总数', value: data.userCount },
    { key: 'tierTop', label: '顶级人数', value: counts.TOP },
    { key: 'tierUpper', label: '上级人数', value: counts.UPPER },
    { key: 'tierLower', label: '下级人数', value: counts.LOWER },
    { key: 'pendingApprovals', label: '待审批数', value: data.pendingApprovals },
    { key: 'documentCount', label: '文档数', value: data.documentCount },
    { key: 'taskCount', label: '任务数', value: data.taskCount },
    { key: 'auditCount', label: '审计数', value: data.auditCount },
  ]
})

function formatCount(value) {
  if (value === null || value === undefined || value === '') return '-'
  const num = Number(value)
  return Number.isFinite(num) ? num.toLocaleString('en-US') : String(value)
}

// Users
const users = ref([])
const usersLoading = ref(false)
const usersError = ref(null)
const usersLoaded = ref(false)

async function loadUsers() {
  if (usersLoading.value) return
  usersLoading.value = true
  usersError.value = null
  try {
    const data = await getConsoleUsers()
    users.value = Array.isArray(data) ? data : []
    usersLoaded.value = true
  } catch (cause) {
    usersError.value = describeError(cause)
  } finally {
    usersLoading.value = false
  }
}

// 部门选项：来自用户列表里出现的部门编号，再结合当前登录人的部门名称
const profileDept = ref(null)

async function loadProfileDept() {
  let source = null
  try {
    source = await getProfile()
  } catch {
    source = null
  }
  if (!source || source.deptId === null || source.deptId === undefined || source.deptId === '') {
    try {
      const me = await fetchMe()
      if (me && typeof me === 'object') source = me
    } catch {
      // Ignore: fall back to dept ids collected from the user list.
    }
  }
  if (!source || source.deptId === null || source.deptId === undefined || source.deptId === '') return
  const name = typeof source.deptName === 'string' ? source.deptName.trim() : ''
  profileDept.value = { id: String(source.deptId), name }
}

const deptOptions = computed(() => {
  const ids = new Set()
  for (const user of users.value) {
    if (user && user.deptId !== null && user.deptId !== undefined && user.deptId !== '') {
      ids.add(String(user.deptId))
    }
  }
  if (profileDept.value) ids.add(profileDept.value.id)
  const sorted = Array.from(ids).sort((a, b) => Number(a) - Number(b))
  const options = [{ value: '', label: '不指定部门' }]
  for (const id of sorted) {
    const name = profileDept.value && profileDept.value.id === id ? profileDept.value.name : ''
    options.push({ value: id, label: name ? `${name}（${id}）` : `部门 #${id}（编号 ${id}）` })
  }
  return options
})

const hasDeptOptions = computed(() => deptOptions.value.length > 1)

// Create user form
const form = reactive({
  username: '',
  password: '',
  realName: '',
  tier: 'LOWER',
  deptId: '',
})
const createBusy = ref(false)
const createError = ref(null)
const createSuccess = ref('')

async function handleCreate() {
  if (createBusy.value) return
  createError.value = null
  createSuccess.value = ''

  const username = form.username.trim()
  const password = form.password
  const realName = form.realName.trim()
  const tier = form.tier
  const deptText = String(form.deptId ?? '').trim()

  if (username.length < 3 || username.length > 64) {
    createError.value = validationError('用户名长度需为 3-64 个字符')
    return
  }
  if (password.length < 8 || password.length > 128) {
    createError.value = validationError('口令长度需为 8-128 个字符')
    return
  }
  if (realName.length > 64) {
    createError.value = validationError('真实姓名最长 64 个字符')
    return
  }
  if (tier !== 'UPPER' && tier !== 'LOWER') {
    createError.value = validationError('层级只能为上级或下级')
    return
  }
  let deptId = null
  if (deptText) {
    if (!/^\d+$/.test(deptText) || Number(deptText) <= 0) {
      createError.value = validationError('部门编号可空，填写时须为正整数')
      return
    }
    deptId = Number(deptText)
  }

  const payload = { username, password, tier }
  if (realName) payload.realName = realName
  if (deptId !== null) payload.deptId = deptId

  createBusy.value = true
  try {
    const created = await createConsoleUser(payload)
    createSuccess.value = `已创建账号 ${created.username || username}（层级：${tierText(created.tier || tier)}）`
    form.username = ''
    form.password = ''
    form.realName = ''
    form.deptId = ''
    await Promise.all([loadUsers(), loadSummary(), loadApprovals(), loadAudit()])
  } catch (cause) {
    createError.value = describeError(cause)
  } finally {
    createBusy.value = false
  }
}

// Status toggle
const statusBusyIds = ref(new Set())
const statusError = ref(null)
const statusSuccess = ref('')

function setStatusBusy(userId, busy) {
  const next = new Set(statusBusyIds.value)
  if (busy) next.add(userId)
  else next.delete(userId)
  statusBusyIds.value = next
}

function isStatusBusy(userId) {
  return statusBusyIds.value.has(userId)
}

async function handleToggleStatus(user) {
  if (!user || user.isTopAdmin || isStatusBusy(user.userId)) return
  statusError.value = null
  statusSuccess.value = ''
  const nextStatus = user.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  setStatusBusy(user.userId, true)
  try {
    const result = await setConsoleUserStatus(user.userId, nextStatus)
    const applied = (result && result.status) || nextStatus
    statusSuccess.value = `已将 ${user.username} 设置为${statusText(applied)}`
    await Promise.all([loadUsers(), loadSummary(), loadAudit()])
  } catch (cause) {
    statusError.value = describeError(cause)
  } finally {
    setStatusBusy(user.userId, false)
  }
}

function isTopUser(user) {
  return Boolean(user && (user.isTopAdmin || user.tier === 'TOP'))
}

// Approvals
const approvals = ref([])
const approvalsLoading = ref(false)
const approvalsError = ref(null)
const approvalsLoaded = ref(false)

async function loadApprovals() {
  if (approvalsLoading.value) return
  approvalsLoading.value = true
  approvalsError.value = null
  try {
    const data = await getConsoleApprovals()
    approvals.value = Array.isArray(data) ? data : []
    approvalsLoaded.value = true
  } catch (cause) {
    approvalsError.value = describeError(cause)
  } finally {
    approvalsLoading.value = false
  }
}

// Audit
const auditRows = ref([])
const auditLoading = ref(false)
const auditError = ref(null)
const auditLoaded = ref(false)

async function loadAudit() {
  if (auditLoading.value) return
  auditLoading.value = true
  auditError.value = null
  try {
    const data = await getConsoleAudit()
    auditRows.value = Array.isArray(data) ? data : []
    auditLoaded.value = true
  } catch (cause) {
    auditError.value = describeError(cause)
  } finally {
    auditLoading.value = false
  }
}

async function refreshAll() {
  await Promise.all([loadSummary(), loadUsers(), loadApprovals(), loadAudit()])
}

onMounted(() => {
  refreshAll()
  loadProfileDept()
})
</script>

<template>
  <section class="console-view">
    <header class="page-header">
      <h1 class="page-title">顶级控制台</h1>
      <p class="page-subtitle">账号分发、启停管理、评测、审批记录与最近审计</p>
    </header>

    <section class="card panel" aria-labelledby="console-summary-title">
      <div class="panel-head">
        <div>
          <h2 id="console-summary-title" class="panel-title">概览</h2>
          <p class="panel-desc">系统用户层级分布与业务数据统计</p>
        </div>
        <button type="button" class="btn" :disabled="summaryLoading" @click="loadSummary">
          {{ summaryLoading ? '刷新中...' : '刷新概览' }}
        </button>
      </div>

      <div v-if="summaryError" class="error-banner" role="alert">
        <span v-if="summaryError.code" class="error-code font-mono">{{ summaryError.code }}</span>
        <span>{{ summaryError.message }}</span>
      </div>

      <p v-if="summaryLoading && !summary" class="empty-hint">正在加载概览数据...</p>
      <div v-else-if="summary" class="stat-grid">
        <div v-for="item in summaryCards" :key="item.key" class="ui-card stat-card">
          <span class="stat-label">{{ item.label }}</span>
          <span class="stat-value">{{ formatCount(item.value) }}</span>
        </div>
      </div>
      <p v-else-if="!summaryError" class="empty-hint">暂无概览数据</p>
    </section>

    <section class="card panel" aria-labelledby="console-distribute-title">
      <div class="panel-head">
        <div>
          <h2 id="console-distribute-title" class="panel-title">账号分发</h2>
          <p class="panel-desc">创建上级或下级账号，并管理所有账号的启用与停用状态</p>
        </div>
        <button type="button" class="btn" :disabled="usersLoading" @click="loadUsers">
          {{ usersLoading ? '刷新中...' : '刷新用户' }}
        </button>
      </div>

      <div v-if="createError" class="error-banner" role="alert">
        <span v-if="createError.code" class="error-code font-mono">{{ createError.code }}</span>
        <span>{{ createError.message }}</span>
      </div>
      <div v-if="createSuccess" class="success-banner" role="status">{{ createSuccess }}</div>

      <form class="stack-form" @submit.prevent="handleCreate">
        <div class="field-row">
          <div class="field">
            <label class="field-label" for="cu-username">用户名</label>
            <input
              id="cu-username"
              v-model="form.username"
              class="field-input"
              type="text"
              autocomplete="off"
              aria-label="3-64 个字符"
              required
            />
          </div>
          <div class="field">
            <label class="field-label" for="cu-password">口令</label>
            <input
              id="cu-password"
              v-model="form.password"
              class="field-input"
              type="password"
              autocomplete="new-password"
              aria-label="8-128 个字符"
              required
            />
          </div>
        </div>
        <div class="field-row field-row--three">
          <div class="field">
            <label class="field-label" for="cu-realname">真实姓名（可选）</label>
            <input id="cu-realname" v-model="form.realName" class="field-input ui-input" type="text" />
          </div>
          <div class="field">
            <label class="field-label" for="cu-tier">层级</label>
            <BaseSelect id="cu-tier" v-model="form.tier" :options="tierOptions" />
          </div>
          <div class="field">
            <template v-if="hasDeptOptions">
              <label class="field-label" for="cu-dept">所属部门（可选）</label>
              <BaseSelect
                id="cu-dept"
                v-model="form.deptId"
                :options="deptOptions"
                placeholder="不指定部门"
              />
            </template>
            <template v-else>
              <label class="field-label" for="cu-dept">部门编号（可空）</label>
              <input id="cu-dept" v-model="form.deptId" class="field-input ui-input" type="number" min="1" placeholder="填写正整数部门编号" />
            </template>
          </div>
        </div>
        <div class="form-actions">
          <button type="submit" class="btn btn-primary" :disabled="createBusy">
            {{ createBusy ? '创建中...' : '创建账号' }}
          </button>
        </div>
      </form>

      <div v-if="usersError" class="error-banner" role="alert">
        <span v-if="usersError.code" class="error-code font-mono">{{ usersError.code }}</span>
        <span>{{ usersError.message }}</span>
      </div>
      <div v-if="statusError" class="error-banner" role="alert">
        <span v-if="statusError.code" class="error-code font-mono">{{ statusError.code }}</span>
        <span>{{ statusError.message }}</span>
      </div>
      <div v-if="statusSuccess" class="success-banner" role="status">{{ statusSuccess }}</div>

      <p v-if="usersLoading && !users.length" class="empty-hint">正在加载用户列表...</p>
      <div v-else-if="users.length" class="table-scroll">
        <table class="dense-table">
          <thead>
            <tr>
              <th>用户名</th>
              <th>姓名</th>
              <th>层级</th>
              <th>角色</th>
              <th>状态</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="user in users" :key="user.userId">
              <td class="font-mono">{{ user.username }}</td>
              <td>{{ user.realName || '-' }}</td>
              <td>{{ tierText(user.tier) }}</td>
              <td class="font-mono">{{ formatRoles(user.roles) }}</td>
              <td>
                <span class="status-tag" :class="user.status === 'ACTIVE' ? 'is-active' : 'is-disabled'">
                  {{ statusText(user.status) }}
                </span>
              </td>
              <td>
                <button
                  type="button"
                  class="btn btn-small"
                  :disabled="isTopUser(user) || isStatusBusy(user.userId)"
                  @click="handleToggleStatus(user)"
                >
                  <template v-if="isTopUser(user)">顶级账户</template>
                  <template v-else-if="isStatusBusy(user.userId)">处理中...</template>
                  <template v-else>{{ user.status === 'ACTIVE' ? '停用' : '启用' }}</template>
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else-if="usersLoaded" class="empty-hint">暂无账号，请先创建上级或下级账号。</p>
      <p v-else-if="!usersError" class="empty-hint">暂无账号数据</p>
    </section>

    <div class="two-col">
      <section class="card panel" aria-labelledby="console-approvals-title">
        <div class="panel-head">
          <div>
            <h2 id="console-approvals-title" class="panel-title">审批记录</h2>
            <p class="panel-desc">账号分发与角色申请产生的审批单</p>
          </div>
          <button type="button" class="btn" :disabled="approvalsLoading" @click="loadApprovals">
            {{ approvalsLoading ? '刷新中...' : '刷新审批' }}
          </button>
        </div>

        <div v-if="approvalsError" class="error-banner" role="alert">
          <span v-if="approvalsError.code" class="error-code font-mono">{{ approvalsError.code }}</span>
          <span>{{ approvalsError.message }}</span>
        </div>

        <p v-if="approvalsLoading && !approvals.length" class="empty-hint">正在加载审批记录...</p>
        <div v-else-if="approvals.length" class="table-scroll">
          <table class="dense-table">
            <thead>
              <tr>
                <th>编号</th>
                <th>类型</th>
                <th>申请人</th>
                <th>状态</th>
                <th>内容</th>
                <th>创建时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in approvals" :key="item.id">
                <td class="font-mono">{{ item.id }}</td>
                <td>{{ applyTypeText(item.applyType) }}</td>
                <td class="font-mono">{{ item.applicantId ?? '-' }}</td>
                <td>{{ approvalStatusText(item.status) }}</td>
                <td class="cell-wrap font-mono">{{ formatPayload(item.payload) }}</td>
                <td class="font-mono">{{ formatTime(item.createdAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else-if="approvalsLoaded" class="empty-hint">暂无审批记录。</p>
        <p v-else-if="!approvalsError" class="empty-hint">暂无审批记录</p>
      </section>

      <section class="card panel" aria-labelledby="console-eval-title">
        <div class="panel-head">
          <div>
            <h2 id="console-eval-title" class="panel-title">评测</h2>
            <p class="panel-desc">对评测集样本执行跑批并查看指标结果</p>
          </div>
        </div>
        <EvalPanel />
      </section>

      <section class="card panel" aria-labelledby="console-audit-title">
        <div class="panel-head">
          <div>
            <h2 id="console-audit-title" class="panel-title">最近审计</h2>
            <p class="panel-desc">最近 50 条审计日志</p>
          </div>
          <button type="button" class="btn" :disabled="auditLoading" @click="loadAudit">
            {{ auditLoading ? '刷新中...' : '刷新审计' }}
          </button>
        </div>

        <div v-if="auditError" class="error-banner" role="alert">
          <span v-if="auditError.code" class="error-code font-mono">{{ auditError.code }}</span>
          <span>{{ auditError.message }}</span>
        </div>

        <p v-if="auditLoading && !auditRows.length" class="empty-hint">正在加载最近审计...</p>
        <div v-else-if="auditRows.length" class="table-scroll">
          <table class="dense-table">
            <thead>
              <tr>
                <th>编号</th>
                <th>操作人</th>
                <th>动作</th>
                <th>对象</th>
                <th>时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in auditRows" :key="row.id">
                <td class="font-mono">{{ row.id }}</td>
                <td class="font-mono">{{ row.operatorId ?? '-' }}</td>
                <td>{{ auditActionText(row.action) }}</td>
                <td>{{ formatAuditTarget(row) }}</td>
                <td class="font-mono">{{ formatTime(row.createdAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else-if="auditLoaded" class="empty-hint">暂无审计记录。</p>
        <p v-else-if="!auditError" class="empty-hint">暂无审计记录</p>
      </section>
    </div>
  </section>
</template>

<style scoped>
.console-view {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.page-header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.page-title {
  color: var(--color-text);
  font-size: 22px;
  font-weight: 700;
}

.page-subtitle,
.panel-desc,
.empty-hint {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
  min-width: 0;
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.panel-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 700;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 14px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.stat-label {
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
}

.stat-value {
  color: var(--color-text);
  font-family: var(--font-mono);
  font-size: 22px;
  font-weight: 700;
  line-height: 1.2;
}

.stack-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.field-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.field-row--three {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.field-label {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
}

.field-input {
  width: 100%;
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

.field-input:hover {
  border-color: var(--color-text-muted);
}

.field-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.form-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.btn-small {
  min-height: 28px;
  padding: 0 10px;
  font-size: 12px;
}

.btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.error-banner,
.success-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  font-size: 13px;
  line-height: 1.45;
}

.error-banner {
  border: 1px solid rgba(220, 38, 38, 0.28);
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.success-banner {
  border: 1px solid rgba(22, 163, 74, 0.28);
  background: rgba(22, 163, 74, 0.08);
  color: var(--color-success);
}

.error-code {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(220, 38, 38, 0.14);
  font-size: 12px;
  font-weight: 600;
}

.status-tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}

.status-tag.is-active {
  background: rgba(22, 163, 74, 0.1);
  color: var(--color-success);
}

.status-tag.is-disabled {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.table-scroll {
  overflow-x: auto;
}

.dense-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.dense-table th,
.dense-table td {
  padding: 6px 8px;
  border-bottom: 1px solid var(--color-border);
  text-align: left;
  white-space: nowrap;
}

.dense-table td.cell-wrap {
  white-space: normal;
  word-break: break-word;
  min-width: 140px;
}

.dense-table th {
  color: var(--color-text-muted);
  font-size: 11px;
  font-weight: 600;
  background: var(--color-background);
}

.dense-table tbody tr:hover {
  background: #f8fafc;
}

.font-mono {
  font-family: var(--font-mono);
}

.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
  align-items: start;
}

@media (max-width: 1023px) {
  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }

  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 639px) {
  .field-row,
  .field-row--three {
    grid-template-columns: minmax(0, 1fr);
  }

  .panel {
    padding: 16px;
  }

  .panel-head {
    flex-direction: column;
  }
}
</style>
