<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { createImport, getFileUrl, uploadFile } from '../api/imports'
import {
  getStepSnapshot,
  runClassifyOnly,
  runClassifySmart,
  runFullPipeline,
  stepsForMode,
  subscribeProgress,
} from '../api/pipeline'

const workspaceId = ref(1)
const uploaderId = ref('')
const selectedFile = ref(null)
const uploading = ref(false)
const uploadError = ref(null)
const uploadedAssets = ref([])
const urlResults = ref({})
const urlLoading = ref({})

const importSource = ref('UPLOAD_DOC')
const selectedAssetId = ref('')
const importWorkspaceId = ref(1)
const operatorId = ref('')
const importMode = ref('FULL_PIPELINE')
const payloadJson = ref('{}')
const traceId = ref('')
const submitting = ref(false)
const importError = ref(null)
const importResult = ref(null)

const pipelineRecordId = ref('')
const pipelineTraceId = ref('')
const pipelineMode = ref('FULL_PIPELINE')
const pipelineRunning = ref(false)
const pipelineError = ref(null)
const pipelineTaskId = ref(null)
const pipelineStatus = ref('idle')
const progressEvents = ref([])
const progressNote = ref('')
const snapshots = ref([])
const snapshotNotes = ref([])
const smartResult = ref(null)
let progressSource = null

const progressPct = computed(() => {
  const list = progressEvents.value
  if (!list.length) return 0
  const numeric = list.map((item) => Number(item.pct)).filter((n) => Number.isFinite(n))
  return numeric.length ? numeric[numeric.length - 1] : 0
})

onBeforeUnmount(() => {
  if (progressSource) {
    progressSource.close()
    progressSource = null
  }
})

function closeProgress() {
  if (progressSource) {
    progressSource.close()
    progressSource = null
  }
}

async function collectProgress(taskId) {
  progressEvents.value = []
  progressNote.value = ''
  closeProgress()
  await new Promise((resolve) => {
    let settled = false
    const finish = () => {
      if (settled) return
      settled = true
      closeProgress()
      resolve()
    }
    progressSource = subscribeProgress(taskId, {
      onProgress: (event) => {
        progressEvents.value = [...progressEvents.value, event]
        if (Number(event.pct) >= 100) finish()
      },
    })
    setTimeout(finish, 2500)
  })
  if (!progressEvents.value.length) {
    progressNote.value = '流水线同步执行完成，SSE 订阅未捕获到进度事件；以下为持久化步骤快照。'
  }
}

async function loadSnapshots(taskId, mode) {
  snapshots.value = []
  snapshotNotes.value = []
  const results = await Promise.all(
    stepsForMode(mode).map(async (step) => {
      try {
        const data = await getStepSnapshot(taskId, step)
        return { step, data }
      } catch (cause) {
        return { step, error: describeError(cause) }
      }
    }),
  )
  snapshots.value = results.filter((item) => item.data)
  snapshotNotes.value = results
    .filter((item) => item.error)
    .map((item) => `${item.step}: ${item.error.code || '40001'} ${item.error.message}`)
}

async function executePipeline(mode) {
  if (pipelineRunning.value) return
  pipelineError.value = null
  smartResult.value = null
  const recordId = Number(pipelineRecordId.value)
  if (!Number.isInteger(recordId) || recordId <= 0) {
    pipelineError.value = { code: 'VALIDATION', message: '请填写有效的 dataRecordId' }
    return
  }
  pipelineRunning.value = true
  pipelineStatus.value = 'running'
  pipelineTaskId.value = null
  snapshots.value = []
  snapshotNotes.value = []
  progressEvents.value = []
  progressNote.value = ''
  try {
    const payload = { dataRecordId: recordId, traceId: pipelineTraceId.value.trim() || undefined }
    const result = mode === 'CLASSIFY_ONLY'
      ? await runClassifyOnly(payload)
      : await runFullPipeline(payload)
    pipelineTaskId.value = result && result.taskId
    await collectProgress(result.taskId)
    await loadSnapshots(result.taskId, mode)
    pipelineStatus.value = 'done'
  } catch (cause) {
    pipelineError.value = describeError(cause)
    pipelineStatus.value = 'error'
  } finally {
    closeProgress()
    pipelineRunning.value = false
  }
}

