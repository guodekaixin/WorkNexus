<script setup>
import { ref } from 'vue'
import { listAuditLogs, recordCrossScopeRead } from '../api/audit'

const qTraceId = ref('')
const qOperatorId = ref('')
const qTargetType = ref('')
const qTargetId = ref('')
const qLimit = ref('50')
const qBusy = ref(false)
const qError = ref(null)
const qResult = ref([])
const qLoaded = ref(false)

const csOperatorId = ref('')
const csTargetType = ref('')
const csTargetId = ref('')
const csDataScope = ref('')
const csPurpose = ref('')
const csBusy = ref(false)
const csError = ref(null)
const csResult = ref(null)

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function parsePositiveInt(raw) {
  const text = String(raw ?? '').trim()
  if (!/^\d+$/.test(text)) return null
  const value = Number(text)
  return Number.isSafeInteger(value) && value > 0 ? value : null
}

function parseOptionalPositiveInt(raw) {
  const text = String(raw ?? '').trim()
  if (!text) return { ok: true, value: null }
  const value = parsePositiveInt(text)
  return value === null ? { ok: false, value: null } : { ok: true, value }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

async function handleQuery() {
  if (qBusy.value) return
  qError.value = null
  const operator = parseOptionalPositiveInt(qOperatorId.value)
  if (!operator.ok) {
    qError.value = validationError('operatorId 可空，填写时必须为正整数')
    return
  }
  const target = parseOptionalPositiveInt(qTargetId.value)
  if (!target.ok) {
    qError.value = validationError('targetId 可空，填写时必须为正整数')
    return
  }
  const limitText = String(qLimit.value ?? '').trim()
  let limit = null
  if (limitText) {
    if (!/^\d+$/.test(limitText)) {
      qError.value = validationError('limit 必须是 1-200 的整数')
      return
    }
    limit = Number(limitText)
    if (!Number.isInteger(limit) || limit < 1 || limit > 200) {
      qError.value = validationError('limit 必须是 1-200 的整数')
      return
    }
  }
  const params = {}
  const traceId = qTraceId.value.trim()
  const targetType = qTargetType.value.trim()
  if (traceId) params.traceId = traceId
  if (operator.value !== null) params.operatorId = operator.value
  if (targetType) params.targetType = targetType
  if (target.value !== null) params.targetId = target.value
  if (limit !== null) params.limit = limit
  qBusy.value = true
  try {
    const data = await listAuditLogs(params)
    qResult.value = Array.isArray(data) ? data : []
    qLoaded.value = true
  } catch (cause) {
    qError.value = describeError(cause)
  } finally {
    qBusy.value = false
  }
}

async function handleRecord() {
  if (csBusy.value) return
  csError.value = null
  csResult.value = null
  const operatorId = parsePositiveInt(csOperatorId.value)
  const targetId = parsePositiveInt(csTargetId.value)
  const targetType = csTargetType.value.trim()
  const dataScope = csDataScope.value.trim()
  const purpose = csPurpose.value.trim()
  if (operatorId === null || targetId === null) {
    csError.value = validationError('operatorId、targetId 必须为正整数')
    return
  }
  if (!targetType || !dataScope || !purpose) {
    csError.value = validationError('targetType、dataScope、purpose 不能为空')
    return
  }
  csBusy.value = true
  try {
    csResult.value = await recordCrossScopeRead({
      operatorId,
      targetType,
      targetId,
      dataScope,
      purpose,
    })
  } catch (cause) {
    csError.value = describeError(cause)
  } finally {
    csBusy.value = false
  }
}
</script>

<template>
  <section class="audit-view">
    <header class="page-header">
      <h1 class="page-title">审计</h1>
      <p class="page-subtitle">审计日志条件查询与跨范围读取登记</p>
    </header>

    <div class="two-col">
      <section class="card panel" aria-labelledby="audit-query-title">
        <h2 id="audit-query-title" class="panel-title">审计日志查询</h2>
        <p class="panel-desc">
          GET /api/audit-logs：按 traceId / operatorId / targetType / targetId 过滤，limit 默认 50（范围
          1-200），按 id 倒序返回。
        </p>

        <div v-if="qError" class="error-banner" role="alert">
          <span v-if="qError.code" class="error-code font-mono">{{ qError.code }}</span>
          <span>{{ qError.message }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleQuery">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="q-trace">traceId（可空）</label>
              <input id="q-trace" v-model="qTraceId" class="field-input font-mono" type="text" />
            </div>
            <div class="field">
              <label class="field-label" for="q-operator">operatorId（可空）</label>
              <input id="q-operator" v-model="qOperatorId" class="field-input" type="number" min="1" />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="q-type">targetType（可空）</label>
              <input id="q-type" v-model="qTargetType" class="field-input" type="text" />
            </div>
            <div class="field">
              <label class="field-label" for="q-target">targetId（可空）</label>
              <input id="q-target" v-model="qTargetId" class="field-input" type="number" min="1" />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="q-limit">limit（1-200，默认 50）</label>
            <input id="q-limit" v-model="qLimit" class="field-input field-input--compact" type="number" min="1" max="200" />
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="qBusy">
              {{ qBusy ? '查询中...' : '查询审计日志' }}
            </button>
            <span v-if="qLoaded" class="form-hint">共 {{ qResult.length }} 条</span>
          </div>
        </form>

        <p v-if="qLoaded && !qResult.length" class="empty-hint">没有匹配的审计日志</p>
        <div v-else-if="qResult.length" class="table-scroll">
          <table class="dense-table">
            <thead>
              <tr>
                <th>id</th>
                <th>operatorId</th>
                <th>action</th>
                <th>targetType</th>
                <th>targetId</th>
                <th>dataScope</th>
                <th>purpose</th>
                <th>traceId</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in qResult" :key="row.id">
                <td class="font-mono">{{ row.id }}</td>
                <td class="font-mono">{{ row.operatorId ?? '—' }}</td>
                <td class="font-mono">{{ row.action }}</td>
                <td class="font-mono">{{ row.targetType ?? '—' }}</td>
                <td class="font-mono">{{ row.targetId ?? '—' }}</td>
                <td class="font-mono">{{ row.dataScope ?? '—' }}</td>
                <td class="cell-wrap">{{ row.purpose ?? '—' }}</td>
                <td class="font-mono">{{ row.traceId ?? '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="empty-hint">填写条件后点击「查询审计日志」。</p>
      </section>

      <section class="card panel" aria-labelledby="cross-title">
        <h2 id="cross-title" class="panel-title">跨范围读取登记</h2>
        <p class="panel-desc">
          POST /api/audit-logs/cross-scope-read：写入 action=CROSS_SCOPE_READ 审计；purpose 必填，参数错误返回 400
          {"error": "..."}。
        </p>

        <div v-if="csError" class="error-banner" role="alert">
          <span v-if="csError.code" class="error-code font-mono">{{ csError.code }}</span>
          <span>{{ csError.message }}</span>
        </div>
        <div v-if="csResult" class="success-banner" role="status">
          已登记：id=<span class="font-mono">{{ csResult.id }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleRecord">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="cs-operator">operatorId</label>
              <input id="cs-operator" v-model="csOperatorId" class="field-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="cs-type">targetType</label>
              <input id="cs-type" v-model="csTargetType" class="field-input" type="text" required />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="cs-target">targetId</label>
              <input id="cs-target" v-model="csTargetId" class="field-input" type="number" min="1" required />
            </div>
            <div class="field">
              <label class="field-label" for="cs-scope">dataScope</label>
              <input id="cs-scope" v-model="csDataScope" class="field-input" type="text" required />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="cs-purpose">purpose</label>
            <textarea
              id="cs-purpose"
              v-model="csPurpose"
              class="field-input field-textarea"
              rows="3"
              required
              aria-label="跨范围读取用途"
            ></textarea>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="csBusy">
              {{ csBusy ? '提交中...' : '登记跨范围读取' }}
            </button>
          </div>
        </form>
      </section>
    </div>
  </section>
</template>

<style scoped>
.audit-view {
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
.empty-hint,
.form-hint {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
  align-items: start;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
  min-width: 0;
}

.panel-title {
  color: var(--color-text);
  font-size: 16px;
  font-weight: 700;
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

.field-textarea {
  min-height: 84px;
  resize: vertical;
  line-height: 1.5;
}

.field-input--compact {
  width: 180px;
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
  min-width: 120px;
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

@media (max-width: 1023px) {
  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 639px) {
  .field-row {
    grid-template-columns: minmax(0, 1fr);
  }

  .field-input--compact {
    width: 100%;
  }

  .panel {
    padding: 16px;
  }
}
</style>
