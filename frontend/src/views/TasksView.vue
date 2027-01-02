<script setup>
import { ref } from 'vue'
import {
  createBook,
  createTemplate,
  draftTaskItems,
  getSummary,
  getWeeklyReport,
  publishBook,
  submitReceipt,
  updateProgress,
} from '../api/tasks'
import BaseSelect from '../components/ui/BaseSelect.vue'
import { authStore } from '../stores/auth'

const PUBLISH_MODES = ['BY_PERSON', 'BY_POSITION', 'BY_DEPT']
const PROGRESS_STATUSES = ['TODO', 'DOING', 'DONE', 'BLOCKED']
const publishModeOptions = [
  { value: 'BY_PERSON', label: '按指定用户（填用户编号）' },
  { value: 'BY_POSITION', label: '按岗位（填岗位编号）' },
  { value: 'BY_DEPT', label: '按部门（填部门编号）' },
]
const progressStatusOptions = [
  { value: 'TODO', label: '待开始' },
  { value: 'DOING', label: '进行中' },
  { value: 'DONE', label: '已完成' },
  { value: 'BLOCKED', label: '受阻' },
]
const DATE_PATTERN = /^\d{4}-\d{2}-\d{2}$/
const DUE_SUFFIX_PATTERN = /（建议截止：([^（）]*)）\s*$/
const SAMPLE_ITEMS_JSON =
  '[{"key":"plan","title":"周计划","description":"提交周计划","sort":1,"due_at":"2026-12-27"},' +
  '{"key":"report","title":"周报","description":"提交周报","sort":2,"due_at":"2026-12-31"}]'

function currentUserNo() {
  const user = authStore.user
  if (!user) return ''
  const raw = user.userId ?? user.id
  return raw === null || raw === undefined || raw === '' ? '' : String(raw)
}

const templateName = ref('')
const templateItemsJson = ref(SAMPLE_ITEMS_JSON)
const templateItems = ref([])
const itemsParseError = ref('')
const templateDeptId = ref('')
const templateCreatedBy = ref(currentUserNo())
const templateBusy = ref(false)
const templateError = ref(null)
const templateResult = ref(null)

const draftText = ref('')
const draftItems = ref([])
const draftBusy = ref(false)
const draftError = ref(null)
const draftNotice = ref('')

const bookTemplateId = ref('')
const bookTitle = ref('')
const bookPeriodStart = ref('')
const bookPeriodEnd = ref('')
const bookDeptId = ref('')
const bookCreatorId = ref(currentUserNo())
const bookBusy = ref(false)
const bookError = ref(null)
const bookResult = ref(null)

const publishBookId = ref('')
const publishMode = ref('BY_PERSON')
const publishTargetIds = ref('')
const publishBusy = ref(false)
const publishError = ref(null)
const publishResult = ref(null)

const progressAssignmentId = ref('')
const progressStatus = ref('DOING')
const progressValue = ref('')
const progressBusy = ref(false)
const progressError = ref(null)
const progressResult = ref(null)

const receiptAssignmentId = ref('')
const receiptSubmitterId = ref('')
const receiptContent = ref('')
const receiptAttachmentsJson = ref('[]')
const receiptBusy = ref(false)
const receiptError = ref(null)
const receiptResult = ref(null)

const summaryBookId = ref('')
const summaryBusy = ref(false)
const summaryError = ref(null)
const summaryResult = ref(null)
const reportResult = ref(null)
const reportError = ref(null)
const reportBookId = ref('')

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

function parseTargetIds(raw) {
  const parts = String(raw ?? '')
    .split(/[,\s，]+/)
    .map((item) => item.trim())
    .filter(Boolean)
  if (!parts.length) return null
  const ids = []
  for (const part of parts) {
    const value = parsePositiveInt(part)
    if (value === null) return null
    ids.push(value)
  }
  return ids
}

function parseJsonArray(raw, label) {
  const text = String(raw ?? '').trim()
  if (!text) return { error: `${label}不能为空，需为 JSON 数组` }
  let parsed
  try {
    parsed = JSON.parse(text)
  } catch {
    return { error: `${label}不是合法的 JSON 格式` }
  }
  if (!Array.isArray(parsed)) return { error: `${label}必须是数组格式` }
  return { value: parsed }
}

function splitDueHint(description) {
  const text = description == null ? '' : String(description)
  const match = text.match(DUE_SUFFIX_PATTERN)
  if (!match) return { base: text, dueHint: '' }
  return { base: text.slice(0, match.index).trim(), dueHint: match[1].trim() }
}

