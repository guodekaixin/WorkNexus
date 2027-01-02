<script setup>
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { authStore } from '../stores/auth'
import { getStepSnapshot } from '../api/pipeline'
import { uploadFile } from '../api/imports'
import {
  acceptResult,
  ask,
  createSession,
  getCategories,
  getResultSteps,
  getSession,
  getTools,
  listSessions,
  ragAsk,
  rejectResult,
  reviseResult,
  submitWork,
} from '../api/assistant'
import BaseSelect from '../components/ui/BaseSelect.vue'

const MAX_INPUT_LENGTH = 10000
const MAX_CATEGORY_NAME_LENGTH = 64
const THOUGHT_LIMIT = 120

const RESULT_STATUS_LABELS = {
  PENDING_CONFIRM: '待确认',
  CONFIRMED: '已采纳',
  REVISED: '已改判',
  REJECTED: '已驳回',
  FAILED: '处理失败',
}
const RESULT_STATUS_CLASSES = {
  PENDING_CONFIRM: 'result-status--pending',
  CONFIRMED: 'result-status--confirmed',
  REVISED: 'result-status--revised',
  REJECTED: 'result-status--rejected',
  FAILED: 'result-status--failed',
}
const SOURCE_LABELS = {
  VECTOR: '向量',
  LEXICAL: '词法',
}
const STEP_LABELS = {
  PARSE: '解析',
  RECONSTRUCT: '重构',
  VALIDATE: '校验',
  CLASSIFY: '分类',
  ARCHIVE: '归档',
  OCR: '文字识别',
  AGENT_RECONSTRUCTING: '智能重构',
  VALIDATING: '校验',
  CLASSIFYING: '分类',
  ARCHIVING: '归档',
}
const STATUS_LABELS = {
  PENDING: '待处理',
  QUEUED: '排队中',
  WAITING: '等待中',
  RUNNING: '运行中',
  IN_PROGRESS: '运行中',
  PARSING: '解析中',
  AGENT_RECONSTRUCTING: '智能重构中',
  VALIDATING: '校验中',
  CLASSIFYING: '分类中',
  AGENT_HANDLING: '智能补救中',
  ARCHIVED: '已归档',
  DONE: '已完成',
  SUCCESS: '成功',
  FAILED: '失败',
  ERROR: '异常',
  MANUAL_REVIEW: '待人工复核',
  ESCALATED: '已升级处理',
  CANCELLED: '已取消',
  CANCELED: '已取消',
  SKIPPED: '已跳过',
  TIMEOUT: '已超时',
  PENDING_CONFIRM: '待确认',
  CONFIRMED: '已采纳',
  REVISED: '已改判',
  REJECTED: '已驳回',
  APPROVED: '已通过',
  TODO: '待开始',
  DOING: '进行中',
  BLOCKED: '受阻',
  ACTIVE: '生效中',
  DISABLED: '已停用',
}

function stepNameText(name) {
  return STEP_LABELS[name] || name || '-'
}

function statusText(status) {
  return STATUS_LABELS[status] || status || '-'
}

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

function resultStatusText(status) {
  return RESULT_STATUS_LABELS[status] || status || '-'
}

function resultStatusClass(status) {
  return RESULT_STATUS_CLASSES[status] || 'result-status--rejected'
}

function sourceText(source) {
  return SOURCE_LABELS[source] || source || '-'
}

function formatScore(score) {
  const value = Number(score)
  return Number.isFinite(value) ? value.toFixed(2) : '-'
}

function formatConfidence(value) {
  if (value === null || value === undefined || value === '') return '-'
  const num = Number(value)
  return Number.isFinite(num) ? num.toFixed(2) : String(value)
}

function formatTime(value) {
  if (value === null || value === undefined || value === '') return '-'
  const text = String(value).replace('T', ' ')
  const match = text.match(/^(\d{4})-(\d{2})-(\d{2})[ ](\d{2}):(\d{2})/)
  if (match) return `${match[2]}-${match[3]} ${match[4]}:${match[5]}`
  return text.replace(/\.\d+$/, '')
}

function formatDuration(value) {
  if (value === null || value === undefined || value === '') return '-'
  const num = Number(value)
  if (!Number.isFinite(num)) return String(value)
  return `${num} 毫秒`
}

function truncateText(value, limit) {
  if (value === null || value === undefined) return ''
  const text = String(value)
  return text.length > limit ? `${text.slice(0, limit)}...` : text
}

function hasCitations(message) {
  return Boolean(message && Array.isArray(message.citations) && message.citations.length > 0)
}

// Page header tools tag
const toolsCount = ref(0)

async function loadTools() {
  if (!authStore.isAuthenticated) return
  try {
    const data = await getTools()
    const count = Number(data && data.count)
    if (Number.isFinite(count) && count >= 0) {
      toolsCount.value = Math.floor(count)
    } else if (data && Array.isArray(data.tools)) {
      toolsCount.value = data.tools.length
    }
  } catch {
    toolsCount.value = 0
  }
}

// Session list
const sessions = ref([])
const sessionsLoading = ref(false)
const sessionsError = ref(null)
const creatingSession = ref(false)
const currentSessionId = ref(null)

const sessionOptions = computed(() => {
  if (!sessions.value.length) {
    return [{ value: '', label: '暂无会话' }]
  }
  return sessions.value.map((item) => ({
    value: item.id,
    label: `${item.title || '新会话'} · ${formatTime(item.updatedAt || item.createdAt)}`,
  }))
})

async function loadSessions(silent = false) {
  if (!silent) {
    sessionsLoading.value = true
    sessionsError.value = null
  }
  try {
    const data = await listSessions()
    sessions.value = Array.isArray(data) ? data : []
    sessionsError.value = null
  } catch {
    if (!silent) {
      sessions.value = []
      sessionsError.value = '会话加载失败'
    }
  } finally {
    if (!silent) sessionsLoading.value = false
  }
}

// Current session detail
const sessionDetail = ref(null)
const detailLoading = ref(false)
const detailError = ref(null)
let detailRequestId = 0

const messages = computed(() => {
  if (!sessionDetail.value || !Array.isArray(sessionDetail.value.messages)) return []
  return sessionDetail.value.messages
})

const resultsById = computed(() => {
  const map = {}
  const results = sessionDetail.value && Array.isArray(sessionDetail.value.results)
    ? sessionDetail.value.results
    : []
  results.forEach((item) => {
    if (item && item.resultId !== undefined && item.resultId !== null) {
      map[String(item.resultId)] = item
    }
  })
  return map
})

