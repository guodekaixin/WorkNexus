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

const PUBLISH_MODES = ['BY_PERSON', 'BY_POSITION', 'BY_DEPT']
const PROGRESS_STATUSES = ['TODO', 'DOING', 'DONE', 'BLOCKED']
const DATE_PATTERN = /^\d{4}-\d{2}-\d{2}$/
const SAMPLE_ITEMS_JSON =
  '[{"key":"plan","title":"周计划","description":"提交周计划","sort":1,"due_at":"2026-12-27"},' +
  '{"key":"report","title":"周报","description":"提交周报","sort":2,"due_at":"2026-12-31"}]'

const templateName = ref('')
const templateItemsJson = ref(SAMPLE_ITEMS_JSON)
const templateDeptId = ref('')
const templateCreatedBy = ref('')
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
const bookCreatorId = ref('')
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
  if (!text) return { error: `${label} 不能为空，需为 JSON 数组` }
  let parsed
  try {
    parsed = JSON.parse(text)
  } catch {
    return { error: `${label} 不是合法 JSON` }
  }
  if (!Array.isArray(parsed)) return { error: `${label} 必须是 JSON 数组` }
  return { value: parsed }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

async function handleCreateTemplate() {
  if (templateBusy.value) return
  templateError.value = null
  templateResult.value = null
  const name = templateName.value.trim()
  if (!name) {
    templateError.value = validationError('name 不能为空')
    return
  }
  const items = parseJsonArray(templateItemsJson.value, 'itemsJson')
  if (items.error) {
    templateError.value = validationError(items.error)
    return
  }
  const dept = parseOptionalPositiveInt(templateDeptId.value)
  const creator = parseOptionalPositiveInt(templateCreatedBy.value)
  if (!dept.ok || !creator.ok) {
    templateError.value = validationError('deptId、createdBy 可空，填写时必须为正整数')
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
  const items = draftItems.value.map((item, index) => {
    const title = String(item.title ?? '').trim()
    const description = String(item.description ?? '').trim()
    const dueHint = String(item.dueHint ?? '').trim()
    return {
      key: `item-${index + 1}`,
      title,
      description: dueHint ? `${description}（建议截止：${dueHint}）` : description,
    }
  })
  templateItemsJson.value = JSON.stringify(items)
  draftItems.value = []
  draftText.value = ''
  draftNotice.value = `已应用 ${items.length} 条任务项到 itemsJson，可继续编辑或创建模板`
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
    bookError.value = validationError('templateId 必须为正整数')
    return
  }
  if (!title) {
    bookError.value = validationError('title 不能为空')
    return
  }
  if (!DATE_PATTERN.test(periodStart) || !DATE_PATTERN.test(periodEnd)) {
    bookError.value = validationError('periodStart、periodEnd 格式必须为 yyyy-MM-dd')
    return
  }
  if (periodStart > periodEnd) {
    bookError.value = validationError('periodStart 不能晚于 periodEnd')
    return
  }
  const dept = parseOptionalPositiveInt(bookDeptId.value)
  const creator = parseOptionalPositiveInt(bookCreatorId.value)
  if (!dept.ok || !creator.ok) {
    bookError.value = validationError('deptId、creatorId 可空，填写时必须为正整数')
    return
  }
  bookBusy.value = true
  try {
    bookResult.value = await createBook({
      templateId,
      title,
      periodStart,
      periodEnd,
      deptId: dept.value,
      creatorId: creator.value,
    })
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
    publishError.value = validationError('bookId 必须为正整数')
    return
  }
  if (!PUBLISH_MODES.includes(publishMode.value)) {
    publishError.value = validationError('mode 只能是 BY_PERSON / BY_POSITION / BY_DEPT')
    return
  }
  const targetIds = parseTargetIds(publishTargetIds.value)
  if (!targetIds) {
    publishError.value = validationError('targetIds 非空，且每项必须为正整数')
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
    progressError.value = validationError('assignmentId 必须为正整数')
    return
  }
  if (!PROGRESS_STATUSES.includes(progressStatus.value)) {
    progressError.value = validationError('status 只能是 TODO / DOING / DONE / BLOCKED')
    return
  }
  const progressText = String(progressValue.value ?? '').trim()
  if (!/^\d+$/.test(progressText)) {
    progressError.value = validationError('progress 必须为 0-100 的整数')
    return
  }
  const progress = Number(progressText)
  if (!Number.isInteger(progress) || progress < 0 || progress > 100) {
    progressError.value = validationError('progress 必须为 0-100 的整数')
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
    receiptError.value = validationError('assignmentId 必须为正整数')
    return
  }
  const submitter = parseOptionalPositiveInt(receiptSubmitterId.value)
  if (!submitter.ok) {
    receiptError.value = validationError('submitterId 可空，填写时必须为正整数')
    return
  }
  const content = receiptContent.value.trim()
  if (!content) {
    receiptError.value = validationError('content 不能为空')
    return
  }
  const attachments = parseJsonArray(receiptAttachmentsJson.value, 'attachmentsJson')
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
    summaryError.value = validationError('bookId 必须为正整数')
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
        任务书模板、创建与发布、任务进度更新、回执提交、汇总与 Markdown 周报导出
      </p>
    </header>

    <div class="two-col">
      <section class="card panel" aria-labelledby="template-title">
        <h2 id="template-title" class="panel-title">任务书模板</h2>
        <p class="panel-desc">
          填写模板名称与任务项列表；可以先粘贴一段文字，让助手帮你拆解成条目。
        </p>

        <div v-if="templateError" class="error-banner" role="alert">
          <span v-if="templateError.code" class="error-code font-mono">{{ templateError.code }}</span>
          <span>{{ templateError.message }}</span>
        </div>
        <div v-if="templateResult" class="success-banner" role="status">
          模板已创建：id=<span class="font-mono">{{ templateResult.id }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleCreateTemplate">
          <div class="field">
            <label class="field-label" for="tpl-name">name</label>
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
            <label class="field-label" for="tpl-items">itemsJson</label>
            <textarea
              id="tpl-items"
              v-model="templateItemsJson"
              class="field-input field-textarea font-mono"
              rows="6"
              required
              aria-label="模板任务项 JSON 数组"
            ></textarea>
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
                应用到任务项
              </button>
            </div>
            <div v-if="draftNotice" class="success-banner" role="status">{{ draftNotice }}</div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="tpl-dept">deptId（可空）</label>
              <input id="tpl-dept" v-model="templateDeptId" class="field-input" type="number" min="1" />
            </div>
            <div class="field">
              <label class="field-label" for="tpl-creator">createdBy（可空）</label>
              <input
                id="tpl-creator"
                v-model="templateCreatedBy"
                class="field-input"
                type="number"
                min="1"
              />
            </div>
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="templateBusy">
              {{ templateBusy ? '提交中...' : '创建模板' }}
            </button>
          </div>
        </form>
      </section>

      <section class="card panel" aria-labelledby="book-title">
        <h2 id="book-title" class="panel-title">创建任务书</h2>
        <p class="panel-desc">
          POST /api/tasks/task-books：按模板生成 DRAFT 任务书与任务项，返回 bookId。
        </p>

        <div v-if="bookError" class="error-banner" role="alert">
          <span v-if="bookError.code" class="error-code font-mono">{{ bookError.code }}</span>
          <span>{{ bookError.message }}</span>
        </div>
        <div v-if="bookResult" class="success-banner" role="status">
          任务书已创建：bookId=<span class="font-mono">{{ bookResult.bookId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleCreateBook">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="book-tpl">templateId</label>
              <input
                id="book-tpl"
                v-model="bookTemplateId"
                class="field-input"
                type="number"
                min="1"
                required
                aria-label="模板 ID"
              />
            </div>
            <div class="field">
              <label class="field-label" for="book-title-input">title</label>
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
              <label class="field-label" for="book-start">periodStart</label>
              <input
                id="book-start"
                v-model="bookPeriodStart"
                class="field-input"
                type="text"
                required
                aria-label="任务书周期开始日 yyyy-MM-dd"
              />
            </div>
            <div class="field">
              <label class="field-label" for="book-end">periodEnd</label>
              <input
                id="book-end"
                v-model="bookPeriodEnd"
                class="field-input"
                type="text"
                required
                aria-label="任务书周期结束日 yyyy-MM-dd"
              />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="book-dept">deptId（可空）</label>
              <input id="book-dept" v-model="bookDeptId" class="field-input" type="number" min="1" />
            </div>
            <div class="field">
              <label class="field-label" for="book-creator">creatorId（可空）</label>
              <input
                id="book-creator"
                v-model="bookCreatorId"
                class="field-input"
                type="number"
                min="1"
              />
            </div>
          </div>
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
        POST /api/tasks/task-books/{id}/publish：仅 DRAFT 可发布，按人/岗位/部门解析目标用户并生成任务项与
        TASK_PUBLISHED 通知。
      </p>

      <div v-if="publishError" class="error-banner" role="alert">
        <span v-if="publishError.code" class="error-code font-mono">{{ publishError.code }}</span>
        <span>{{ publishError.message }}</span>
      </div>
      <div v-if="publishResult" class="publish-result" role="status">
        <dl class="meta-grid">
          <div class="meta-item"><dt>bookId</dt><dd class="font-mono">{{ publishResult.bookId }}</dd></div>
          <div class="meta-item"><dt>status</dt><dd class="font-mono">{{ publishResult.status }}</dd></div>
          <div class="meta-item">
            <dt>targetUserCount</dt>
            <dd class="font-mono">{{ publishResult.targetUserCount }}</dd>
          </div>
          <div class="meta-item">
            <dt>assignmentCount</dt>
            <dd class="font-mono">{{ publishResult.assignmentCount }}</dd>
          </div>
          <div class="meta-item">
            <dt>notificationCount</dt>
            <dd class="font-mono">{{ publishResult.notificationCount }}</dd>
          </div>
        </dl>
        <p class="form-hint">
          发布响应不含 assignmentId。请执行
          <code class="font-mono"
            >SELECT id FROM task_assignment WHERE task_book_id = {{ publishResult.bookId }}</code
          >
          查询后填入下方「进度更新」或「回执提交」表单。
        </p>
      </div>

      <form class="stack-form" @submit.prevent="handlePublish">
        <div class="field-row">
          <div class="field">
            <label class="field-label" for="publish-book">bookId</label>
            <input
              id="publish-book"
              v-model="publishBookId"
              class="field-input"
              type="number"
              min="1"
              required
              aria-label="待发布任务书 ID"
            />
          </div>
          <div class="field">
            <label class="field-label" for="publish-mode">mode</label>
            <select id="publish-mode" v-model="publishMode" class="field-input">
              <option value="BY_PERSON">BY_PERSON（按人，targetIds 为用户 ID）</option>
              <option value="BY_POSITION">BY_POSITION（按岗位，targetIds 为 positionId）</option>
              <option value="BY_DEPT">BY_DEPT（按部门，targetIds 为 deptId）</option>
            </select>
          </div>
        </div>
        <div class="field">
          <label class="field-label" for="publish-targets">targetIds（逗号或空格分隔）</label>
          <input
            id="publish-targets"
            v-model="publishTargetIds"
            class="field-input"
            type="text"
            required
            aria-label="发布目标 ID 列表"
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
          PUT /api/tasks/assignments/{id}/progress：status 为 TODO/DOING/DONE/BLOCKED，progress 为 0-100
          整数。
        </p>

        <div v-if="progressError" class="error-banner" role="alert">
          <span v-if="progressError.code" class="error-code font-mono">{{ progressError.code }}</span>
          <span>{{ progressError.message }}</span>
        </div>
        <div v-if="progressResult" class="success-banner" role="status">
          assignmentId=<span class="font-mono">{{ progressResult.assignmentId }}</span>，status=<span
            class="font-mono"
            >{{ progressResult.status }}</span
          >，progress=<span class="font-mono">{{ progressResult.progress }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleProgress">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="progress-assignment">assignmentId</label>
              <input
                id="progress-assignment"
                v-model="progressAssignmentId"
                class="field-input"
                type="number"
                min="1"
                required
                aria-label="任务分派 ID"
              />
            </div>
            <div class="field">
              <label class="field-label" for="progress-status">status</label>
              <select id="progress-status" v-model="progressStatus" class="field-input">
                <option value="TODO">TODO</option>
                <option value="DOING">DOING</option>
                <option value="DONE">DONE</option>
                <option value="BLOCKED">BLOCKED</option>
              </select>
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="progress-value">progress（0-100）</label>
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
          POST /api/tasks/assignments/{id}/receipt：attachmentsJson 必须为 JSON 数组，元素可为 fileAssetId
          数字或 {"fileAssetId": 数字}；空数组传 []。
        </p>

        <div v-if="receiptError" class="error-banner" role="alert">
          <span v-if="receiptError.code" class="error-code font-mono">{{ receiptError.code }}</span>
          <span>{{ receiptError.message }}</span>
        </div>
        <div v-if="receiptResult" class="success-banner" role="status">
          回执已提交：receiptId=<span class="font-mono">{{ receiptResult.receiptId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleReceipt">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="receipt-assignment">assignmentId</label>
              <input
                id="receipt-assignment"
                v-model="receiptAssignmentId"
                class="field-input"
                type="number"
                min="1"
                required
                aria-label="回执对应任务分派 ID"
              />
            </div>
            <div class="field">
              <label class="field-label" for="receipt-submitter">submitterId（可空）</label>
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
            <label class="field-label" for="receipt-content">content</label>
            <textarea
              id="receipt-content"
              v-model="receiptContent"
              class="field-input field-textarea"
              rows="3"
              required
              aria-label="回执内容"
            ></textarea>
          </div>
          <div class="field">
            <label class="field-label" for="receipt-attachments">attachmentsJson</label>
            <input
              id="receipt-attachments"
              v-model="receiptAttachmentsJson"
              class="field-input font-mono"
              type="text"
              required
              aria-label="回执附件 JSON 数组"
            />
          </div>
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
        GET /api/tasks/task-books/{id}/summary 与 /weekly-report：展示汇总指标、回执摘要与 Markdown 周报原文。
      </p>

      <div v-if="summaryError" class="error-banner" role="alert">
        <span v-if="summaryError.code" class="error-code font-mono">{{ summaryError.code }}</span>
        <span>{{ summaryError.message }}</span>
      </div>

      <form class="query-bar" @submit.prevent="handleSummary">
        <div class="field">
          <label class="field-label" for="summary-book">bookId</label>
          <input
            id="summary-book"
            v-model="summaryBookId"
            class="field-input field-input--compact"
            type="number"
            min="1"
            required
            aria-label="汇总任务书 ID"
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
          <div class="meta-item"><dt>total</dt><dd class="font-mono">{{ summaryResult.total }}</dd></div>
          <div class="meta-item">
            <dt>doneCount</dt>
            <dd class="font-mono">{{ summaryResult.doneCount }}</dd>
          </div>
          <div class="meta-item">
            <dt>completionRate</dt>
            <dd class="font-mono">{{ formatRate(summaryResult.completionRate) }}</dd>
          </div>
          <div class="meta-item">
            <dt>overdueCount</dt>
            <dd class="font-mono">{{ summaryResult.overdueCount }}</dd>
          </div>
        </dl>

        <h3 class="sub-title">回执摘要（receiptSummary）</h3>
        <p v-if="!receiptRows(summaryResult).length" class="empty-hint">暂无回执记录</p>
        <div v-else class="table-scroll">
          <table class="dense-table">
            <thead>
              <tr>
                <th>assigneeId</th>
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
          <h3 class="sub-title">周报 Markdown（bookId={{ reportBookId }}）</h3>
          <button type="button" class="btn" @click="handleDownloadReport">下载 Markdown</button>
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