function parseItemRows(raw) {
  const text = String(raw ?? '').trim()
  if (!text) return { error: '任务项清单不能为空，至少需要保留一项任务' }
  let parsed
  try {
    parsed = JSON.parse(text)
  } catch {
    return { error: '任务项清单不是合法的 JSON 格式，请检查括号、引号和逗号' }
  }
  if (!Array.isArray(parsed)) return { error: '任务项清单必须是数组格式' }
  const rows = []
  for (let index = 0; index < parsed.length; index += 1) {
    const item = parsed[index]
    if (!item || typeof item !== 'object' || Array.isArray(item)) {
      return { error: `任务项清单第 ${index + 1} 项必须是对象格式` }
    }
    const extra = {}
    Object.keys(item).forEach((field) => {
      if (field !== 'key' && field !== 'title' && field !== 'description' && field !== 'sort') {
        extra[field] = item[field]
      }
    })
    const { base, dueHint } = splitDueHint(item.description)
    rows.push({
      key: item.key === null || item.key === undefined ? '' : String(item.key),
      title: item.title === null || item.title === undefined ? '' : String(item.title),
      description: base,
      dueHint,
      extra,
    })
  }
  return { rows }
}

function serializeItemRows(rows) {
  return rows.map((row, index) => {
    const title = String(row.title ?? '').trim()
    const description = String(row.description ?? '').trim()
    const dueHint = String(row.dueHint ?? '').trim()
    const item = {
      key: row.key || `item-${index + 1}`,
      title,
      description: dueHint ? `${description}（建议截止：${dueHint}）` : description,
      sort: index + 1,
    }
    const extra = row.extra || {}
    Object.keys(extra).forEach((field) => {
      if (!(field in item)) item[field] = extra[field]
    })
    return item
  })
}

function syncJsonFromRows() {
  templateItemsJson.value = JSON.stringify(serializeItemRows(templateItems.value))
  itemsParseError.value = ''
}

function syncRowsFromJson() {
  const result = parseItemRows(templateItemsJson.value)
  if (result.error) {
    itemsParseError.value = result.error
    return false
  }
  itemsParseError.value = ''
  templateItems.value = result.rows
  return true
}

function handleAdvancedItemsInput(event) {
  templateItemsJson.value = event.target.value
  syncRowsFromJson()
}

function nextItemKey() {
  const used = new Set(templateItems.value.map((row) => String(row.key || '')))
  let index = templateItems.value.length + 1
  while (used.has(`item-${index}`)) index += 1
  return `item-${index}`
}

function handleAddItemRow() {
  templateItems.value.push({ key: nextItemKey(), title: '', description: '', dueHint: '', extra: {} })
  syncJsonFromRows()
}

function handleRemoveItemRow(index) {
  templateItems.value.splice(index, 1)
  syncJsonFromRows()
}

function handleMoveItemRow(index, offset) {
  const target = index + offset
  if (target < 0 || target >= templateItems.value.length) return
  const rows = templateItems.value.slice()
  const moved = rows[index]
  rows[index] = rows[target]
  rows[target] = moved
  templateItems.value = rows
  syncJsonFromRows()
}

function handleItemRowInput(row, field, value) {
  row[field] = value
  syncJsonFromRows()
}

syncRowsFromJson()

function validationError(message) {
  return { code: 'VALIDATION', message }
}

async function handleCreateTemplate() {
  if (templateBusy.value) return
  templateError.value = null
  templateResult.value = null
  const name = templateName.value.trim()
  if (!name) {
    templateError.value = validationError('请填写模板名称')
    return
  }
  const items = parseJsonArray(templateItemsJson.value, '任务项清单')
  if (items.error) {
    templateError.value = validationError(items.error)
    return
  }
  const dept = parseOptionalPositiveInt(templateDeptId.value)
  const creator = parseOptionalPositiveInt(templateCreatedBy.value)
  if (!dept.ok || !creator.ok) {
    templateError.value = validationError('部门编号和创建人编号可以留空，填写时必须是正整数')
    return
  }
  templateBusy.value = true
  try {
    templateResult.value = await createTemplate({
      name,
      itemsJson: JSON.stringify(items.value),
      deptId: dept.value,
      createdBy: creator.value,
    })
  } catch (cause) {
    templateError.value = describeError(cause)
  } finally {
    templateBusy.value = false
  }
}

async function handleDraftItems() {
  if (draftBusy.value) return
  draftError.value = null
  draftNotice.value = ''
  const rawText = draftText.value
  const text = rawText.trim()
  if (!text) {
    draftError.value = validationError('请输入要拆解的文字')
    return
  }
  if (rawText.length > 2000) {
    draftError.value = validationError('文字长度不能超过 2000 字')
    return
  }
  draftBusy.value = true
  try {
    const result = await draftTaskItems(text)
    const items = result && Array.isArray(result.items) ? result.items : []
    if (!items.length) {
      draftItems.value = []
      draftError.value = validationError('没有识别到可用的任务项')
      return
    }
    draftItems.value = items.map((item) => ({
      title: item.title ?? '',
      description: item.description ?? '',
      dueHint: item.dueHint ?? '',
    }))
  } catch (cause) {
    draftItems.value = []
    draftError.value = describeError(cause)
  } finally {
    draftBusy.value = false
  }
}