const timeline = computed(() =>
  messages.value.map((message) => ({
    message,
    result:
      message && message.kind === 'RESULT'
        ? resultsById.value[String(message.resultId)] || null
        : null,
  })),
)

const filteredOutMap = reactive({})

function filteredOutFor(message) {
  if (!message || message.id === undefined || message.id === null) return 0
  const value = filteredOutMap[message.id]
  return value ? Number(value) : 0
}

const messageScroll = ref(null)

watch(
  () => timeline.value.length,
  async () => {
    await nextTick()
    if (messageScroll.value) {
      messageScroll.value.scrollTop = messageScroll.value.scrollHeight
    }
  },
)

async function loadSessionDetail(id) {
  if (id === null || id === undefined) return
  const requestId = ++detailRequestId
  detailLoading.value = true
  detailError.value = null
  try {
    const data = await getSession(id)
    if (requestId !== detailRequestId) return
    sessionDetail.value = data
    const results = data && Array.isArray(data.results) ? data.results : []
    const needsCategoryLookup = results.some(
      (item) =>
        item &&
        item.status === 'REVISED' &&
        item.finalCategoryId !== null &&
        item.finalCategoryId !== undefined,
    )
    if (needsCategoryLookup && !categoriesLoaded.value && !categoriesLoading.value) {
      loadCategories()
    }
  } catch (cause) {
    if (requestId !== detailRequestId) return
    sessionDetail.value = null
    detailError.value = describeError(cause)
  } finally {
    if (requestId === detailRequestId) detailLoading.value = false
  }
}

function closeInlinePanels() {
  reviseOpenId.value = null
  rejectOpenId.value = null
}

async function selectSession(id) {
  if (id === null || id === undefined) return
  currentSessionId.value = id
  closeInlinePanels()
  actionError.value = null
  sessionDetail.value = null
  await loadSessionDetail(id)
}

function handleSessionSelect(selected) {
  let raw = selected
  if (raw && typeof raw === 'object' && 'target' in raw) {
    raw = raw.target ? raw.target.value : ''
  }
  if (raw === '' || raw === null || raw === undefined) return
  const num = Number(raw)
  selectSession(Number.isFinite(num) ? num : raw)
}

// Auth guard (demo mode has no token, so it is treated as not logged in)
const authNotice = ref('')

function ensureLogin() {
  if (authStore.isAuthenticated) return true
  authNotice.value = '请先登录后再使用助手'
  return false
}

async function ensureSessionId() {
  if (currentSessionId.value !== null && currentSessionId.value !== undefined) {
    return currentSessionId.value
  }
  const created = await createSession({})
  const id = created && created.id
  if (id === undefined || id === null) {
    throw new Error('创建会话失败')
  }
  currentSessionId.value = id
  await loadSessions(true)
  return id
}

async function createNewSession() {
  if (!ensureLogin()) return
  if (creatingSession.value) return
  creatingSession.value = true
  actionError.value = null
  try {
    const created = await createSession({})
    const id = created && created.id
    if (id === undefined || id === null) {
      throw new Error('创建会话失败')
    }
    await loadSessions(true)
    await selectSession(id)
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    creatingSession.value = false
  }
}

// Composer and actions
const inputText = ref('')
const asking = ref(false)
const submitting = ref(false)
const uploading = ref(false)
const actionError = ref(null)
const fileInput = ref(null)
const askMode = ref('work')
const ragBusy = ref(false)
const ragResult = ref(null)
const ragError = ref(null)

const canAsk = computed(() =>
  Boolean(inputText.value.trim()) && (askMode.value === 'rag' ? !ragBusy.value : !asking.value),
)
const canSubmit = computed(() => Boolean(inputText.value.trim()) && !submitting.value)

async function runAsk(sessionId, content) {
  if (asking.value) return
  asking.value = true
  actionError.value = null
  try {
    const response = await ask(sessionId, content)
    const replyMessages =
      response && Array.isArray(response.messages) ? response.messages : []
    const reply =
      replyMessages.find((item) => item && item.role === 'ASSISTANT') ||
      replyMessages[replyMessages.length - 1]
    if (reply && reply.id !== undefined && reply.id !== null) {
      const filtered = Number(response && response.filteredOut)
      if (Number.isFinite(filtered) && filtered > 0) {
        filteredOutMap[reply.id] = Math.floor(filtered)
      }
    }
    inputText.value = ''
    await loadSessionDetail(sessionId)
    await loadSessions(true)
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    asking.value = false
  }
}

async function handleAsk() {
  if (!ensureLogin()) return
  if (asking.value) return
  const content = inputText.value.trim()
  if (!content) return
  if (content.length > MAX_INPUT_LENGTH) {
    actionError.value = validationError('输入内容不能超过 10000 个字符')
    return
  }
  let sessionId
  try {
    sessionId = await ensureSessionId()
  } catch (cause) {
    actionError.value = describeError(cause)
    return
  }
  await runAsk(sessionId, content)
}

async function handleRagAsk() {
  if (!ensureLogin()) return
  if (ragBusy.value) return
  const question = inputText.value.trim()
  if (!question) return
  if (question.length > MAX_INPUT_LENGTH) {
    ragError.value = validationError('输入内容不能超过 10000 个字符')
    return
  }
  ragBusy.value = true
  ragError.value = null
  try {
    const result = await ragAsk(question)
    ragResult.value = result
    inputText.value = ''
  } catch (cause) {
    ragError.value = describeError(cause)
  } finally {
    ragBusy.value = false
  }
}

async function handleSubmitText() {
  if (!ensureLogin()) return
  if (submitting.value) return
  const text = inputText.value.trim()
  if (!text) return
  if (text.length > MAX_INPUT_LENGTH) {
    actionError.value = validationError('输入内容不能超过 10000 个字符')
    return
  }
  submitting.value = true
  actionError.value = null
  try {
    const sessionId = await ensureSessionId()
    await submitWork(sessionId, { text })
    inputText.value = ''
    await loadSessionDetail(sessionId)
    await loadSessions(true)
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    submitting.value = false
  }
}

