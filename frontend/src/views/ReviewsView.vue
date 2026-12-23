<script setup>
import { onMounted, ref } from 'vue'
import { approveAgent, listReviews, submitReview } from '../api/reviews'

const statusFilter = ref('PENDING')
const items = ref([])
const loading = ref(false)
const listError = ref(null)
const selectedId = ref(null)
const humanPayload = ref('{"decision":"人工改判","note":""}')
const correctedCategoryId = ref('')
const ruleExpr = ref('')
const actionBusy = ref(false)
const actionError = ref(null)
const actionResult = ref(null)

const selectedItem = () => items.value.find((item) => item.id === selectedId.value) || null

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

async function loadList() {
  loading.value = true
  listError.value = null
  try {
    items.value = await listReviews(statusFilter.value)
    if (!items.value.some((item) => item.id === selectedId.value)) {
      selectedId.value = null
    }
  } catch (cause) {
    listError.value = describeError(cause)
    items.value = []
  } finally {
    loading.value = false
  }
}

function selectItem(item) {
  selectedId.value = item.id
  actionError.value = null
  actionResult.value = null
}

function validateJson(text, label) {
  if (!text || !text.trim()) return null
  try {
    const parsed = JSON.parse(text)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new Error('顶层必须是 JSON 对象')
    }
    return JSON.stringify(parsed)
  } catch (cause) {
    throw new Error(`${label} 不是合法 JSON 对象：${cause.message}`)
  }
}

async function handleSubmit() {
  if (actionBusy.value || !selectedId.value) return
  actionError.value = null
  actionResult.value = null
  let payload
  let rule
  try {
    payload = validateJson(humanPayload.value, 'humanPayload')
    if (payload === null) throw new Error('humanPayload 不能为空')
    rule = validateJson(ruleExpr.value, 'ruleExpr')
  } catch (cause) {
    actionError.value = { code: 'VALIDATION', message: cause.message }
    return
  }
  const body = {
    humanPayload: payload,
    correctedCategoryId:
      correctedCategoryId.value === '' ? null : Number(correctedCategoryId.value),
    ruleExpr: rule,
  }
  actionBusy.value = true
  try {
    actionResult.value = await submitReview(selectedId.value, body)
    await loadList()
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    actionBusy.value = false
  }
}

async function handleApprove() {
  if (actionBusy.value || !selectedId.value) return
  actionError.value = null
  actionResult.value = null
  actionBusy.value = true
  try {
    actionResult.value = await approveAgent(selectedId.value)
    await loadList()
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    actionBusy.value = false
  }
}

onMounted(loadList)
</script>

