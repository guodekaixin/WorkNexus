<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { getMyFiles, getSharedWithMe, getDistributions, getAssistantOutputs } from '../api/library'
import { createExport, confirmExport, cancelExport, listExports } from '../api/exports'
import SharePanel from '../components/SharePanel.vue'
import BaseSelect from '../components/ui/BaseSelect.vue'

const route = useRoute()

const TABS = [
  { key: 'files', label: '我的文件' },
  { key: 'shared', label: '共享给我' },
  { key: 'distributions', label: '我发起的下发' },
  { key: 'outputs', label: '助手产出' },
  { key: 'share', label: '分享与下发' },
]

const activeTab = ref('files')
const loading = ref(false)
const error = ref(null)
const data = ref({ files: [], shared: [], distributions: [], outputs: [] })

const exportResourceOptions = [
  { value: 'MY_FILES', label: '我的文件' },
  { value: 'MY_TASKS', label: '我的待办' },
]
const RESOURCE_LABELS = { MY_FILES: '我的文件', MY_TASKS: '我的待办' }
const SENSITIVITY_LABELS = { NORMAL: '普通', SENSITIVE: '敏感', SECRET: '机密' }
const IMPORT_MODE_LABELS = { FULL_PIPELINE: '完整流水线', CLASSIFY_ONLY: '仅分类' }
const SHARE_SOURCE_LABELS = { ACL: '授权共享', DISTRIBUTION: '下发' }
const STATUS_LABELS = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  ARCHIVED: '已归档',
  FAILED: '失败',
  ACTIVE: '生效中',
  REVOKED: '已撤销',
  ACCEPTED: '已接收',
  REJECTED: '已拒绝',
  PENDING_CONFIRM: '待确认',
  CONFIRMED: '已确认',
  REVISED: '已改判',
  CANCELLED: '已撤销',
  EXPIRED: '已过期',
}

function resourceText(value) {
  return RESOURCE_LABELS[value] || value || '-'
}

function sensitivityText(value) {
  return SENSITIVITY_LABELS[value] || value || '普通'
}

function importModeText(value) {
  return IMPORT_MODE_LABELS[value] || value || '-'
}

function shareSourceText(value) {
  return SHARE_SOURCE_LABELS[value] || value || '-'
}

function statusText(value) {
  return STATUS_LABELS[value] || value || '-'
}

function docTitle(row) {
  if (row && row.title) return row.title
  const id = row && row.documentId !== undefined && row.documentId !== null ? row.documentId : '-'
  return `文档 #${id}`
}
const exportResource = ref('MY_FILES')
const exportPurpose = ref('')
const exportBusy = ref(false)
const exportError = ref(null)
const exportRequests = ref([])
const pendingConfirm = ref(null)
const confirmBusy = ref(false)
const downloadNotice = ref('')

const currentRows = computed(() => data.value[activeTab.value] || [])

function describeError(cause) {
  return (cause && cause.message) || '请求失败，请稍后重试'
}

function formatTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').replace(/\.\d+$/, '')
}

function formatSize(bytes) {
  const num = Number(bytes || 0)
  if (num < 1024) return `${num} B`
  if (num < 1024 * 1024) return `${(num / 1024).toFixed(1)} KB`
  return `${(num / 1024 / 1024).toFixed(1)} MB`
}

async function loadAll() {
  loading.value = true
  error.value = null
  try {
    const [files, shared, distributions, outputs] = await Promise.all([
      getMyFiles(),
      getSharedWithMe(),
      getDistributions(),
      getAssistantOutputs(),
    ])
    data.value = {
      files: Array.isArray(files) ? files : [],
      shared: Array.isArray(shared) ? shared : [],
      distributions: Array.isArray(distributions) ? distributions : [],
      outputs: Array.isArray(outputs) ? outputs : [],
    }
  } catch (cause) {
    error.value = describeError(cause)
    data.value = { files: [], shared: [], distributions: [], outputs: [] }
  } finally {
    loading.value = false
  }
}

async function loadExports() {
  try {
    const rows = await listExports()
    exportRequests.value = Array.isArray(rows) ? rows : []
  } catch {
    exportRequests.value = []
  }
}

async function requestExport() {
  exportBusy.value = true
  exportError.value = null
  downloadNotice.value = ''
  try {
    const created = await createExport({
      resource: exportResource.value,
      format: 'CSV',
      purpose: exportPurpose.value.trim() || undefined,
    })
    pendingConfirm.value = created
    await loadExports()
  } catch (cause) {
    exportError.value = describeError(cause)
  } finally {
    exportBusy.value = false
  }
}