async function handleFileUpload(file) {
  if (!file) return
  if (!ensureLogin()) return
  if (uploading.value) return
  uploading.value = true
  actionError.value = null
  try {
    const sessionId = await ensureSessionId()
    const uploaderId = authStore.user ? authStore.user.userId : undefined
    const uploaded = await uploadFile({ file, workspaceId: 1, uploaderId })
    const fileAssetId = uploaded
      ? uploaded.fileAssetId ?? uploaded.id ?? uploaded.fileId
      : null
    if (fileAssetId === null || fileAssetId === undefined || fileAssetId === '') {
      throw new Error('上传响应缺少文件标识')
    }
    await submitWork(sessionId, { fileAssetId, fileName: file.name })
    await loadSessionDetail(sessionId)
    await loadSessions(true)
  } catch (cause) {
    actionError.value = describeError(cause)
  } finally {
    uploading.value = false
  }
}

function triggerFileSelect() {
  if (!ensureLogin()) return
  if (uploading.value) return
  if (fileInput.value) {
    fileInput.value.value = ''
    fileInput.value.click()
  }
}

function handleFileChange(event) {
  const files = event && event.target ? event.target.files : null
  const file = files && files[0]
  if (file) handleFileUpload(file)
}

function hasFiles(event) {
  const dataTransfer = event && event.dataTransfer
  if (!dataTransfer) return false
  const types = dataTransfer.types
  if (!types) return false
  for (let i = 0; i < types.length; i += 1) {
    if (types[i] === 'Files') return true
  }
  return false
}

const dragActive = ref(false)
let dragDepth = 0

function onDragEnter(event) {
  if (!hasFiles(event)) return
  event.preventDefault()
  dragDepth += 1
  dragActive.value = true
}

function onDragOver(event) {
  if (!hasFiles(event)) return
  event.preventDefault()
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy'
  dragActive.value = true
}

function onDragLeave(event) {
  if (!dragActive.value && !hasFiles(event)) return
  dragDepth = Math.max(0, dragDepth - 1)
  if (dragDepth === 0) dragActive.value = false
}

function onDrop(event) {
  event.preventDefault()
  dragDepth = 0
  dragActive.value = false
  const files = event.dataTransfer && event.dataTransfer.files
  const file = files && files[0]
  if (file) handleFileUpload(file)
}

// Result card: accept / revise / reject
const cardBusy = reactive({})
const cardErrors = reactive({})
const revisedNames = reactive({})

const reviseOpenId = ref(null)
const reviseForm = reactive({
  mode: 'existing',
  categoryId: '',
  newName: '',
  note: '',
})
const rejectOpenId = ref(null)
const rejectReason = ref('')

const categories = ref([])
const categoryOptions = computed(() => [
  { value: '', label: '请选择分类' },
  ...categories.value.map((category) => ({
    value: String(category.id),
    label: category.name,
  })),
])
const categoriesLoading = ref(false)
const categoriesLoaded = ref(false)
const categoriesError = ref(null)

async function loadCategories() {
  if (categoriesLoading.value) return
  categoriesLoading.value = true
  categoriesError.value = null
  try {
    const data = await getCategories()
    categories.value = Array.isArray(data) ? data : []
    categoriesLoaded.value = true
  } catch (cause) {
    categoriesError.value = describeError(cause)
  } finally {
    categoriesLoading.value = false
  }
}

function categoryNameById(id) {
  if (id === null || id === undefined) return ''
  const found = categories.value.find((item) => String(item.id) === String(id))
  return found ? found.name : ''
}

function revisedCategoryName(result) {
  if (!result) return '-'
  const cached = revisedNames[result.resultId]
  if (cached) return cached
  const fromList = categoryNameById(result.finalCategoryId)
  if (fromList) return fromList
  return result.categoryName || '-'
}

async function refreshAfterResult(sessionId) {
  const targetId =
    currentSessionId.value !== null && currentSessionId.value !== undefined
      ? currentSessionId.value
      : sessionId
  if (targetId !== null && targetId !== undefined) {
    await loadSessionDetail(targetId)
  }
  await loadSessions(true)
}

async function handleAccept(result) {
  if (!result) return
  const id = result.resultId
  if (cardBusy[id]) return
  cardErrors[id] = null
  cardBusy[id] = true
  try {
    await acceptResult(id)
    closeInlinePanels()
    await refreshAfterResult(result.sessionId)
  } catch (cause) {
    cardErrors[id] = describeError(cause)
  } finally {
    cardBusy[id] = false
  }
}

function openRevise(result) {
  if (!result) return
  const id = result.resultId
  if (cardBusy[id]) return
  rejectOpenId.value = null
  if (reviseOpenId.value === id) {
    reviseOpenId.value = null
    return
  }
  reviseOpenId.value = id
  reviseForm.mode = 'existing'
  reviseForm.categoryId = ''
  reviseForm.newName = ''
  reviseForm.note = ''
  cardErrors[id] = null
  if (!categoriesLoaded.value && !categoriesLoading.value) {
    loadCategories()
  }
}

async function submitRevise(result) {
  if (!result) return
  const id = result.resultId
  if (cardBusy[id]) return
  cardErrors[id] = null

  const payload = {}
  let displayName = ''
  if (reviseForm.mode === 'existing') {
    if (reviseForm.categoryId === '' || reviseForm.categoryId === null) {
      cardErrors[id] = validationError('请选择已有分类')
      return
    }
    payload.correctedCategoryId = Number(reviseForm.categoryId)
    displayName = categoryNameById(reviseForm.categoryId)
  } else {
    const name = reviseForm.newName.trim()
    if (!name) {
      cardErrors[id] = validationError('请输入新分类名称')
      return
    }
    if (name.length > MAX_CATEGORY_NAME_LENGTH) {
      cardErrors[id] = validationError('分类名称不能超过 64 个字符')
      return
    }
    payload.correctedCategoryName = name
    displayName = name
  }
  const note = reviseForm.note.trim()
  if (note) {
    payload.humanPayload = JSON.stringify({ note })
  }

  cardBusy[id] = true
  try {
    await reviseResult(id, payload)
    if (displayName) revisedNames[id] = displayName
    reviseOpenId.value = null
    await refreshAfterResult(result.sessionId)
  } catch (cause) {
    cardErrors[id] = describeError(cause)
  } finally {
    cardBusy[id] = false
  }
}

function openReject(result) {
  if (!result) return
  const id = result.resultId
  if (cardBusy[id]) return
  reviseOpenId.value = null
  if (rejectOpenId.value === id) {
    rejectOpenId.value = null
    return
  }
  rejectOpenId.value = id
  rejectReason.value = ''
  cardErrors[id] = null
}