<template>
  <section class="reviews-view">
    <header class="page-header">
      <h1 class="page-title">人工复核队列</h1>
      <p class="page-subtitle">查看待复核条目，提交人工改判或采纳 Agent 建议，结果回流评测集</p>
    </header>

    <div class="toolbar card">
      <div class="field">
        <label class="field-label" for="review-status">状态筛选</label>
        <select
          id="review-status"
          v-model="statusFilter"
          class="field-input field-input--compact"
          @change="loadList"
        >
          <option value="PENDING">PENDING（待复核）</option>
          <option value="HANDLED">HANDLED（已改判）</option>
          <option value="APPROVED">APPROVED（已采纳 Agent）</option>
        </select>
      </div>
      <button type="button" class="btn" :disabled="loading" @click="loadList">
        {{ loading ? '刷新中...' : '刷新列表' }}
      </button>
      <span class="form-hint">共 {{ items.length }} 条</span>
    </div>

    <div v-if="listError" class="error-banner" role="alert">
      <span v-if="listError.code" class="error-code font-mono">{{ listError.code }}</span>
      <span>{{ listError.message }}</span>
    </div>

    <div v-if="actionError" class="error-banner" role="alert">
      <span v-if="actionError.code" class="error-code font-mono">{{ actionError.code }}</span>
      <span>{{ actionError.message }}</span>
    </div>

    <div v-if="actionResult" class="success-banner" role="status">
      处理成功：status={{ actionResult.status }}，
      evalDatasetId={{ actionResult.evalDatasetId ?? 'null' }}
    </div>

    <section class="card panel" aria-labelledby="review-list-title">
      <h2 id="review-list-title" class="panel-title">复核列表</h2>
      <p v-if="!loading && !items.length" class="empty-hint">当前状态下暂无复核条目。</p>
      <div v-else class="table-scroll">
        <table class="dense-table">
          <thead>
            <tr>
              <th scope="col">ID</th>
              <th scope="col">documentId</th>
              <th scope="col">dataRecordId</th>
              <th scope="col">reason</th>
              <th scope="col">status</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="item in items"
              :key="item.id"
              :class="{ 'row-selected': item.id === selectedId }"
            >
              <td class="font-mono">{{ item.id }}</td>
              <td class="font-mono">{{ item.documentId ?? '—' }}</td>
              <td class="font-mono">{{ item.dataRecordId ?? '—' }}</td>
              <td class="font-mono">{{ item.reason }}</td>
              <td><span class="status-badge">{{ item.status }}</span></td>
              <td class="row-actions">
                <button
                  v-if="item.status === 'PENDING'"
                  type="button"
                  class="link-button"
                  @click="selectItem(item)"
                >
                  选择处理
                </button>
                <span v-else class="form-hint">已结束</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section class="card panel" aria-labelledby="review-action-title">
      <h2 id="review-action-title" class="panel-title">复核处理</h2>
      <p v-if="!selectedId" class="empty-hint">请从上方 PENDING 列表中选择一条复核单。</p>

      <template v-else>
        <p class="panel-desc">
          当前复核单 <span class="font-mono">#{{ selectedId }}</span>
          <template v-if="selectedItem()">
            · dataRecordId=<span class="font-mono">{{ selectedItem().dataRecordId ?? '—' }}</span>
            · reason=<span class="font-mono">{{ selectedItem().reason }}</span>
          </template>
        </p>

        <div class="action-grid">
          <form class="stack-form" @submit.prevent="handleSubmit">
            <h3 class="sub-title">人工改判</h3>
            <div class="field">
              <label class="field-label" for="human-payload">humanPayload（JSON 对象）</label>
              <textarea
                id="human-payload"
                v-model="humanPayload"
                class="field-input field-textarea"
                rows="4"
                placeholder='{"decision":"人工改判"}'
              ></textarea>
            </div>
            <div class="field-row">
              <div class="field">
                <label class="field-label" for="corrected-category">correctedCategoryId（可空）</label>
                <input
                  id="corrected-category"
                  v-model="correctedCategoryId"
                  class="field-input"
                  type="number"
                  min="1"
                  placeholder="留空则不改类目"
                />
              </div>
              <div class="field">
                <label class="field-label" for="rule-expr">ruleExpr（JSON 对象，可空）</label>
                <input
                  id="rule-expr"
                  v-model="ruleExpr"
                  class="field-input"
                  type="text"
                  placeholder='{"contains": "周报"}'
                />
              </div>
            </div>
            <div class="form-actions">
              <button type="submit" class="btn btn-primary" :disabled="actionBusy">
                {{ actionBusy ? '提交中...' : '提交人工改判' }}
              </button>
            </div>
          </form>

          <div class="stack-form approve-panel">
            <h3 class="sub-title">采纳 Agent 建议</h3>
            <p class="panel-desc">
              将复核单状态置为 APPROVED，不写入评测集。适用于确认 Agent 分类或校验结果正确的场景。
            </p>
            <div class="form-actions">
              <button type="button" class="btn" :disabled="actionBusy" @click="handleApprove">
                采纳 Agent 结果
              </button>
            </div>
          </div>
        </div>
      </template>
    </section>
  </section>
</template>

<style scoped>
.reviews-view {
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

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  padding: 14px 16px;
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

.sub-title {
  color: var(--color-text);
  font-size: 14px;
  font-weight: 600;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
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

.field-input--compact {
  width: 240px;
}

.field-input:hover {
  border-color: var(--color-text-muted);
}

.field-input:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.field-textarea {
  resize: vertical;
  font-family: var(--font-mono);
  font-size: 12px;
}

.field-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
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

.status-badge {
  display: inline-block;
  padding: 2px 8px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  color: var(--color-text-secondary);
  font-size: 11px;
  font-family: var(--font-mono);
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

.action-grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
  gap: 20px;
  align-items: start;
}

.stack-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.approve-panel {
  padding: 16px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.form-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.font-mono {
  font-family: var(--font-mono);
}

@media (max-width: 900px) {
  .action-grid {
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