function removeDraftItem(index) {
  draftItems.value.splice(index, 1)
}

function handleApplyDraft() {
  if (!draftItems.value.length) return
  const rows = draftItems.value.map((item, index) => ({
    key: `item-${index + 1}`,
    title: String(item.title ?? '').trim(),
    description: String(item.description ?? '').trim(),
    dueHint: String(item.dueHint ?? '').trim(),
    extra: {},
  }))
  templateItems.value = rows
  syncJsonFromRows()
  draftItems.value = []
  draftText.value = ''
  draftNotice.value = `已应用 ${rows.length} 条任务项到任务项清单，可继续编辑或创建模板`
}

async function handleCreateBook() {
  if (bookBusy.value) return
  bookError.value = null
  bookResult.value = null
  const templateId = parsePositiveInt(bookTemplateId.value)
  const title = bookTitle.value.trim()
  const periodStart = bookPeriodStart.value.trim()
  const periodEnd = bookPeriodEnd.value.trim()
  if (templateId === null) {
    bookError.value = validationError('请填写正确的模板编号（正整数）')
    return
  }
  if (!title) {
    bookError.value = validationError('请填写任务书标题')
    return
  }
  if (!DATE_PATTERN.test(periodStart) || !DATE_PATTERN.test(periodEnd)) {
    bookError.value = validationError('请选择周期开始和周期结束日期，格式为 yyyy-MM-dd')
    return
  }
  if (periodStart > periodEnd) {
    bookError.value = validationError('周期开始日期不能晚于周期结束日期')
    return
  }
  const dept = parseOptionalPositiveInt(bookDeptId.value)
  const creator = parseOptionalPositiveInt(bookCreatorId.value)
  if (!dept.ok || !creator.ok) {
    bookError.value = validationError('部门编号和创建人编号可以留空，填写时必须是正整数')
    return
  }
  bookBusy.value = true
  try {
    const created = await createBook({
      templateId,
      title,
      periodStart,
      periodEnd,
      deptId: dept.value,
      creatorId: creator.value,
    })
    bookResult.value = created
    const createdId =
      created && created.bookId !== undefined && created.bookId !== null
        ? String(created.bookId)
        : created && created.id !== undefined && created.id !== null
          ? String(created.id)
          : ''
    if (createdId && !String(publishBookId.value ?? '').trim()) {
      publishBookId.value = createdId
    }
  } catch (cause) {
    bookError.value = describeError(cause)
  } finally {
    bookBusy.value = false
  }
}

async function handlePublish() {
  if (publishBusy.value) return
  publishError.value = null
  publishResult.value = null
  const bookId = parsePositiveInt(publishBookId.value)
  if (bookId === null) {
    publishError.value = validationError('请填写正确的任务书编号（正整数）')
    return
  }
  if (!PUBLISH_MODES.includes(publishMode.value)) {
    publishError.value = validationError('请选择发布方式')
    return
  }
  const targetIds = parseTargetIds(publishTargetIds.value)
  if (!targetIds) {
    publishError.value = validationError('请填写目标编号，多个编号用逗号或空格分隔，且每个都必须是正整数')
    return
  }
  publishBusy.value = true
  try {
    publishResult.value = await publishBook(bookId, {
      mode: publishMode.value,
      targetIds,
    })
  } catch (cause) {
    publishError.value = describeError(cause)
  } finally {
    publishBusy.value = false
  }
}

async function handleProgress() {
  if (progressBusy.value) return
  progressError.value = null
  progressResult.value = null
  const assignmentId = parsePositiveInt(progressAssignmentId.value)
  if (assignmentId === null) {
    progressError.value = validationError('请填写正确的任务分派编号（正整数）')
    return
  }
  if (!PROGRESS_STATUSES.includes(progressStatus.value)) {
    progressError.value = validationError('请选择任务状态')
    return
  }
  const progressText = String(progressValue.value ?? '').trim()
  if (!/^\d+$/.test(progressText)) {
    progressError.value = validationError('进度百分比必须是 0 到 100 之间的整数')
    return
  }
  const progress = Number(progressText)
  if (!Number.isInteger(progress) || progress < 0 || progress > 100) {
    progressError.value = validationError('进度百分比必须是 0 到 100 之间的整数')
    return
  }
  progressBusy.value = true
  try {
    progressResult.value = await updateProgress(assignmentId, {
      status: progressStatus.value,
      progress,
    })
  } catch (cause) {
    progressError.value = describeError(cause)
  } finally {
    progressBusy.value = false
  }
}