async function submitReject(result) {
  if (!result) return
  const id = result.resultId
  if (cardBusy[id]) return
  cardErrors[id] = null
  cardBusy[id] = true
  try {
    await rejectResult(id, rejectReason.value.trim())
    rejectOpenId.value = null
    await refreshAfterResult(result.sessionId)
  } catch (cause) {
    cardErrors[id] = describeError(cause)
  } finally {
    cardBusy[id] = false
  }
}

// Result steps and snapshots (lazy loaded per result)
const stepsState = reactive({})

function ensureStepsState(resultId) {
  if (!stepsState[resultId]) {
    stepsState[resultId] = {
      open: false,
      loading: false,
      loaded: false,
      error: null,
      data: null,
      snapshots: {},
    }
  }
  return stepsState[resultId]
}

function isStepsOpen(resultId) {
  return Boolean(stepsState[resultId] && stepsState[resultId].open)
}

async function toggleSteps(result) {
  if (!result) return
  const id = result.resultId
  const state = ensureStepsState(id)
  if (state.open) {
    state.open = false
    return
  }
  state.open = true
  if (state.loaded || state.loading) return
  state.loading = true
  state.error = null
  try {
    const data = await getResultSteps(id)
    state.data = data
    state.loaded = true
  } catch (cause) {
    state.error = describeError(cause)
  } finally {
    state.loading = false
  }
}

async function viewSnapshot(result, step) {
  if (!result || !step) return
  const state = ensureStepsState(result.resultId)
  const stepName = step.stepName
  const existing = state.snapshots[stepName]
  if (existing && (existing.loaded || existing.loading)) return
  state.snapshots[stepName] = {
    loading: true,
    loaded: false,
    error: null,
    content: '',
  }
  const snap = state.snapshots[stepName]
  try {
    const taskId = (state.data && state.data.taskId) || result.taskId
    const raw = await getStepSnapshot(taskId, stepName)
    const rawContent = raw && typeof raw === 'object' ? raw.content : raw
    if (rawContent === null || rawContent === undefined || rawContent === '') {
      snap.content = '（快照内容为空）'
    } else if (typeof rawContent === 'string') {
      snap.content = rawContent
    } else {
      snap.content = JSON.stringify(rawContent, null, 2)
    }
    snap.loaded = true
  } catch (cause) {
    snap.error = describeError(cause)
  } finally {
    snap.loading = false
  }
}

function snapshotEntries(state) {
  if (!state || !state.data || !Array.isArray(state.data.steps)) return []
  return state.data.steps
    .filter((step) => step && state.snapshots[step.stepName])
    .map((step) => ({ stepName: step.stepName, snap: state.snapshots[step.stepName] }))
}

// Route query auto ask
const route = useRoute()
const router = useRouter()
const queryBusy = ref(false)

function clearQuery() {
  if (route.query && route.query.q !== undefined) {
    router.replace({ path: route.path }).catch(() => {})
  }
}

async function startFromQuery(q) {
  const content = String(q || '').trim()
  if (!content) return
  if (!authStore.isAuthenticated) {
    authNotice.value = '请先登录后再使用助手'
    clearQuery()
    return
  }
  if (queryBusy.value) return
  queryBusy.value = true
  actionError.value = null
  try {
    await loadSessions(true)
    let sessionId = currentSessionId.value
    if (sessionId === null || sessionId === undefined) {
      if (sessions.value.length) {
        sessionId = sessions.value[0].id
        currentSessionId.value = sessionId
      } else {
        const created = await createSession({})
        sessionId = created && created.id
        if (sessionId === undefined || sessionId === null) {
          throw new Error('创建会话失败')
        }
        currentSessionId.value = sessionId
        await loadSessions(true)
      }
    }
    clearQuery()
    await runAsk(sessionId, content)
  } catch (cause) {
    clearQuery()
    actionError.value = describeError(cause)
  } finally {
    queryBusy.value = false
  }
}

watch(
  () => route.query.q,
  (value) => {
    if (typeof value === 'string' && value.trim()) {
      startFromQuery(value)
    }
  },
)

onMounted(async () => {
  loadTools()
  if (!authStore.isAuthenticated) {
    const q = typeof route.query.q === 'string' ? route.query.q.trim() : ''
    if (q) {
      authNotice.value = '请先登录后再使用助手'
      clearQuery()
    }
    return
  }
  await loadSessions()
  const q = typeof route.query.q === 'string' ? route.query.q.trim() : ''
  if (q) {
    await startFromQuery(q)
    return
  }
  if (sessions.value.length) {
    await selectSession(sessions.value[0].id)
  }
})
</script>