async function executeSmartClassify() {
  if (pipelineRunning.value) return
  pipelineError.value = null
  smartResult.value = null
  const recordId = Number(pipelineRecordId.value)
  if (!Number.isInteger(recordId) || recordId <= 0) {
    pipelineError.value = { code: 'VALIDATION', message: '请填写有效的 dataRecordId' }
    return
  }
  pipelineRunning.value = true
  try {
    smartResult.value = await runClassifySmart({
      dataRecordId: recordId,
      traceId: pipelineTraceId.value.trim() || undefined,
    })
  } catch (cause) {
    pipelineError.value = describeError(cause)
  } finally {
    pipelineRunning.value = false
  }
}

const acceptAttr = computed(() =>
  '.png,.jpg,.jpeg,.gif,.webp,.mp4,.mov,.webm,.pdf,.doc,.docx,.xls,.xlsx,.csv,.json,.txt,.md,.zip',
)

const selectedAsset = computed(() =>
  uploadedAssets.value.find((item) => String(item.fileAssetId) === String(selectedAssetId.value)) || null,
)

function formatBytes(raw) {
  const value = Number(raw)
  if (!Number.isFinite(value) || value < 0) return '—'
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`
  return `${(value / (1024 * 1024)).toFixed(2)} MB`
}

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function onFileChange(event) {
  const file = event.target.files && event.target.files[0]
  selectedFile.value = file || null
  uploadError.value = null
}

function syncWorkspaceDefaults() {
  if (importWorkspaceId.value === '' || importWorkspaceId.value === 1) {
    importWorkspaceId.value = workspaceId.value
  }
  if (!operatorId.value && uploaderId.value) {
    operatorId.value = uploaderId.value
  }
}

async function handleUpload() {
  if (uploading.value) return
  if (!selectedFile.value) {
    uploadError.value = { code: 'VALIDATION', message: '请选择要上传的文件' }
    return
  }
  uploading.value = true
  uploadError.value = null
  try {
    const result = await uploadFile({
      file: selectedFile.value,
      workspaceId: workspaceId.value,
      uploaderId: uploaderId.value,
    })
    uploadedAssets.value = [result, ...uploadedAssets.value.filter(
      (item) => item.fileAssetId !== result.fileAssetId,
    )]
    if (!selectedAssetId.value || importSource.value === 'UPLOAD_DOC') {
      selectedAssetId.value = String(result.fileAssetId)
    }
    syncWorkspaceDefaults()
  } catch (cause) {
    uploadError.value = describeError(cause)
  } finally {
    uploading.value = false
  }
}

async function handleGetUrl(asset) {
  const id = asset.fileAssetId
  urlLoading.value = { ...urlLoading.value, [id]: true }
  try {
    const result = await getFileUrl(id, { userId: uploaderId.value || undefined })
    urlResults.value = { ...urlResults.value, [id]: result }
  } catch (cause) {
    uploadError.value = describeError(cause)
  } finally {
    urlLoading.value = { ...urlLoading.value, [id]: false }
  }
}

function pickAsset(asset) {
  importSource.value = 'UPLOAD_DOC'
  selectedAssetId.value = String(asset.fileAssetId)
  syncWorkspaceDefaults()
}

async function handleImport() {
  if (submitting.value) return
  importError.value = null
  importResult.value = null

  const body = {
    workspaceId: Number(importWorkspaceId.value),
    operatorId: operatorId.value === '' ? null : Number(operatorId.value),
    importMode: importMode.value,
    sourceType: importSource.value,
    traceId: traceId.value.trim() || undefined,
  }

  if (importSource.value === 'UPLOAD_DOC') {
    if (!selectedAsset.value) {
      importError.value = { code: 'VALIDATION', message: '请选择已上传的文件或先上传一个文件' }
      return
    }
    body.fileAssetId = selectedAsset.value.fileAssetId
    body.fileName = selectedAsset.value.fileName
    body.mime = selectedAsset.value.mime
    body.sizeBytes = selectedAsset.value.sizeBytes
  } else {
    try {
      const parsed = JSON.parse(payloadJson.value || '{}')
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('JSON 顶层必须是对象')
      }
      body.payloadJson = JSON.stringify(parsed)
    } catch (cause) {
      importError.value = { code: 'VALIDATION', message: `payloadJson 不是合法 JSON 对象：${cause.message}` }
      return
    }
    body.fileName = `结构化导入-${Date.now()}.json`
    body.mime = 'application/json'
    body.sizeBytes = body.payloadJson.length
  }

  submitting.value = true
  try {
    importResult.value = await createImport(body)
    if (importResult.value && importResult.value.dataRecordId !== undefined) {
      pipelineRecordId.value = String(importResult.value.dataRecordId)
    }
  } catch (cause) {
    importError.value = describeError(cause)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <section class="imports-view">
    <header class="page-header">
      <h1 class="page-title">导入与流水线</h1>
      <p class="page-subtitle">上传原文件、登记导入记录、执行流水线并查看 SSE 进度与步骤快照</p>
    </header>

    <div class="imports-grid">
      <section class="card panel" aria-labelledby="upload-title">
        <h2 id="upload-title" class="panel-title">上传原文件</h2>
        <p class="panel-desc">文件写入对象存储并生成 fileAssetId，可用于导入登记复用。</p>

        <div v-if="uploadError" class="error-banner" role="alert">
          <span v-if="uploadError.code" class="error-code font-mono">{{ uploadError.code }}</span>
          <span>{{ uploadError.message }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleUpload">
          <div class="field">
            <label class="field-label" for="upload-file">选择文件</label>
            <input
              id="upload-file"
              class="field-input"
              type="file"
              :accept="acceptAttr"
              :disabled="uploading"
              @change="onFileChange"
            />
          </div>

          <div class="field-row">
            <div class="field">
              <label class="field-label" for="upload-workspace">工作区 ID</label>
              <input
                id="upload-workspace"
                v-model.number="workspaceId"
                class="field-input"
                type="number"
                min="1"
                required
              />
            </div>
            <div class="field">
              <label class="field-label" for="uploader-id">上传者 ID（可空）</label>
              <input
                id="uploader-id"
                v-model="uploaderId"
                class="field-input"
                type="number"
                min="1"
                placeholder="可留空"
              />
            </div>
          </div>

          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="uploading || !selectedFile">
              {{ uploading ? '上传中...' : '上传文件' }}
            </button>
            <span class="form-hint">{{ selectedFile ? `已选：${selectedFile.name}` : '支持常见文档、图片、压缩包与 JSON/CSV' }}</span>
          </div>
        </form>

        <div class="assets-section">
          <h3 class="sub-title">本次上传记录</h3>
          <p v-if="!uploadedAssets.length" class="empty-hint">尚未上传文件，当前会话上传结果会显示在这里。</p>
          <div v-else class="table-scroll">
            <table class="dense-table">
              <thead>
                <tr>
                  <th scope="col">ID</th>
                  <th scope="col">文件名</th>
                  <th scope="col">大小</th>
                  <th scope="col">MIME</th>
                  <th scope="col">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="asset in uploadedAssets" :key="asset.fileAssetId" :class="{ 'row-selected': String(asset.fileAssetId) === selectedAssetId }">
                  <td class="font-mono">{{ asset.fileAssetId }}</td>
                  <td>{{ asset.fileName }}</td>
                  <td class="font-mono">{{ formatBytes(asset.sizeBytes) }}</td>
                  <td class="font-mono">{{ asset.mime || '—' }}</td>
                  <td class="row-actions">
                    <button type="button" class="link-button" @click="pickAsset(asset)">选用</button>
                    <button type="button" class="link-button" :disabled="urlLoading[asset.fileAssetId]" @click="handleGetUrl(asset)">
                      {{ urlLoading[asset.fileAssetId] ? '获取中...' : '下载链接' }}
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
            <div v-for="asset in uploadedAssets" :key="`url-${asset.fileAssetId}`">
              <p v-if="urlResults[asset.fileAssetId]" class="url-result">
                预签名链接（{{ urlResults[asset.fileAssetId].expiresSeconds }} 秒）：
                <a :href="urlResults[asset.fileAssetId].url" target="_blank" rel="noopener noreferrer">
                  打开下载
                </a>
              </p>
            </div>
          </div>
        </div>
      </section>

      <section class="card panel" aria-labelledby="import-title">
        <h2 id="import-title" class="panel-title">导入登记</h2>
        <p class="panel-desc">同事务写入原文件资产、文档、数据记录与导入操作。</p>

        <div v-if="importError" class="error-banner" role="alert">
          <span v-if="importError.code" class="error-code font-mono">{{ importError.code }}</span>
          <span>{{ importError.message }}</span>
        </div>

        <div v-if="importResult" class="success-banner" role="status">
          导入成功：documentId=<span class="font-mono">{{ importResult.documentId ?? 'null' }}</span>，
          dataRecordId=<span class="font-mono">{{ importResult.dataRecordId ?? 'null' }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleImport">
          <fieldset class="mode-fieldset">
            <legend class="field-label">导入来源</legend>
            <label class="radio-label">
              <input v-model="importSource" type="radio" value="UPLOAD_DOC" />
              复用已上传文件
            </label>
            <label class="radio-label">
              <input v-model="importSource" type="radio" value="IMPORT_STRUCT" />
              结构化导入
            </label>
          </fieldset>

          <div v-if="importSource === 'UPLOAD_DOC'" class="field">
            <label class="field-label" for="asset-select">已上传文件</label>
            <select id="asset-select" v-model="selectedAssetId" class="field-input">
              <option value="">请选择 fileAssetId</option>
              <option v-for="asset in uploadedAssets" :key="asset.fileAssetId" :value="String(asset.fileAssetId)">
                #{{ asset.fileAssetId }} {{ asset.fileName }}
              </option>
            </select>
            <p v-if="selectedAsset" class="form-hint">
              将复用 fileName={{ selectedAsset.fileName }}、mime={{ selectedAsset.mime }}、sizeBytes={{ selectedAsset.sizeBytes }}
            </p>
            <p v-else class="form-hint">上传文件后会自动加入此列表，也可直接填写下方 fileAssetId。</p>
            <input
              v-model="selectedAssetId"
              class="field-input field-input--spaced"
              type="number"
              min="1"
              placeholder="或直接输入 fileAssetId"
              aria-label="直接输入 fileAssetId"
            />
          </div>

          <div v-else class="field">
            <label class="field-label" for="payload-json">结构化载荷 JSON</label>
            <textarea
              id="payload-json"
              v-model="payloadJson"
              class="field-input field-textarea"
              rows="5"
              placeholder='{"title":"示例周报","content":"..."}'
            ></textarea>
          </div>

          <div class="field-row">
            <div class="field">
              <label class="field-label" for="import-workspace">工作区 ID</label>
              <input id="import-workspace" v-model.number="importWorkspaceId" class="field-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="operator-id">操作人 ID（可空）</label>
              <input id="operator-id" v-model="operatorId" class="field-input" type="number" min="1" placeholder="可留空" />
            </div>
          </div>

          <div class="field-row">
            <div class="field">
              <label class="field-label" for="import-mode">处理模式</label>
              <select id="import-mode" v-model="importMode" class="field-input">
                <option value="FULL_PIPELINE">FULL_PIPELINE（完整流水线）</option>
                <option value="CLASSIFY_ONLY">CLASSIFY_ONLY（仅分类归档）</option>
              </select>
            </div>
            <div class="field">
              <label class="field-label" for="trace-id">Trace ID（可空）</label>
              <input id="trace-id" v-model="traceId" class="field-input" type="text" placeholder="留空由后端生成" />
            </div>
          </div>

          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="submitting">
              {{ submitting ? '提交中...' : '提交导入登记' }}
            </button>
          </div>
        </form>
      </section>
    </div>

    <section class="card panel" aria-labelledby="pipeline-title">
      <h2 id="pipeline-title" class="panel-title">流水线执行与步骤快照</h2>
      <p class="panel-desc">
        提交导入登记后会自动带入 dataRecordId；执行后订阅 SSE 进度并读取各步骤不可变快照。
      </p>

      <div v-if="pipelineError" class="error-banner" role="alert">
        <span v-if="pipelineError.code" class="error-code font-mono">{{ pipelineError.code }}</span>
        <span>{{ pipelineError.message }}</span>
      </div>

      <form class="stack-form" @submit.prevent="executePipeline(pipelineMode)">
        <div class="field-row">
          <div class="field">
            <label class="field-label" for="pipeline-record">dataRecordId</label>
            <input
              id="pipeline-record"
              v-model="pipelineRecordId"
              class="field-input"
              type="number"
              min="1"
              placeholder="导入登记后自动填入"
              required
            />
          </div>
          <div class="field">
            <label class="field-label" for="pipeline-trace">Trace ID（可空）</label>
            <input
              id="pipeline-trace"
              v-model="pipelineTraceId"
              class="field-input"
              type="text"
              placeholder="留空由后端生成"
            />
          </div>
        </div>

        <div class="form-actions">
          <button
            type="submit"
            class="btn btn-primary"
            :disabled="pipelineRunning"
            @click="pipelineMode = 'FULL_PIPELINE'"
          >
            {{ pipelineRunning ? '执行中...' : '执行完整流水线' }}
          </button>
          <button
            type="button"
            class="btn"
            :disabled="pipelineRunning"
            @click="pipelineMode = 'CLASSIFY_ONLY'; executePipeline('CLASSIFY_ONLY')"
          >
            仅分类归档
          </button>
          <button
            type="button"
            class="btn"
            :disabled="pipelineRunning"
            @click="executeSmartClassify"
          >
            智能分类试探
          </button>
          <span v-if="pipelineTaskId" class="form-hint">
            taskId=<span class="font-mono">{{ pipelineTaskId }}</span> · 状态={{ pipelineStatus }}
          </span>
        </div>
      </form>

      <div v-if="smartResult" class="success-banner" role="status">
        智能分类：categoryId={{ smartResult.categoryId ?? 'null' }}，
        basisType={{ smartResult.basisType ?? 'null' }}，
        confidence={{ smartResult.confidence }}，
        needHuman={{ smartResult.needHuman }}
      </div>

      <div v-if="progressEvents.length" class="progress-section">
        <div class="progress-head">
          <span class="sub-title">SSE 进度</span>
          <span class="font-mono progress-pct">{{ progressPct }}%</span>
        </div>
        <div class="progress-track" role="progressbar" :aria-valuenow="progressPct" aria-valuemin="0" aria-valuemax="100">
          <div class="progress-fill" :style="{ width: `${Math.max(0, Math.min(100, progressPct))}%` }"></div>
        </div>
        <ul class="progress-list">
          <li v-for="(event, index) in progressEvents" :key="index" class="font-mono">
            {{ event.step }} · {{ event.pct !== null && event.pct !== undefined ? `${event.pct}%` : '无百分比' }}
          </li>
        </ul>
      </div>
      <p v-if="progressNote" class="empty-hint">{{ progressNote }}</p>

      <div v-if="snapshots.length" class="snapshots-section">
        <h3 class="sub-title">步骤快照</h3>
        <div class="snapshot-grid">
          <article v-for="item in snapshots" :key="item.step" class="snapshot-card">
            <header class="snapshot-head">
              <strong>{{ item.step }}</strong>
              <span class="font-mono snapshot-key">{{ item.data.snapshotKey }}</span>
            </header>
            <pre class="snapshot-content font-mono">{{ item.data.content }}</pre>
          </article>
        </div>
      </div>
      <ul v-if="snapshotNotes.length" class="snapshot-notes">
        <li v-for="note in snapshotNotes" :key="note" class="empty-hint">{{ note }}</li>
      </ul>
      <p v-if="pipelineStatus === 'done' && !snapshots.length && !snapshotNotes.length" class="empty-hint">
        本次执行未返回步骤快照。
      </p>
    </section>
  </section>
</template>

<style scoped>
.imports-view {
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

.page-subtitle {
  color: var(--color-text-secondary);
  font-size: 13px;
}

.imports-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
  align-items: start;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px;
  min-width: 0;
}

.panel-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 700;
}

.panel-desc,
.empty-hint,
.form-hint {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.sub-title {
  color: var(--color-text);
  font-size: 14px;
  font-weight: 600;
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

.field-input:disabled {
  background: #f1f5f9;
  color: var(--color-text-muted);
  cursor: not-allowed;
}

.field-input--spaced {
  margin-top: 6px;
}

.field-textarea {
  resize: vertical;
  font-family: var(--font-mono);
  font-size: 12px;
}

.mode-fieldset {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin: 0;
  padding: 0;
  border: 0;
}

.radio-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--color-text-secondary);
  font-size: 13px;
  cursor: pointer;
}

.form-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.assets-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 4px;
  border-top: 1px solid var(--color-border);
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

.dense-table th {
  color: var(--color-text-muted);
  font-size: 11px;
  font-weight: 600;
  background: var(--color-background);
}

.dense-table tbody tr:hover {
  background: #f8fafc;
}

.dense-table tr.row-selected {
  background: var(--color-accent-soft);
}

.row-actions {
  display: flex;
  gap: 10px;
}

.link-button {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 500;
}

.link-button:hover:not(:disabled) {
  text-decoration: underline;
}

.link-button:disabled {
  color: var(--color-text-muted);
  cursor: not-allowed;
}

.url-result {
  margin-top: 6px;
  padding: 6px 8px;
  border-radius: var(--radius-md);
  background: var(--color-background);
  color: var(--color-text-secondary);
  font-size: 12px;
  word-break: break-all;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 1023px) {
  .imports-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 639px) {
  .field-row {
    grid-template-columns: minmax(0, 1fr);
  }

  .panel {
    padding: 16px;
  }
}

.progress-section,
.snapshots-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.progress-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.progress-pct {
  color: var(--color-primary);
  font-size: 13px;
  font-weight: 600;
}

.progress-track {
  width: 100%;
  height: 8px;
  border-radius: 999px;
  background: var(--color-border);
  overflow: hidden;
}

.progress-fill {
  height: 100%;
  background: var(--color-primary);
  transition: width var(--transition-base);
}

.progress-list,
.snapshot-notes {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.progress-list li {
  color: var(--color-text-secondary);
  font-size: 12px;
}

.snapshot-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.snapshot-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.snapshot-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--color-text);
  font-size: 13px;
}

.snapshot-key {
  color: var(--color-text-muted);
  font-size: 11px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.snapshot-content {
  max-height: 220px;
  margin: 0;
  overflow: auto;
  color: var(--color-text-secondary);
  font-size: 11px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
}

@media (max-width: 767px) {
  .snapshot-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