async function handleReceipt() {
  if (receiptBusy.value) return
  receiptError.value = null
  receiptResult.value = null
  const assignmentId = parsePositiveInt(receiptAssignmentId.value)
  if (assignmentId === null) {
    receiptError.value = validationError('请填写正确的任务分派编号（正整数）')
    return
  }
  const submitter = parseOptionalPositiveInt(receiptSubmitterId.value)
  if (!submitter.ok) {
    receiptError.value = validationError('提交人编号可以留空，填写时必须是正整数')
    return
  }
  const content = receiptContent.value.trim()
  if (!content) {
    receiptError.value = validationError('请填写回执内容')
    return
  }
  const attachments = parseJsonArray(receiptAttachmentsJson.value, '附件列表')
  if (attachments.error) {
    receiptError.value = validationError(attachments.error)
    return
  }
  receiptBusy.value = true
  try {
    receiptResult.value = await submitReceipt(assignmentId, {
      submitterId: submitter.value,
      content,
      attachmentsJson: JSON.stringify(attachments.value),
    })
  } catch (cause) {
    receiptError.value = describeError(cause)
  } finally {
    receiptBusy.value = false
  }
}

async function handleSummary() {
  if (summaryBusy.value) return
  summaryError.value = null
  reportError.value = null
  summaryResult.value = null
  reportResult.value = null
  reportBookId.value = ''
  const bookId = parsePositiveInt(summaryBookId.value)
  if (bookId === null) {
    summaryError.value = validationError('请填写正确的任务书编号（正整数）')
    return
  }
  summaryBusy.value = true
  try {
    summaryResult.value = await getSummary(bookId)
  } catch (cause) {
    summaryError.value = describeError(cause)
    summaryBusy.value = false
    return
  }
  try {
    const report = await getWeeklyReport(bookId)
    reportResult.value = typeof report === 'string' ? report : JSON.stringify(report, null, 2)
    reportBookId.value = String(bookId)
  } catch (cause) {
    reportError.value = describeError(cause)
  } finally {
    summaryBusy.value = false
  }
}

function receiptRows(summary) {
  const source = summary && summary.receiptSummary ? summary.receiptSummary : {}
  const rows = []
  Object.keys(source).forEach((assigneeId) => {
    const texts = Array.isArray(source[assigneeId]) ? source[assigneeId] : [source[assigneeId]]
    texts.forEach((text, index) => {
      rows.push({ assigneeId, index, text })
    })
  })
  return rows
}

function formatRate(value) {
  const number = Number(value)
  if (!Number.isFinite(number)) return '—'
  return `${(number * 100).toFixed(2)}%`
}