<template>
  <section class="assistant-view page-shell">
    <header class="page-head assistant-header">
      <div class="assistant-head-text">
        <h1 class="page-title">智能体助手</h1>
        <p class="page-subtitle">上传文件、粘贴文本或直接提问：我来整理、分类，并给出可确认的结果</p>
      </div>
      <div class="assistant-tags">
        <span class="chip">{{ toolsCount }} 个共享工具</span>
        <span class="chip">结果可确认</span>
        <span class="chip">处理过程可追溯</span>
      </div>
    </header>

    <div class="assistant-layout">
      <aside class="card ui-card session-panel" aria-label="会话列表">
        <div class="session-head">
          <span class="session-title">会话</span>
          <button
            type="button"
            class="btn btn-ghost btn-small"
            :disabled="creatingSession"
            @click="createNewSession"
          >
            {{ creatingSession ? '创建中...' : '新建会话' }}
          </button>
        </div>
        <p v-if="sessionsError" class="session-error state-error" role="alert">{{ sessionsError }}</p>
        <p v-else-if="sessionsLoading && !sessions.length" class="state-loading">会话加载中...</p>
        <p v-else-if="!sessions.length" class="state-empty">暂无会话</p>
        <ul v-else class="session-list">
          <li v-for="item in sessions" :key="item.id">
            <button
              type="button"
              class="session-item"
              :class="{ 'is-active': item.id === currentSessionId }"
              :aria-current="item.id === currentSessionId ? 'true' : null"
              @click="selectSession(item.id)"
            >
              <span class="session-item-title">{{ item.title || '新会话' }}</span>
              <span class="session-item-time mono">{{ formatTime(item.updatedAt || item.createdAt) }}</span>
            </button>
          </li>
        </ul>
      </aside>

      <div class="chat-column">
        <div class="card ui-card session-switcher">
          <label class="session-switcher-label" for="assistant-session-select">会话</label>
          <BaseSelect
            id="assistant-session-select"
            class="session-select-ui"
            :model-value="currentSessionId === null ? '' : currentSessionId"
            :options="sessionOptions"
            :disabled="!sessions.length"
            :placeholder="sessions.length ? '请选择' : '暂无会话'"
            @change="handleSessionSelect"
          />
          <button
            type="button"
            class="btn btn-ghost btn-small"
            :disabled="creatingSession"
            @click="createNewSession"
          >
            新建会话
          </button>
        </div>

        <div
          class="card ui-card chat-panel"
          @dragenter="onDragEnter"
          @dragover="onDragOver"
          @dragleave="onDragLeave"
          @drop="onDrop"
        >
          <div v-if="dragActive" class="drop-overlay" aria-hidden="true">
            <span class="drop-overlay-text">松开即可上传给助手</span>
          </div>

          <div ref="messageScroll" class="message-scroll">
            <p v-if="detailLoading" class="state-loading">会话加载中...</p>
            <div v-else-if="detailError" class="state-error" role="alert">
              <span v-if="detailError.code" class="mono">{{ detailError.code }}</span>
              <span>{{ detailError.message }}</span>
            </div>
            <div v-else-if="!currentSessionId" class="empty-card state-empty">
              <p class="empty-card-text">开始与助手对话：可以上传文件、粘贴数据，或直接提问</p>
              <button
                type="button"
                class="btn btn-primary"
                :disabled="creatingSession"
                @click="createNewSession"
              >
                新建会话
              </button>
            </div>
            <p v-else-if="!timeline.length" class="state-empty">还没有消息，在下方输入问题或提交处理内容</p>
            <template v-else>
              <template v-for="entry in timeline" :key="entry.message.id">
                <div
                  v-if="entry.message.role === 'USER' && entry.message.kind === 'TEXT'"
                  class="msg-row msg-row--user"
                >
                  <div class="bubble bubble--user">{{ entry.message.content }}</div>
                </div>

                <div
                  v-else-if="entry.message.role === 'USER' && entry.message.kind === 'FILE'"
                  class="msg-row msg-row--user"
                >
                  <div class="file-chip">
                    <span class="file-chip-tag">文件</span>
                    <span class="file-chip-name">{{ entry.message.content }}</span>
                  </div>
                </div>

                <template v-else-if="entry.message.kind === 'RESULT'">
                  <div v-if="entry.result" class="msg-row msg-row--assistant">
                    <article
                      v-for="result in [entry.result]"
                      :key="`result-${result.resultId}`"
                      class="result-card card-soft ui-card"
                    >
                      <header class="result-head">
                        <span class="result-file-name">{{ result.fileName || '未命名文件' }}</span>
                        <span class="result-status" :class="resultStatusClass(result.status)">
                          {{ resultStatusText(result.status) }}
                        </span>
                      </header>

                      <p class="result-summary">{{ result.summary || entry.message.content || '-' }}</p>

                      <dl class="result-meta">
                        <div class="meta-item">
                          <dt>结果编号</dt>
                          <dd class="mono">{{ result.resultId }}</dd>
                        </div>
                        <div class="meta-item">
                          <dt>分类</dt>
                          <dd>{{ result.categoryName || '未分类' }}</dd>
                        </div>
                        <div class="meta-item">
                          <dt>置信度</dt>
                          <dd class="mono">{{ formatConfidence(result.confidence) }}</dd>
                        </div>
                        <div class="meta-item meta-item--trace">
                          <dt>追踪号</dt>
                          <dd class="mono trace-id">{{ result.traceId || '-' }}</dd>
                        </div>
                      </dl>

                      <div v-if="cardErrors[result.resultId]" class="state-error" role="alert">
                        <span v-if="cardErrors[result.resultId].code" class="mono">
                          {{ cardErrors[result.resultId].code }}
                        </span>
                        <span>{{ cardErrors[result.resultId].message }}</span>
                      </div>

                      <template v-if="result.status === 'PENDING_CONFIRM'">
                        <div class="result-actions">
                          <button
                            type="button"
                            class="btn btn-primary btn-small"
                            :disabled="Boolean(cardBusy[result.resultId])"
                            @click="handleAccept(result)"
                          >
                            采纳
                          </button>
                          <button
                            type="button"
                            class="btn btn-ghost btn-small"
                            :disabled="Boolean(cardBusy[result.resultId])"
                            @click="openRevise(result)"
                          >
                            改判
                          </button>
                          <button
                            type="button"
                            class="btn btn-danger btn-small"
                            :disabled="Boolean(cardBusy[result.resultId])"
                            @click="openReject(result)"
                          >
                            驳回
                          </button>
                        </div>

                        <div v-if="reviseOpenId === result.resultId" class="inline-panel">
                          <p class="inline-title">改判分类</p>
                          <div class="inline-options">
                            <label class="radio-option">
                              <input
                                v-model="reviseForm.mode"
                                type="radio"
                                :name="`revise-mode-${result.resultId}`"
                                value="existing"
                              />
                              <span>选择已有分类</span>
                            </label>
                            <BaseSelect
                              v-model="reviseForm.categoryId"
                              :options="categoryOptions"
                              :disabled="reviseForm.mode !== 'existing' || !categories.length"
                              aria-label="选择已有分类"
                              placeholder="请选择分类"
                            />
                            <p v-if="categoriesLoading" class="inline-hint">分类加载中...</p>
                            <p v-else-if="categoriesError" class="inline-hint">
                              分类加载失败：{{ categoriesError.message }}
                            </p>
                            <p v-else-if="!categories.length" class="inline-hint">
                              暂无已有分类，请选择新建分类
                            </p>
                            <label class="radio-option">
                              <input
                                v-model="reviseForm.mode"
                                type="radio"
                                :name="`revise-mode-${result.resultId}`"
                                value="new"
                              />
                              <span>新建分类</span>
                            </label>
                            <input
                              v-model="reviseForm.newName"
                              class="inline-field ui-input"
                              type="text"
                              maxlength="64"
                              :disabled="reviseForm.mode !== 'new'"
                              placeholder="新分类名称（最多 64 字）"
                              aria-label="新分类名称"
                            />
                            <input
                              v-model="reviseForm.note"
                              class="inline-field ui-input"
                              type="text"
                              placeholder="备注（可选）"
                              aria-label="改判备注"
                            />
                          </div>
                          <div class="inline-actions">
                            <button
                              type="button"
                              class="btn btn-primary btn-small"
                              :disabled="Boolean(cardBusy[result.resultId])"
                              @click="submitRevise(result)"
                            >
                              确认改判
                            </button>
                            <button
                              type="button"
                              class="btn btn-ghost btn-small"
                              :disabled="Boolean(cardBusy[result.resultId])"
                              @click="reviseOpenId = null"
                            >
                              取消
                            </button>
                          </div>
                        </div>

                        <div v-if="rejectOpenId === result.resultId" class="inline-panel">
                          <p class="inline-title">驳回结果</p>
                          <div class="inline-options">
                            <input
                              v-model="rejectReason"
                              class="inline-field ui-input"
                              type="text"
                              placeholder="驳回原因（可选）"
                              aria-label="驳回原因"
                            />
                          </div>
                          <div class="inline-actions">
                            <button
                              type="button"
                              class="btn btn-danger btn-small"
                              :disabled="Boolean(cardBusy[result.resultId])"
                              @click="submitReject(result)"
                            >
                              确认驳回
                            </button>
                            <button
                              type="button"
                              class="btn btn-ghost btn-small"
                              :disabled="Boolean(cardBusy[result.resultId])"
                              @click="rejectOpenId = null"
                            >
                              取消
                            </button>
                          </div>
                        </div>
                      </template>
                      <p v-else-if="result.status === 'CONFIRMED'" class="result-outcome">已采纳</p>
                      <p v-else-if="result.status === 'REVISED'" class="result-outcome">
                        已改判为「{{ revisedCategoryName(result) }}」
                      </p>
                      <p v-else-if="result.status === 'REJECTED'" class="result-outcome">已驳回</p>

                      <div class="result-trace">
                        <button
                          type="button"
                          class="btn btn-ghost btn-small"
                          :aria-expanded="isStepsOpen(result.resultId)"
                          @click="toggleSteps(result)"
                        >
                          {{ isStepsOpen(result.resultId) ? '收起步骤' : '展开步骤' }}
                        </button>
                      </div>

                      <div v-if="isStepsOpen(result.resultId)" class="steps-panel">
                        <p v-if="stepsState[result.resultId].loading" class="state-loading">
                          步骤加载中...
                        </p>
                        <div
                          v-else-if="stepsState[result.resultId].error"
                          class="state-error"
                          role="alert"
                        >
                          <span
                            v-if="stepsState[result.resultId].error.code"
                            class="mono"
                          >
                            {{ stepsState[result.resultId].error.code }}
                          </span>
                          <span>{{ stepsState[result.resultId].error.message }}</span>
                        </div>
                        <template v-else-if="stepsState[result.resultId].data">
                          <p class="steps-meta">
                            任务状态：<span class="mono">
                              {{ statusText(stepsState[result.resultId].data.taskStatus) }}
                            </span>
                            · 追踪号：<span class="mono trace-id">
                              {{ stepsState[result.resultId].data.traceId || result.traceId || '-' }}
                            </span>
                          </p>

                          <p
                            v-if="
                              !stepsState[result.resultId].data.steps ||
                              !stepsState[result.resultId].data.steps.length
                            "
                            class="muted"
                          >
                            暂无步骤记录
                          </p>
                          <ul v-else class="step-list">
                            <li
                              v-for="step in stepsState[result.resultId].data.steps"
                              :key="step.stepName"
                              class="step-row"
                            >
                              <div class="step-main">
                                <span class="step-name">{{ stepNameText(step.stepName) }}</span>
                                <span class="badge">{{ statusText(step.status) }}</span>
                                <span class="muted mono">{{ formatDuration(step.durationMs) }}</span>
                                <button
                                  v-if="step.snapshotKey"
                                  type="button"
                                  class="btn btn-ghost btn-small"
                                  @click="viewSnapshot(result, step)"
                                >
                                  查看快照
                                </button>
                              </div>
                              <p v-if="step.errMsg" class="state-error step-err">{{ step.errMsg }}</p>
                            </li>
                          </ul>

                          <div class="agent-section">
                            <p class="agent-title">智能体补救</p>
                            <p
                              v-if="
                                !stepsState[result.resultId].data.agentSteps ||
                                !stepsState[result.resultId].data.agentSteps.length
                              "
                              class="muted"
                            >
                              本次未触发智能体补救
                            </p>
                            <ul v-else class="agent-list">
                              <li
                                v-for="(agent, index) in stepsState[result.resultId].data.agentSteps"
                                :key="`${agent.runId}-${agent.seq}-${index}`"
                                class="agent-row"
                              >
                                <span class="agent-tool">{{ agent.toolName || '-' }}</span>
                                <span class="badge">{{ statusText(agent.runStatus) }}</span>
                                <span class="muted mono">{{ formatDuration(agent.durationMs) }}</span>
                                <span class="agent-thought">
                                  {{ truncateText(agent.thought, THOUGHT_LIMIT) || '-' }}
                                </span>
                              </li>
                            </ul>
                          </div>

                          <div
                            v-for="item in snapshotEntries(stepsState[result.resultId])"
                            :key="`snapshot-${item.stepName}`"
                            class="snapshot-block"
                          >
                            <p class="snapshot-title">快照：{{ stepNameText(item.stepName) }}</p>
                            <p v-if="item.snap.loading" class="state-loading">快照加载中...</p>
                            <p v-else-if="item.snap.error" class="state-error">
                              快照加载失败：{{ item.snap.error.message }}
                            </p>
                            <pre v-else-if="item.snap.loaded" class="snapshot-pre">{{ item.snap.content }}</pre>
                          </div>
                        </template>
                      </div>
                    </article>
                  </div>
                  <div v-else class="msg-row msg-row--assistant">
                    <div class="msg-block">
                      <div class="bubble bubble--assistant">{{ entry.message.content }}</div>
                    </div>
                  </div>
                </template>

                <div v-else class="msg-row msg-row--assistant">
                  <div class="msg-block">
                    <div class="bubble bubble--assistant">{{ entry.message.content }}</div>
                    <ul v-if="hasCitations(entry.message)" class="citation-list">
                      <li
                        v-for="(citation, index) in entry.message.citations"
                        :key="index"
                        class="citation-item"
                      >
                        《{{ citation.title || '未命名文档' }}》 · {{ citation.docType || '-' }} · 来源
                        {{ sourceText(citation.source) }} · 分数 {{ formatScore(citation.score) }}
                      </li>
                    </ul>
                    <p v-if="filteredOutFor(entry.message) > 0" class="filtered-note muted">
                      已按权限过滤 {{ filteredOutFor(entry.message) }} 条无权查看的资料
                    </p>
                  </div>
                </div>
              </template>
            </template>
          </div>

          <section v-if="ragResult" class="card ui-card rag-card" aria-label="查资料结果">
            <header class="rag-head">
              <span class="rag-title">查资料结果</span>
              <button
                type="button"
                class="btn btn-ghost btn-small"
                @click="ragResult = null"
              >
                清空结果
              </button>
            </header>
            <p class="rag-answer">{{ ragResult.answer || '-' }}</p>
            <ul
              v-if="Array.isArray(ragResult.citations) && ragResult.citations.length"
              class="citation-list"
            >
              <li
                v-for="(citation, index) in ragResult.citations"
                :key="index"
                class="citation-item"
              >
                《{{ citation.title || '未命名文档' }}》 · {{ citation.docType || '-' }} · 来源
                {{ sourceText(citation.source) }} · 分数 {{ formatScore(citation.score) }}
              </li>
            </ul>
            <p v-if="Number(ragResult.filteredOut) > 0" class="filtered-note muted">
              已按权限过滤 {{ Number(ragResult.filteredOut) }} 条无权查看的资料
            </p>
          </section>

          <div class="composer">
            <p v-if="authNotice" class="composer-notice" role="status">{{ authNotice }}</p>
            <p v-if="uploading" class="composer-status state-loading">正在上传并处理，请稍候...</p>
            <div v-if="actionError" class="state-error composer-error" role="alert">
              <span v-if="actionError.code" class="mono">{{ actionError.code }}</span>
              <span>{{ actionError.message }}</span>
            </div>
            <div v-if="ragError" class="state-error composer-error" role="alert">
              <span v-if="ragError.code" class="mono">{{ ragError.code }}</span>
              <span>{{ ragError.message }}</span>
            </div>
            <div class="mode-switch" role="group" aria-label="助手模式">
              <button
                type="button"
                class="btn btn-small"
                :class="askMode === 'work' ? 'btn-primary' : 'btn-ghost'"
                :aria-pressed="askMode === 'work' ? 'true' : 'false'"
                @click="askMode = 'work'"
              >
                处理资料
              </button>
              <button
                type="button"
                class="btn btn-small"
                :class="askMode === 'rag' ? 'btn-primary' : 'btn-ghost'"
                :aria-pressed="askMode === 'rag' ? 'true' : 'false'"
                @click="askMode = 'rag'"
              >
                查资料
              </button>
            </div>
            <textarea
              v-model="inputText"
              class="composer-textarea ui-textarea"
              rows="3"
              maxlength="10000"
              placeholder="将执行 解析-重构-校验-分类-归档 并给出可确认结果；图片与扫描件会先做 OCR 识别。"
              aria-label="助手输入"
              @keydown.ctrl.enter.prevent="askMode === 'rag' ? handleRagAsk() : handleAsk()"
            ></textarea>
            <div class="composer-actions">
              <button
                type="button"
                class="btn btn-primary"
                :disabled="!canAsk"
                @click="askMode === 'rag' ? handleRagAsk() : handleAsk()"
              >
                {{
                  askMode === 'rag'
                    ? ragBusy
                      ? '查找中...'
                      : '查资料'
                    : asking
                      ? '思考中...'
                      : '问助手'
                }}
              </button>
              <button
                type="button"
                class="btn"
                :disabled="!canSubmit"
                @click="handleSubmitText"
              >
                {{ submitting ? '处理中...' : '提交处理' }}
              </button>
              <button
                type="button"
                class="btn btn-ghost"
                :disabled="uploading"
                @click="triggerFileSelect"
              >
                选择文件
              </button>
              <input
                ref="fileInput"
                type="file"
                style="display: none"
                tabindex="-1"
                aria-hidden="true"
                @change="handleFileChange"
              />
            </div>
            <p class="composer-hint">将执行 解析-重构-校验-分类-归档 并给出可确认结果</p>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.assistant-view {
  min-width: 0;
}