function downloadCsv(result) {
  const content = result && result.content ? String(result.content) : ''
  const blob = new Blob(['\ufeff', content], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = (result && result.fileName) || 'export.csv'
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

async function confirmPending() {
  if (!pendingConfirm.value) return
  confirmBusy.value = true
  exportError.value = null
  try {
    const result = await confirmExport(pendingConfirm.value.exportId)
    downloadCsv(result)
    downloadNotice.value = `已确认并导出 ${result.fileName}（${result.rowCount} 条记录），审计已登记。`
    pendingConfirm.value = null
    exportPurpose.value = ''
    await loadExports()
  } catch (cause) {
    exportError.value = describeError(cause)
    pendingConfirm.value = null
    await loadExports()
  } finally {
    confirmBusy.value = false
  }
}

async function cancelPending() {
  if (!pendingConfirm.value) return
  try {
    await cancelExport(pendingConfirm.value.exportId)
    pendingConfirm.value = null
    await loadExports()
  } catch (cause) {
    exportError.value = describeError(cause)
  }
}

onMounted(() => {
  const tab = route.query.tab
  if (typeof tab === 'string' && TABS.some((item) => item.key === tab)) {
    activeTab.value = tab
  }
  loadAll()
  loadExports()
})
</script>

<template>
  <div class="page-shell f6-library">
    <header class="page-head">
      <h1 class="page-title">我的资料</h1>
      <p class="page-subtitle">集中查看你上传的文件、被共享的文档、你发起的下发与助手处理结果；导出需二次确认并单独留痕。</p>
    </header>

    <section class="card ui-card export-bar">
      <div class="export-bar-head">
        <div>
          <h2>导出数据</h2>
          <p class="muted">先发起申请，核对条数与用途后再确认下载，导出操作会单独记入审计。</p>
        </div>
      </div>
      <div class="export-controls">
        <BaseSelect
          v-model="exportResource"
          class="export-select"
          :options="exportResourceOptions"
          aria-label="导出范围"
        />
        <input
          v-model="exportPurpose"
          class="f6-input ui-input"
          type="text"
          maxlength="256"
          placeholder="导出用途（可选，会写入审计）"
        />
        <button type="button" class="btn btn-primary" :disabled="exportBusy" @click="requestExport">
          {{ exportBusy ? '发起中…' : '发起导出申请' }}
        </button>
      </div>
      <div v-if="exportError" class="state-error">{{ exportError }}</div>
      <div v-if="downloadNotice" class="f6-notice">{{ downloadNotice }}</div>

      <div v-if="pendingConfirm" class="confirm-box" role="dialog" aria-label="导出二次确认">
        <div>
          <strong>请确认导出</strong>
          <p class="muted">
            范围 {{ resourceText(pendingConfirm.resource) }}，预计 {{ pendingConfirm.rowCount }} 条记录，
            有效期至 {{ formatTime(pendingConfirm.expiresAt) }}。
          </p>
        </div>
        <div class="row">
          <button type="button" class="btn btn-primary" :disabled="confirmBusy" @click="confirmPending">
            {{ confirmBusy ? '导出中…' : '确认并下载导出文件' }}
          </button>
          <button type="button" class="btn btn-ghost" :disabled="confirmBusy" @click="cancelPending">撤销</button>
        </div>
      </div>
    </section>

    <section class="card ui-card list-card">
      <div class="tabs ui-tabs" role="tablist">
        <button
          v-for="tab in TABS"
          :key="tab.key"
          type="button"
          role="tab"
          class="tab-btn ui-tabs-item"
          :class="{ active: activeTab === tab.key, 'is-active': activeTab === tab.key }"
          :aria-selected="activeTab === tab.key"
          @click="activeTab = tab.key"
        >
          {{ tab.label }}
          <span v-if="tab.key !== 'share'" class="badge">{{ currentRows.length }}</span>
        </button>
      </div>

      <SharePanel v-if="activeTab === 'share'" />
      <div v-else-if="loading" class="state-loading">加载中…</div>
      <div v-else-if="error" class="state-error">{{ error }}</div>
      <div v-else-if="currentRows.length === 0" class="state-empty">当前分类下暂无记录。</div>
      <div v-else class="f6-table-wrap">
        <table class="f6-table ui-table">
          <thead>
            <tr v-if="activeTab === 'files'">
              <th>文件名</th><th>大小</th><th>类型</th><th>导入模式</th><th>上传时间</th>
            </tr>
            <tr v-else-if="activeTab === 'shared'">
              <th>来源</th><th>文档标题</th><th>类型</th><th>状态</th><th>来自</th><th>到期时间</th>
            </tr>
            <tr v-else-if="activeTab === 'distributions'">
              <th>文档标题</th><th>接收人</th><th>状态</th><th>发起时间</th>
            </tr>
            <tr v-else>
              <th>文件名</th><th>处理结果</th><th>摘要</th><th>追踪号</th><th>创建时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="activeTab === 'files'" v-for="row in currentRows" :key="`file-${row.fileId}`">
              <td>{{ row.fileName }}</td>
              <td>{{ formatSize(row.sizeBytes) }}</td>
              <td><span class="badge">{{ sensitivityText(row.sensitivity || 'NORMAL') }}</span></td>
              <td>{{ importModeText(row.importMode) }}</td>
              <td class="muted">{{ formatTime(row.createdAt) }}</td>
            </tr>
            <tr v-else-if="activeTab === 'shared'" v-for="row in currentRows" :key="`shared-${row.source}-${row.id}`">
              <td><span class="badge">{{ shareSourceText(row.source) }}</span></td>
              <td>{{ docTitle(row) }}</td>
              <td>{{ row.docType || '-' }}</td>
              <td>{{ statusText(row.status) }}</td>
              <td>{{ row.fromName || '-' }}</td>
              <td class="muted">{{ formatTime(row.expiresAt) }}</td>
            </tr>
            <tr v-else-if="activeTab === 'distributions'" v-for="row in currentRows" :key="`dist-${row.distributionId}`">
              <td>{{ docTitle(row) }}</td>
              <td>{{ row.targetName || row.targetUserId }}</td>
              <td><span class="badge">{{ statusText(row.status) }}</span></td>
              <td class="muted">{{ formatTime(row.createdAt) }}</td>
            </tr>
            <tr v-else v-for="row in currentRows" :key="`out-${row.resultId}`">
              <td>{{ row.fileName || `结果 #${row.resultId}` }}</td>
              <td><span class="badge">{{ statusText(row.status) }}</span></td>
              <td class="f6-clamp">{{ row.summary || '-' }}</td>
              <td class="mono muted">{{ row.traceId || '-' }}</td>
              <td class="muted">{{ formatTime(row.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section class="card ui-card list-card">
      <h2>我的导出记录</h2>
      <div v-if="exportRequests.length === 0" class="state-empty">暂无导出记录。</div>
      <div v-else class="f6-table-wrap">
        <table class="f6-table ui-table">
          <thead>
            <tr><th>编号</th><th>范围</th><th>条数</th><th>状态</th><th>用途</th><th>创建时间</th></tr>
          </thead>
          <tbody>
            <tr v-for="item in exportRequests" :key="item.exportId">
              <td class="mono">#{{ item.exportId }}</td>
              <td>{{ resourceText(item.resource) }}</td>
              <td>{{ item.rowCount }}</td>
              <td><span class="badge">{{ statusText(item.status) }}</span></td>
              <td>{{ item.purpose || '-' }}</td>
              <td class="muted">{{ formatTime(item.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
.f6-library {
  min-width: 0;
}
.export-bar,
.list-card {
  padding: var(--space-4);
}
.export-bar-head h2,
.list-card h2 {
  margin: 0 0 6px;
  font-size: 15px;
}
.export-bar-head p {
  margin: 0;
  font-size: 12px;
}
.export-controls {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
.export-controls .f6-input {
  flex: 1 1 220px;
}
.export-controls .export-select {
  flex: 0 0 auto;
  width: 132px;
}
.f6-notice {
  margin-top: var(--space-3);
  padding: var(--space-3);
  border: 1px solid color-mix(in srgb, var(--color-success) 30%, transparent);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--color-success) 8%, transparent);
  color: var(--color-success);
  font-size: 13px;
}
.confirm-box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  margin-top: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--color-primary);
  border-radius: var(--radius-md);
  background: var(--color-accent-soft);
}
.confirm-box p {
  margin: 4px 0 0;
  font-size: 12px;
}
.tabs {
  margin-bottom: var(--space-4);
}
.f6-table-wrap {
  width: 100%;
  overflow-x: auto;
}
.f6-clamp {
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