function handleDownloadReport() {
  if (!reportResult.value) return
  const blob = new Blob([reportResult.value], { type: 'text/markdown;charset=UTF-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `周报-${reportBookId.value || 'task'}.md`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}
</script>

<template>
  <section class="tasks-view">
    <header class="page-header">
      <h1 class="page-title">任务书</h1>
      <p class="page-subtitle">
        创建任务书模板、生成并发布任务书、更新任务进度与提交回执，还能查看汇总并下载周报
      </p>
    </header>

    <div class="two-col">
      <section class="card panel" aria-labelledby="template-title">
        <h2 id="template-title" class="panel-title">任务书模板</h2>
        <p class="panel-desc">
          填写模板名称和任务项清单，保存后可以重复用来创建任务书；也可以粘贴一段工作安排，让助手帮你拆成任务项。
        </p>

        <div v-if="templateError" class="error-banner" role="alert">
          <span v-if="templateError.code" class="error-code font-mono">{{ templateError.code }}</span>
          <span>{{ templateError.message }}</span>
        </div>
        <div v-if="templateResult" class="success-banner" role="status">
          模板已创建，编号 <span class="font-mono">{{ templateResult.id }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleCreateTemplate">
          <div class="field">
            <label class="field-label" for="tpl-name">模板名称</label>
            <input
              id="tpl-name"
              v-model="templateName"
              class="field-input"
              type="text"
              required
              aria-label="任务书模板名称"
            />
          </div>
          <div class="field">
            <div class="items-head">
              <span class="field-label">任务项清单</span>
              <button type="button" class="btn" @click="handleAddItemRow">添加一项</button>
            </div>
            <p class="form-hint">
              每一行是一条任务项，可填写任务标题、说明和建议截止时间，支持添加、删除和调整顺序。
            </p>
            <div v-if="itemsParseError" class="error-banner" role="alert">
              <span>{{ itemsParseError }}</span>
            </div>
            <p v-if="!templateItems.length" class="empty-hint">还没有任务项，点击“添加一项”开始填写。</p>
            <div v-else class="table-scroll">
              <table class="dense-table item-table">
                <thead>
                  <tr>
                    <th>序号</th>
                    <th>任务标题</th>
                    <th>说明</th>
                    <th>建议截止</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(row, index) in templateItems" :key="index">
                    <td class="font-mono">{{ index + 1 }}</td>
                    <td>
                      <input
                        class="field-input"
                        type="text"
                        :value="row.title"
                        :aria-label="`第 ${index + 1} 项任务标题`"
                        @input="handleItemRowInput(row, 'title', $event.target.value)"
                      />
                    </td>
                    <td>
                      <input
                        class="field-input"
                        type="text"
                        :value="row.description"
                        :aria-label="`第 ${index + 1} 项任务说明`"
                        @input="handleItemRowInput(row, 'description', $event.target.value)"
                      />
                    </td>
                    <td>
                      <input
                        class="field-input"
                        type="text"
                        :value="row.dueHint"
                        :aria-label="`第 ${index + 1} 项建议截止`"
                        placeholder="可空，如 3月15日"
                        @input="handleItemRowInput(row, 'dueHint', $event.target.value)"
                      />
                    </td>
                    <td class="row-actions">
                      <button
                        type="button"
                        class="btn btn-sm"
                        :disabled="index === 0"
                        @click="handleMoveItemRow(index, -1)"
                      >
                        上移
                      </button>
                      <button
                        type="button"
                        class="btn btn-sm"
                        :disabled="index === templateItems.length - 1"
                        @click="handleMoveItemRow(index, 1)"
                      >
                        下移
                      </button>
                      <button
                        type="button"
                        class="btn btn-sm"
                        @click="handleRemoveItemRow(index)"
                      >
                        删除本行
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <details class="advanced-box">
              <summary>高级：直接编辑 JSON</summary>
              <div class="field">
                <label class="field-label" for="tpl-items">任务项 JSON</label>
                <textarea
                  id="tpl-items"
                  :value="templateItemsJson"
                  class="field-input field-textarea font-mono"
                  rows="6"
                  aria-label="模板任务项 JSON 数组"
                  @input="handleAdvancedItemsInput"
                ></textarea>
              </div>
            </details>
          </div>
          <div class="draft-panel">
            <h3 class="sub-title">智能拆解</h3>
            <div class="field">
              <label class="field-label" for="tpl-draft-text">粘贴工作安排</label>
              <textarea
                id="tpl-draft-text"
                v-model="draftText"
                class="field-input field-textarea"
                rows="4"
                maxlength="2000"
                placeholder="粘贴一段工作安排，例如：1. 3月15日前提交报销单；2. 本周五完成周报"
                aria-label="待拆解的工作安排文字"
              ></textarea>
            </div>
            <div v-if="draftError" class="error-banner" role="alert">
              <span v-if="draftError.code" class="error-code font-mono">{{ draftError.code }}</span>
              <span>{{ draftError.message }}</span>
            </div>
            <div class="form-actions">
              <button
                type="button"
                class="btn"
                :disabled="draftBusy"
                @click="handleDraftItems"
              >
                {{ draftBusy ? '拆解中...' : '智能拆解' }}
              </button>
            </div>
            <ul v-if="draftItems.length" class="draft-list">
              <li v-for="(item, index) in draftItems" :key="index" class="draft-item">
                <div class="draft-fields">
                  <div class="field">
                    <label class="field-label" :for="`tpl-draft-title-${index}`">标题</label>
                    <input
                      :id="`tpl-draft-title-${index}`"
                      v-model="item.title"
                      class="field-input"
                      type="text"
                    />
                  </div>
                  <div class="field">
                    <label class="field-label" :for="`tpl-draft-desc-${index}`">说明</label>
                    <input
                      :id="`tpl-draft-desc-${index}`"
                      v-model="item.description"
                      class="field-input"
                      type="text"
                    />
                  </div>
                  <div class="field">
                    <label class="field-label" :for="`tpl-draft-due-${index}`">建议截止</label>
                    <input
                      :id="`tpl-draft-due-${index}`"
                      v-model="item.dueHint"
                      class="field-input"
                      type="text"
                      placeholder="可空，如 3月15日 / 本周五"
                    />
                  </div>
                </div>
                <button type="button" class="btn" @click="removeDraftItem(index)">删除</button>
              </li>
            </ul>
            <div v-if="draftItems.length" class="form-actions">
              <button type="button" class="btn btn-primary" @click="handleApplyDraft">
                应用到任务项清单
              </button>
            </div>
            <div v-if="draftNotice" class="success-banner" role="status">{{ draftNotice }}</div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="tpl-dept">适用部门编号（可空）</label>
              <input id="tpl-dept" v-model="templateDeptId" class="field-input" type="number" min="1" />
            </div>
            <div class="field">
              <label class="field-label" for="tpl-creator">创建人编号（可空）</label>
              <input
                id="tpl-creator"
                v-model="templateCreatedBy"
                class="field-input"
                type="number"
                min="1"
              />
            </div>
          </div>
          <p class="form-hint">创建人编号已自动填入当前登录用户的编号，可以修改或清空。</p>
          <div class="form-actions">
            <button
              type="submit"
              class="btn btn-primary"
              :disabled="templateBusy || Boolean(itemsParseError)"
            >
              {{ templateBusy ? '提交中...' : '创建模板' }}
            </button>
          </div>
        </form>
      </section>

      <section class="card panel" aria-labelledby="book-title">
        <h2 id="book-title" class="panel-title">创建任务书</h2>
        <p class="panel-desc">
          选择一个已创建的模板，填写任务书标题和起止日期，系统会据此生成一份草稿任务书。
        </p>

        <div v-if="bookError" class="error-banner" role="alert">
          <span v-if="bookError.code" class="error-code font-mono">{{ bookError.code }}</span>
          <span>{{ bookError.message }}</span>
        </div>
        <div v-if="bookResult" class="success-banner" role="status">
          任务书已创建，编号 <span class="font-mono">{{ bookResult.bookId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleCreateBook">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="book-tpl">选择模板</label>
              <input
                id="book-tpl"
                v-model="bookTemplateId"
                class="field-input"
                type="number"
                min="1"
                required
                aria-label="模板编号"
              />
              <p class="form-hint">填模板创建成功后返回的编号</p>
            </div>
            <div class="field">
              <label class="field-label" for="book-title-input">任务书标题</label>
              <input
                id="book-title-input"
                v-model="bookTitle"
                class="field-input"
                type="text"
                required
                aria-label="任务书标题"
              />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="book-start">周期开始</label>
              <input
                id="book-start"
                v-model="bookPeriodStart"
                class="field-input"
                type="date"
                required
                aria-label="任务书周期开始日"
              />
            </div>
            <div class="field">
              <label class="field-label" for="book-end">周期结束</label>
              <input
                id="book-end"
                v-model="bookPeriodEnd"
                class="field-input"
                type="date"
                required
                aria-label="任务书周期结束日"
              />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="book-dept">适用部门编号（可空）</label>
              <input id="book-dept" v-model="bookDeptId" class="field-input" type="number" min="1" />
            </div>
            <div class="field">
              <label class="field-label" for="book-creator">创建人编号（可空）</label>
              <input
                id="book-creator"
                v-model="bookCreatorId"
                class="field-input"
                type="number"
                min="1"
              />
            </div>
          </div>
          <p class="form-hint">创建人编号已自动填入当前登录用户的编号，可以修改或清空。</p>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="bookBusy">
              {{ bookBusy ? '提交中...' : '创建任务书' }}
            </button>
          </div>
        </form>
      </section>
    </div>

    <section class="card panel" aria-labelledby="publish-title">
      <h2 id="publish-title" class="panel-title">发布任务书</h2>
      <p class="panel-desc">
        把草稿任务书发给指定用户、岗位或部门，系统会为每个人生成待办任务并发送通知；已发布的任务书不能重复发布。
      </p>

      <div v-if="publishError" class="error-banner" role="alert">
        <span v-if="publishError.code" class="error-code font-mono">{{ publishError.code }}</span>
        <span>{{ publishError.message }}</span>
      </div>
      <div v-if="publishResult" class="publish-result" role="status">
        <dl class="meta-grid">
          <div class="meta-item"><dt>任务书编号</dt><dd class="font-mono">{{ publishResult.bookId }}</dd></div>
          <div class="meta-item"><dt>状态</dt><dd class="font-mono">{{ publishResult.status }}</dd></div>
          <div class="meta-item">
            <dt>目标用户数</dt>
            <dd class="font-mono">{{ publishResult.targetUserCount }}</dd>
          </div>
          <div class="meta-item">
            <dt>生成任务数</dt>
            <dd class="font-mono">{{ publishResult.assignmentCount }}</dd>
          </div>
          <div class="meta-item">
            <dt>发送通知数</dt>
            <dd class="font-mono">{{ publishResult.notificationCount }}</dd>
          </div>
        </dl>
        <p class="form-hint">
          如需继续更新进度或提交回执，请使用系统消息里给出的任务编号，或在下方填入任务分派编号。
        </p>
      </div>

      <form class="stack-form" @submit.prevent="handlePublish">
        <div class="field-row">
          <div class="field">
            <label class="field-label" for="publish-book">任务书编号</label>
            <input
              id="publish-book"
              v-model="publishBookId"
              class="field-input"
              type="number"
              min="1"
              required
              aria-label="待发布任务书编号"
            />
          </div>
          <div class="field">
            <label class="field-label" for="publish-mode">发布方式</label>
            <BaseSelect id="publish-mode" v-model="publishMode" :options="publishModeOptions" />
          </div>
        </div>
        <div class="field">
          <label class="field-label" for="publish-targets">目标编号列表（逗号或空格分隔）</label>
          <input
            id="publish-targets"
            v-model="publishTargetIds"
            class="field-input"
            type="text"
            required
            aria-label="发布目标编号列表"
          />
        </div>
        <div class="form-actions">
          <button type="submit" class="btn btn-primary" :disabled="publishBusy">
            {{ publishBusy ? '发布中...' : '发布任务书' }}
          </button>
        </div>
      </form>
    </section>

    <div class="two-col">
      <section class="card panel" aria-labelledby="progress-title">
        <h2 id="progress-title" class="panel-title">进度更新</h2>
        <p class="panel-desc">
          填写任务分派编号，汇报当前状态和完成百分比，负责人就能随时看到进展。
        </p>

        <div v-if="progressError" class="error-banner" role="alert">
          <span v-if="progressError.code" class="error-code font-mono">{{ progressError.code }}</span>
          <span>{{ progressError.message }}</span>
        </div>
        <div v-if="progressResult" class="success-banner" role="status">
          进度已更新：任务分派编号 <span class="font-mono">{{ progressResult.assignmentId }}</span>，状态
          <span class="font-mono">{{ progressResult.status }}</span>，进度
          <span class="font-mono">{{ progressResult.progress }}</span>%
        </div>

        <form class="stack-form" @submit.prevent="handleProgress">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="progress-assignment">任务分派编号</label>
              <input
                id="progress-assignment"
                v-model="progressAssignmentId"
                class="field-input"
                type="number"
                min="1"
                required
                aria-label="任务分派编号"
              />
            </div>
            <div class="field">
              <label class="field-label" for="progress-status">状态</label>
              <BaseSelect id="progress-status" v-model="progressStatus" :options="progressStatusOptions" />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="progress-value">进度百分比（0-100）</label>
            <input
              id="progress-value"
              v-model="progressValue"
              class="field-input"
              type="number"
              min="0"
              max="100"
              required
              aria-label="任务进度百分比"
            />
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="progressBusy">
              {{ progressBusy ? '提交中...' : '更新进度' }}
            </button>
          </div>
        </form>
      </section>

      <section class="card panel" aria-labelledby="receipt-title">
        <h2 id="receipt-title" class="panel-title">提交回执</h2>
        <p class="panel-desc">
          填写任务分派编号和完成情况说明，可以附上相关文件，作为任务完成的凭证提交。
        </p>

        <div v-if="receiptError" class="error-banner" role="alert">
          <span v-if="receiptError.code" class="error-code font-mono">{{ receiptError.code }}</span>
          <span>{{ receiptError.message }}</span>
        </div>
        <div v-if="receiptResult" class="success-banner" role="status">
          回执已提交，回执编号 <span class="font-mono">{{ receiptResult.receiptId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleReceipt">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="receipt-assignment">任务分派编号</label>
              <input
                id="receipt-assignment"
                v-model="receiptAssignmentId"
                class="field-input"
                type="number"
                min="1"
                required
                aria-label="回执对应任务分派编号"
              />
            </div>
            <div class="field">
              <label class="field-label" for="receipt-submitter">提交人编号（可空）</label>
              <input
                id="receipt-submitter"
                v-model="receiptSubmitterId"
                class="field-input"
                type="number"
                min="1"
              />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="receipt-content">回执内容</label>
            <textarea
              id="receipt-content"
              v-model="receiptContent"
              class="field-input field-textarea"
              rows="3"
              required
              aria-label="回执内容"
            ></textarea>
          </div>
          <details class="advanced-box">
            <summary>高级：附件列表（JSON 数组）</summary>
            <div class="field">
              <label class="field-label" for="receipt-attachments">附件列表</label>
              <input
                id="receipt-attachments"
                v-model="receiptAttachmentsJson"
                class="field-input font-mono"
                type="text"
                aria-label="回执附件 JSON 数组"
              />
              <p class="form-hint">
                每项可以是文件编号数字，或形如 {"fileAssetId": 文件编号} 的对象；没有附件时填 []。
              </p>
            </div>
          </details>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="receiptBusy">
              {{ receiptBusy ? '提交中...' : '提交回执' }}
            </button>
          </div>
        </form>
      </section>
    </div>

    <section class="card panel" aria-labelledby="summary-title">
      <h2 id="summary-title" class="panel-title">汇总与周报</h2>
      <p class="panel-desc">
        输入任务书编号，查看完成情况汇总和回执摘要，并可以直接下载 Markdown 格式的周报。
      </p>

      <div v-if="summaryError" class="error-banner" role="alert">
        <span v-if="summaryError.code" class="error-code font-mono">{{ summaryError.code }}</span>
        <span>{{ summaryError.message }}</span>
      </div>

      <form class="query-bar" @submit.prevent="handleSummary">
        <div class="field">
          <label class="field-label" for="summary-book">任务书编号</label>
          <input
            id="summary-book"
            v-model="summaryBookId"
            class="field-input field-input--compact"
            type="number"
            min="1"
            required
            aria-label="汇总任务书编号"
          />
        </div>
        <div class="form-actions">
          <button type="submit" class="btn btn-primary" :disabled="summaryBusy">
            {{ summaryBusy ? '查询中...' : '查询汇总与周报' }}
          </button>
        </div>
      </form>

      <div v-if="summaryResult" class="summary-result" role="status">
        <dl class="meta-grid">
          <div class="meta-item"><dt>任务总数</dt><dd class="font-mono">{{ summaryResult.total }}</dd></div>
          <div class="meta-item">
            <dt>已完成</dt>
            <dd class="font-mono">{{ summaryResult.doneCount }}</dd>
          </div>
          <div class="meta-item">
            <dt>完成率</dt>
            <dd class="font-mono">{{ formatRate(summaryResult.completionRate) }}</dd>
          </div>
          <div class="meta-item">
            <dt>逾期数</dt>
            <dd class="font-mono">{{ summaryResult.overdueCount }}</dd>
          </div>
        </dl>

        <h3 class="sub-title">回执摘要</h3>
        <p v-if="!receiptRows(summaryResult).length" class="empty-hint">暂无回执记录</p>
        <div v-else class="table-scroll">
          <table class="dense-table">
            <thead>
              <tr>
                <th>处理人编号</th>
                <th>序号</th>
                <th>回执文本</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in receiptRows(summaryResult)" :key="`${row.assigneeId}-${row.index}`">
                <td class="font-mono">{{ row.assigneeId }}</td>
                <td class="font-mono">{{ row.index + 1 }}</td>
                <td>{{ row.text }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <div v-if="reportError" class="error-banner" role="alert">
        <span v-if="reportError.code" class="error-code font-mono">{{ reportError.code }}</span>
        <span>周报导出失败：{{ reportError.message }}</span>
      </div>
      <div v-if="reportResult" class="report-result">
        <div class="report-header">
          <h3 class="sub-title">周报 Markdown（任务书编号 {{ reportBookId }}）</h3>
          <div class="form-actions">
            <span class="form-hint">可直接下载提交</span>
            <button type="button" class="btn" @click="handleDownloadReport">下载 Markdown</button>
          </div>
        </div>
        <pre class="report-text font-mono">{{ reportResult }}</pre>
      </div>
    </section>
  </section>
</template>

<style scoped>
.tasks-view {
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

.sub-title {
  color: var(--color-text);
  font-size: 14px;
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

.field-textarea {
  min-height: 120px;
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

.query-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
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

.publish-result,
.summary-result,
.report-result {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  min-width: 0;
}

.meta-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px 12px;
  margin: 0;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.meta-item dt {
  color: var(--color-text-muted);
  font-size: 11px;
}

.meta-item dd {
  margin: 0;
  color: var(--color-text);
  font-size: 12px;
  word-break: break-word;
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

.dense-table td:last-child {
  white-space: normal;
  word-break: break-word;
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

.report-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.report-text {
  margin: 0;
  max-height: 320px;
  overflow: auto;
  padding: 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

.draft-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.draft-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.draft-item {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
}

.draft-fields {
  display: grid;
  flex: 1;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  min-width: 0;
}

.items-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.item-table td {
  vertical-align: middle;
  white-space: normal;
}

.item-table td .field-input {
  min-height: 34px;
  padding: 6px 10px;
  font-size: 13px;
}

.item-table td:nth-child(2) .field-input,
.item-table td:nth-child(3) .field-input {
  min-width: 130px;
}

.item-table td:nth-child(4) .field-input {
  min-width: 110px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.btn-sm {
  min-height: 30px;
  padding: 4px 10px;
  font-size: 12px;
}

.advanced-box {
  margin-top: 8px;
  padding: 8px 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.advanced-box summary {
  cursor: pointer;
  color: var(--color-text-muted);
  font-size: 12px;
  font-weight: 600;
}

.advanced-box[open] summary {
  margin-bottom: 10px;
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
  .field-row,
  .meta-grid,
  .draft-fields {
    grid-template-columns: minmax(0, 1fr);
  }

  .draft-item {
    flex-direction: column;
    align-items: stretch;
  }

  .field-input--compact {
    width: 100%;
  }

  .panel {
    padding: 16px;
  }
}
</style>