.assistant-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-3);
  min-width: 0;
}

.assistant-head-text {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.assistant-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.assistant-layout {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
  min-width: 0;
}

.session-panel {
  position: sticky;
  top: calc(var(--topbar-height) + var(--space-4));
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  max-height: calc(100vh - var(--topbar-height) - var(--space-6));
  padding: var(--space-3);
  overflow-y: auto;
  min-width: 0;
}

.session-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.session-title {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 700;
}

.session-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  margin: 0;
  padding: 0;
  list-style: none;
}

.session-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  background: transparent;
  color: var(--color-text-secondary);
  text-align: left;
  transition:
    background-color var(--transition-fast),
    border-color var(--transition-fast),
    color var(--transition-fast);
}

.session-item:hover {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.session-item.is-active {
  border-color: color-mix(in srgb, var(--color-primary) 25%, transparent);
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.session-item-title {
  font-size: 13px;
  overflow-wrap: anywhere;
}

.session-item-time {
  color: var(--color-text-muted);
  font-size: 11px;
}

.session-error {
  padding: var(--space-2);
  font-size: 12px;
}

.chat-column {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  min-width: 0;
}

.session-switcher {
  display: none;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  min-width: 0;
}

.session-switcher-label {
  flex-shrink: 0;
  color: var(--color-text-muted);
  font-size: 12px;
}

.session-switcher .session-select-ui {
  flex: 1 1 0;
  width: auto;
  min-width: 0;
}

.session-select {
  flex: 1;
  min-width: 0;
  min-height: 34px;
  padding: 4px 8px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  font-size: 13px;
}

.chat-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  height: calc(100vh - var(--topbar-height) - 170px);
  min-height: 420px;
  overflow: hidden;
  min-width: 0;
}

.drop-overlay {
  position: absolute;
  inset: 0;
  z-index: 5;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-lg);
  background: rgba(15, 23, 42, 0.45);
  pointer-events: none;
}

.drop-overlay-text {
  padding: var(--space-3) var(--space-5);
  border: 1px dashed var(--color-text-inverse);
  border-radius: var(--radius-lg);
  background: var(--gradient-hero);
  color: var(--color-text-inverse);
  font-size: 15px;
  font-weight: 600;
}

.message-scroll {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4);
  overflow-x: hidden;
  overflow-y: auto;
}

.empty-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-3);
  max-width: 520px;
  margin: auto;
  padding: var(--space-5) var(--space-4);
}

.empty-card-text {
  color: var(--color-text-secondary);
  font-size: 14px;
  line-height: 1.6;
}

.msg-row {
  display: flex;
  min-width: 0;
}

.msg-row--user {
  justify-content: flex-end;
}

.msg-row--assistant {
  justify-content: flex-start;
}

.msg-block {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  max-width: min(720px, 88%);
  min-width: 0;
}

.bubble {
  min-width: 0;
  padding: 10px 14px;
  border-radius: var(--radius-lg);
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.bubble--user {
  max-width: min(680px, 88%);
  border-bottom-right-radius: var(--radius-sm);
  background: var(--color-primary);
  color: var(--color-text-inverse);
}

.bubble--assistant {
  border: 1px solid var(--color-border);
  border-bottom-left-radius: var(--radius-sm);
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.file-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  max-width: 88%;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-lg);
  background: var(--color-card);
  color: var(--color-text);
  font-size: 13px;
  min-width: 0;
}

.file-chip-tag {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 11px;
  font-weight: 600;
}

.file-chip-name {
  min-width: 0;
  overflow-wrap: anywhere;
}

.citation-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  margin: 0;
  padding: 0 0 0 4px;
  list-style: none;
}

.citation-item {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.filtered-note {
  padding-left: 4px;
  font-size: 12px;
  line-height: 1.5;
}

.result-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  width: min(680px, 100%);
  padding: var(--space-4);
}

.result-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.result-file-name {
  min-width: 0;
  color: var(--color-text);
  font-size: 14px;
  font-weight: 700;
  overflow-wrap: anywhere;
}

.result-status {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
  white-space: nowrap;
}

.result-status--pending {
  color: var(--color-warning);
  background: color-mix(in srgb, var(--color-warning) 14%, transparent);
}

.result-status--confirmed {
  color: var(--color-success);
  background: color-mix(in srgb, var(--color-success) 14%, transparent);
}

.result-status--revised {
  color: var(--color-primary);
  background: var(--color-accent-soft);
}

.result-status--rejected {
  color: var(--color-text-muted);
  background: var(--color-surface-muted);
}

.result-status--failed {
  color: var(--color-danger);
  background: var(--color-danger-soft);
}

.result-summary {
  color: var(--color-text-secondary);
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.result-meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-4);
  margin: 0;
}

.meta-item {
  display: flex;
  align-items: baseline;
  gap: var(--space-1);
  min-width: 0;
  font-size: 12px;
}

.meta-item dt {
  flex-shrink: 0;
  color: var(--color-text-muted);
}

.meta-item dd {
  min-width: 0;
  margin: 0;
  color: var(--color-text);
  font-weight: 500;
  overflow-wrap: anywhere;
}

.meta-item--trace {
  flex-basis: 100%;
}

.trace-id {
  word-break: break-all;
  user-select: all;
}

.result-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.btn-small {
  min-height: 30px;
  padding: 0 10px;
  font-size: 12px;
}

.inline-panel {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  min-width: 0;
}

.inline-title {
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
}

.inline-options {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
}

.radio-option {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text-secondary);
  font-size: 12px;
  cursor: pointer;
}

.radio-option input {
  accent-color: var(--color-primary);
}

.inline-field {
  width: 100%;
  min-width: 0;
  min-height: 34px;
  padding: 6px 10px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  font-size: 12px;
}

.inline-field:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.inline-field:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.inline-hint {
  color: var(--color-text-muted);
  font-size: 11px;
  line-height: 1.45;
}

.inline-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.result-outcome {
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-md);
  background: var(--color-surface-muted);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
}

.result-trace {
  display: flex;
}

.steps-panel {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  min-width: 0;
}

.steps-meta {
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.step-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.step-row {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: 8px 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  min-width: 0;
}

.step-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  font-size: 12px;
  min-width: 0;
}

.step-name {
  color: var(--color-text);
  font-weight: 600;
}

.step-err {
  padding: 6px 8px;
  font-size: 12px;
}

.agent-section {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
}

.agent-title {
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
}

.agent-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.agent-row {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--space-2);
  padding: 8px 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  font-size: 12px;
  min-width: 0;
}

.agent-tool {
  color: var(--color-text);
  font-weight: 600;
}

.agent-thought {
  flex-basis: 100%;
  color: var(--color-text-secondary);
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.snapshot-block {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.snapshot-title {
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
}

.snapshot-pre {
  margin: 0;
  padding: var(--space-3);
  max-height: 260px;
  overflow: auto;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.rag-card {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0 var(--space-4) var(--space-3);
  padding: var(--space-3) var(--space-4);
  max-height: 240px;
  overflow-y: auto;
  min-width: 0;
}

.rag-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.rag-title {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 700;
}

.rag-answer {
  color: var(--color-text-secondary);
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.mode-switch {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.composer {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--color-border);
  background: var(--color-card);
  min-width: 0;
}

.composer-textarea {
  width: 100%;
  min-height: 72px;
  max-height: 180px;
  padding: 8px 12px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  font-size: 13px;
  line-height: 1.55;
  resize: vertical;
}

.composer-textarea:focus-visible {
  outline: var(--focus-ring-width) solid var(--focus-ring-color);
  outline-offset: var(--focus-ring-offset);
  border-color: var(--color-primary);
}

.composer-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  min-width: 0;
}

.composer-hint {
  color: var(--color-text-muted);
  font-size: 11px;
  line-height: 1.45;
}

.composer-notice {
  padding: 6px 10px;
  border-radius: var(--radius-md);
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 12px;
  line-height: 1.45;
}

.composer-error {
  padding: 8px 10px;
  font-size: 12px;
}

.composer-status {
  padding: 4px 0;
  text-align: left;
}

@media (max-width: 899px) {
  .assistant-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .session-panel {
    display: none;
  }

  .session-switcher {
    display: flex;
  }

  .chat-panel {
    height: calc(100vh - var(--topbar-height) - 240px);
    min-height: 400px;
  }
}

@media (max-width: 479px) {
  .chat-panel {
    height: calc(100vh - var(--topbar-height) - 280px);
    min-height: 360px;
  }

  .message-scroll {
    padding: var(--space-3);
  }

  .composer {
    padding: var(--space-3);
  }

  .result-card {
    padding: var(--space-3);
  }

  .bubble--user {
    max-width: 92%;
  }
}
</style>
