<script setup>
import { onBeforeUnmount, ref } from 'vue'
import {
  createConversation,
  listConversations,
  listMessages,
  markRead,
  sendMessage,
  subscribeConversation,
} from '../api/chat'
import BaseSelect from '../components/ui/BaseSelect.vue'

const CONVERSATION_TYPES = ['TASK', 'DOC', 'REVIEW', 'DIRECT']
const MESSAGE_TYPES = ['TEXT', 'FILE', 'SYSTEM']
const CONVERSATION_TYPE_LABELS = {
  TASK: '任务',
  DOC: '文档',
  REVIEW: '复核',
  DIRECT: '单聊',
}
const MESSAGE_TYPE_LABELS = {
  TEXT: '文字',
  FILE: '文件',
  SYSTEM: '系统提示',
}
const WS_STATUS_LABELS = {
  closed: '未连接',
  connecting: '连接中',
  open: '已连接',
  error: '连接异常',
}
const conversationTypeOptions = CONVERSATION_TYPES.map((value) => ({
  value,
  label: CONVERSATION_TYPE_LABELS[value] || value,
}))
const messageTypeOptions = MESSAGE_TYPES.map((value) => ({
  value,
  label: MESSAGE_TYPE_LABELS[value] || value,
}))

function conversationTypeText(type) {
  return CONVERSATION_TYPE_LABELS[type] || type || '-'
}

function messageTypeText(type) {
  return MESSAGE_TYPE_LABELS[type] || type || '-'
}

function wsStatusText(status) {
  return WS_STATUS_LABELS[status] || status || '-'
}

const conversations = ref([])
const convBusy = ref(false)
const convError = ref(null)
const convLoaded = ref(false)

const newType = ref('TASK')
const newRefId = ref('')
const newTitle = ref('')
const createBusy = ref(false)
const createError = ref(null)
const createResult = ref(null)

const conversationId = ref('')
const afterMsgId = ref('0')
const msgBusy = ref(false)
const msgError = ref(null)
const messages = ref([])
const msgLoaded = ref(false)

const senderId = ref('')
const msgType = ref('TEXT')
const content = ref('')
const fileAssetId = ref('')
const sendBusy = ref(false)
const sendError = ref(null)
const sendResult = ref(null)

const markMsgId = ref('')
const markBusy = ref(false)
const markError = ref(null)
const markResult = ref(null)

const wsStatus = ref('closed')
const wsSubscribedId = ref('')
const wsError = ref(null)
const wsEvents = ref([])
let wsSocket = null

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

function parseNonNegativeInt(raw) {
  const text = String(raw ?? '').trim()
  if (!/^\d+$/.test(text)) return null
  const value = Number(text)
  return Number.isSafeInteger(value) && value >= 0 ? value : null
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

function nowLabel() {
  const date = new Date()
  const pad = (value) => String(value).padStart(2, '0')
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

function mergeMessages(incoming) {
  if (!Array.isArray(incoming) || !incoming.length) return
  const byId = new Map(messages.value.map((item) => [item.id, item]))
  incoming.forEach((item) => {
    if (item && item.id !== undefined && item.id !== null) byId.set(item.id, item)
  })
  messages.value = [...byId.values()].sort((a, b) => Number(a.id) - Number(b.id))
}

function prettyJson(value) {
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

async function handleLoadConversations() {
  if (convBusy.value) return
  convError.value = null
  convBusy.value = true
  try {
    const data = await listConversations()
    conversations.value = Array.isArray(data) ? data : []
    convLoaded.value = true
  } catch (cause) {
    convError.value = describeError(cause)
  } finally {
    convBusy.value = false
  }
}

function selectConversation(item) {
  conversationId.value = String(item.id)
  msgError.value = null
  messages.value = []
  msgLoaded.value = false
}

async function handleCreateConversation() {
  if (createBusy.value) return
  createError.value = null
  createResult.value = null
  if (!CONVERSATION_TYPES.includes(newType.value)) {
    createError.value = validationError('会话类型只能选择任务、文档、复核或单聊')
    return
  }
  const title = newTitle.value.trim()
  if (!title) {
    createError.value = validationError('标题不能为空')
    return
  }
  const ref = parseOptionalPositiveInt(newRefId.value)
  if (!ref.ok) {
    createError.value = validationError('关联编号可留空，填写时必须为正整数')
    return
  }
  createBusy.value = true
  try {
    createResult.value = await createConversation({
      type: newType.value,
      refId: ref.value,
      title,
    })
    if (createResult.value && createResult.value.conversationId) {
      conversationId.value = String(createResult.value.conversationId)
    }
    await handleLoadConversations()
  } catch (cause) {
    createError.value = describeError(cause)
  } finally {
    createBusy.value = false
  }
}

async function fetchMessages(convId, after) {
  const data = await listMessages(convId, after)
  const list = Array.isArray(data) ? data : []
  if (after === 0) {
    messages.value = [...list].sort((a, b) => Number(a.id) - Number(b.id))
  } else {
    mergeMessages(list)
  }
  msgLoaded.value = true
}

async function handleLoadMessages() {
  if (msgBusy.value) return
  msgError.value = null
  const convId = parsePositiveInt(conversationId.value)
  if (convId === null) {
    msgError.value = validationError('会话编号必须为正整数')
    return
  }
  const after = parseNonNegativeInt(afterMsgId.value === '' ? '0' : afterMsgId.value)
  if (after === null) {
    msgError.value = validationError('起始消息编号必须为非负整数')
    return
  }
  msgBusy.value = true
  try {
    await fetchMessages(convId, after)
  } catch (cause) {
    msgError.value = describeError(cause)
  } finally {
    msgBusy.value = false
  }
}

async function handleSendMessage() {
  if (sendBusy.value) return
  sendError.value = null
  sendResult.value = null
  const convId = parsePositiveInt(conversationId.value)
  if (convId === null) {
    sendError.value = validationError('会话编号必须为正整数')
    return
  }
  const sender = parseOptionalPositiveInt(senderId.value)
  if (!sender.ok) {
    sendError.value = validationError('发送人编号可留空，填写时必须为正整数')
    return
  }
  if (!MESSAGE_TYPES.includes(msgType.value)) {
    sendError.value = validationError('消息类型只能选择文字、文件或系统提示')
    return
  }
  const text = content.value.trim()
  if (msgType.value !== 'FILE' && !text) {
    sendError.value = validationError('文字或系统提示消息的内容不能为空')
    return
  }
  let assetId = null
  if (msgType.value === 'FILE') {
    assetId = parsePositiveInt(fileAssetId.value)
    if (assetId === null) {
      sendError.value = validationError('文件消息的附件编号必须为正整数')
      return
    }
  }
  sendBusy.value = true
  try {
    sendResult.value = await sendMessage(convId, {
      senderId: sender.value,
      content: text,
      msgType: msgType.value,
      fileAssetId: assetId,
    })
    try {
      await fetchMessages(convId, 0)
    } catch {
      // 发送成功但刷新列表失败时保留发送结果，不覆盖成功提示
    }
  } catch (cause) {
    sendError.value = describeError(cause)
  } finally {
    sendBusy.value = false
  }
}

async function handleMarkRead() {
  if (markBusy.value) return
  markError.value = null
  markResult.value = null
  const convId = parsePositiveInt(conversationId.value)
  if (convId === null) {
    markError.value = validationError('会话编号必须为正整数')
    return
  }
  const msgId = parsePositiveInt(markMsgId.value)
  if (msgId === null) {
    markError.value = validationError('消息编号必须为正整数')
    return
  }
  markBusy.value = true
  try {
    markResult.value = await markRead(convId, msgId)
  } catch (cause) {
    markError.value = describeError(cause)
  } finally {
    markBusy.value = false
  }
}

function handleConnectWs() {
  wsError.value = null
  const convId = parsePositiveInt(conversationId.value)
  if (convId === null) {
    wsError.value = validationError('请先填写正整数会话编号再连接实时推送')
    return
  }
  if (wsSocket) {
    try {
      wsSocket.close()
    } catch {
      // 忽略关闭旧连接的异常
    }
    wsSocket = null
  }
  wsStatus.value = 'connecting'
  wsSubscribedId.value = String(convId)
  wsSocket = subscribeConversation(convId, {
    onOpen() {
      wsStatus.value = 'open'
    },
    onMessage(payload) {
      wsEvents.value = [{ time: nowLabel(), payload }, ...wsEvents.value].slice(0, 50)
      const pushConvId = payload && payload.conversationId !== undefined ? String(payload.conversationId) : ''
      if (pushConvId && pushConvId === String(convId) && payload.messageId) {
        const known = messages.value.some((item) => String(item.id) === String(payload.messageId))
        if (!known) {
          mergeMessages([
            {
              id: payload.messageId,
              conversationId: payload.conversationId,
              senderId: payload.senderId ?? null,
              content: payload.content ?? '',
              msgType: payload.msgType ?? 'TEXT',
              fileAssetId: payload.fileAssetId ?? null,
              createdAt: nowLabel(),
              fileUrl: payload.fileUrl ?? null,
            },
          ])
        }
        msgLoaded.value = true
      }
    },
    onClose() {
      wsStatus.value = 'closed'
    },
    onError() {
      if (wsStatus.value !== 'closed') wsStatus.value = 'error'
    },
  })
}

function handleDisconnectWs() {
  if (wsSocket) {
    try {
      wsSocket.close()
    } catch {
      // 忽略关闭异常
    }
    wsSocket = null
  }
  wsStatus.value = 'closed'
}

onBeforeUnmount(() => {
  if (wsSocket) {
    try {
      wsSocket.close()
    } catch {
      // 忽略关闭异常
    }
    wsSocket = null
  }
})
</script>

<template>
  <section class="page-shell chat-view">
    <header class="page-head">
      <h1 class="page-title">会话</h1>
      <p class="page-subtitle">查看会话列表、发起新会话、收发消息与标记已读，新消息会自动出现在列表中。</p>
    </header>

    <div class="two-col">
      <section class="card ui-card panel" aria-labelledby="conv-title">
        <div class="panel-head">
          <h2 id="conv-title" class="panel-title">会话列表（演示用户）</h2>
          <button type="button" class="btn" :disabled="convBusy" @click="handleLoadConversations">
            {{ convBusy ? '加载中...' : '刷新会话列表' }}
          </button>
        </div>
        <p class="panel-desc">选择或新建会话，查看未读消息数量。</p>

        <div v-if="convError" class="error-banner" role="alert">
          <span v-if="convError.code" class="error-code font-mono">{{ convError.code }}</span>
          <span>{{ convError.message }}</span>
        </div>
        <p v-if="convLoaded && !conversations.length" class="state-empty">该用户暂无会话</p>
        <div v-else-if="conversations.length" class="table-scroll">
          <table class="dense-table ui-table">
            <thead>
              <tr>
                <th>编号</th>
                <th>类型</th>
                <th>关联编号</th>
                <th>标题</th>
                <th>最近消息时间</th>
                <th>未读</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in conversations" :key="item.id">
                <td class="font-mono">{{ item.id }}</td>
                <td>{{ conversationTypeText(item.type) }}</td>
                <td class="font-mono">{{ item.refId ?? '—' }}</td>
                <td>{{ item.title }}</td>
                <td class="font-mono">{{ item.lastMsgAt ?? '—' }}</td>
                <td class="font-mono">{{ item.unreadCount }}</td>
                <td class="row-actions">
                  <button type="button" class="link-button" @click="selectConversation(item)">
                    选中
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="state-empty">点击「刷新会话列表」加载当前用户的会话。</p>
      </section>

      <section class="card ui-card panel" aria-labelledby="create-conv-title">
        <h2 id="create-conv-title" class="panel-title">创建或加入会话</h2>
        <p class="panel-desc">
          填写标题并选择类型（任务、文档、复核、单聊），发起新的对话。
        </p>

        <div v-if="createError" class="error-banner" role="alert">
          <span v-if="createError.code" class="error-code font-mono">{{ createError.code }}</span>
          <span>{{ createError.message }}</span>
        </div>
        <div v-if="createResult" class="success-banner" role="status">
          会话已就绪，会话编号：<span class="font-mono">{{ createResult.conversationId }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleCreateConversation">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="new-type">会话类型</label>
              <BaseSelect id="new-type" v-model="newType" :options="conversationTypeOptions" />
            </div>
            <div class="field">
              <label class="field-label" for="new-ref">关联编号（可空）</label>
              <input id="new-ref" v-model="newRefId" class="field-input ui-input" type="number" min="1" />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="new-title">标题</label>
            <input
              id="new-title"
              v-model="newTitle"
              class="field-input ui-input"
              type="text"
              required
              aria-label="会话标题"
            />
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="createBusy">
              {{ createBusy ? '提交中...' : '创建或加入' }}
            </button>
          </div>
        </form>
      </section>
    </div>

    <div class="two-col">
      <section class="card ui-card panel" aria-labelledby="msg-list-title">
        <h2 id="msg-list-title" class="panel-title">消息列表</h2>
        <p class="panel-desc">
          按消息编号增量拉取并推进已读；文件消息会附带限时下载链接。
        </p>

        <div v-if="msgError" class="error-banner" role="alert">
          <span v-if="msgError.code" class="error-code font-mono">{{ msgError.code }}</span>
          <span>{{ msgError.message }}</span>
        </div>

        <form class="query-bar" @submit.prevent="handleLoadMessages">
          <div class="field">
            <label class="field-label" for="msg-conv">会话编号</label>
            <input
              id="msg-conv"
              v-model="conversationId"
              class="field-input field-input--compact ui-input"
              type="number"
              min="1"
              required
              aria-label="消息所属会话编号"
            />
          </div>
          <div class="field">
            <label class="field-label" for="msg-after">起始消息编号</label>
            <input
              id="msg-after"
              v-model="afterMsgId"
              class="field-input field-input--compact ui-input"
              type="number"
              min="0"
              aria-label="增量拉取起始消息编号"
            />
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="msgBusy">
              {{ msgBusy ? '拉取中...' : '拉取消息' }}
            </button>
          </div>
        </form>

        <p v-if="msgLoaded && !messages.length" class="state-empty">该会话暂无消息</p>
        <div v-else-if="messages.length" class="table-scroll">
          <table class="dense-table ui-table">
            <thead>
              <tr>
                <th>编号</th>
                <th>发送人编号</th>
                <th>消息类型</th>
                <th>内容</th>
                <th>附件编号</th>
                <th>时间</th>
                <th>附件</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in messages" :key="item.id">
                <td class="font-mono">{{ item.id }}</td>
                <td class="font-mono">{{ item.senderId ?? '—' }}</td>
                <td>{{ messageTypeText(item.msgType) }}</td>
                <td class="msg-content">{{ item.content }}</td>
                <td class="font-mono">{{ item.fileAssetId ?? '—' }}</td>
                <td class="font-mono">{{ item.createdAt ?? '—' }}</td>
                <td>
                  <a
                    v-if="item.fileUrl"
                    class="download-link"
                    :href="item.fileUrl"
                    target="_blank"
                    rel="noopener"
                    >下载文件</a
                  >
                  <span v-else class="muted">—</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="state-empty">填写会话编号后点击「拉取消息」。</p>
      </section>

      <section class="card ui-card panel" aria-labelledby="send-title">
        <h2 id="send-title" class="panel-title">发送消息</h2>
        <p class="panel-desc">
          输入内容并选择类型（文字、文件、系统提示）后发送。
        </p>

        <div v-if="sendError" class="error-banner" role="alert">
          <span v-if="sendError.code" class="error-code font-mono">{{ sendError.code }}</span>
          <span>{{ sendError.message }}</span>
        </div>
        <div v-if="sendResult" class="send-result" role="status">
          <dl class="meta-grid">
            <div class="meta-item">
              <dt>消息编号</dt>
              <dd class="font-mono">{{ sendResult.messageId }}</dd>
            </div>
            <div class="meta-item">
              <dt>附件编号</dt>
              <dd class="font-mono">{{ sendResult.fileAssetId ?? '—' }}</dd>
            </div>
            <div v-if="sendResult.fileUrl" class="meta-item meta-item--wide">
              <dt>下载链接（300 秒内有效）</dt>
              <dd>
                <a class="download-link" :href="sendResult.fileUrl" target="_blank" rel="noopener"
                  >下载文件</a
                >
              </dd>
            </div>
          </dl>
        </div>

        <form class="stack-form" @submit.prevent="handleSendMessage">
          <div class="field-row">
            <div class="field">
              <label class="field-label" for="send-sender">发送人编号（可空，默认 1）</label>
              <input id="send-sender" v-model="senderId" class="field-input ui-input" type="number" min="1" />
            </div>
            <div class="field">
              <label class="field-label" for="send-type">消息类型</label>
              <BaseSelect id="send-type" v-model="msgType" :options="messageTypeOptions" />
            </div>
          </div>
          <div class="field">
            <label class="field-label" for="send-content">内容（文件消息可空）</label>
            <textarea
              id="send-content"
              v-model="content"
              class="field-input field-textarea ui-textarea"
              rows="3"
              aria-label="消息文本内容"
            ></textarea>
          </div>
          <div v-if="msgType === 'FILE'" class="field">
            <label class="field-label" for="send-file">附件编号</label>
            <input
              id="send-file"
              v-model="fileAssetId"
              class="field-input ui-input"
              type="number"
              min="1"
              aria-label="文件消息附件编号"
            />
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="sendBusy">
              {{ sendBusy ? '发送中...' : '发送消息' }}
            </button>
          </div>
        </form>
      </section>
    </div>

    <div class="two-col">
      <section class="card ui-card panel" aria-labelledby="ws-title">
        <div class="panel-head">
          <h2 id="ws-title" class="panel-title">实时推送</h2>
          <span class="status-badge" :class="`ws-status--${wsStatus}`">{{ wsStatusText(wsStatus) }}</span>
        </div>
        <p class="panel-desc">
          连接后自动订阅当前会话，新消息会自动出现在列表中。
        </p>

        <div v-if="wsError" class="error-banner" role="alert">
          <span v-if="wsError.code" class="error-code font-mono">{{ wsError.code }}</span>
          <span>{{ wsError.message }}</span>
        </div>

        <div class="form-actions">
          <button type="button" class="btn btn-primary" @click="handleConnectWs">连接并订阅</button>
          <button type="button" class="btn" :disabled="wsStatus === 'closed'" @click="handleDisconnectWs">
            断开
          </button>
          <span v-if="wsSubscribedId" class="form-hint"
            >已订阅会话 <span class="font-mono">{{ wsSubscribedId }}</span></span
          >
        </div>

        <p v-if="!wsEvents.length" class="state-empty">暂无推送事件，连接后发送一条消息即可看到实时推送。</p>
        <ul v-else class="ws-events">
          <li v-for="(event, index) in wsEvents" :key="`${event.time}-${index}`" class="ws-event">
            <span class="font-mono ws-time">{{ event.time }}</span>
            <pre class="payload-text font-mono">{{ prettyJson(event.payload) }}</pre>
          </li>
        </ul>
      </section>

      <section class="card ui-card panel" aria-labelledby="read-title">
        <h2 id="read-title" class="panel-title">标记已读</h2>
        <p class="panel-desc">
          仅推进演示用户的已读游标，取较大值。
        </p>

        <div v-if="markError" class="error-banner" role="alert">
          <span v-if="markError.code" class="error-code font-mono">{{ markError.code }}</span>
          <span>{{ markError.message }}</span>
        </div>
        <div v-if="markResult" class="success-banner" role="status">
          已读已推进。
        </div>

        <form class="stack-form" @submit.prevent="handleMarkRead">
          <div class="field">
            <label class="field-label" for="mark-msg">消息编号（复用上方会话编号）</label>
            <input
              id="mark-msg"
              v-model="markMsgId"
              class="field-input ui-input"
              type="number"
              min="1"
              required
              aria-label="已读游标消息编号"
            />
          </div>
          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="markBusy">
              {{ markBusy ? '提交中...' : '标记已读' }}
            </button>
          </div>
        </form>
      </section>
    </div>
  </section>
</template>

<style scoped>
.chat-view {
  min-width: 0;
}

.panel-desc,
.form-hint,
.muted {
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
  min-width: 0;
}

.panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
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

.field-textarea {
  min-height: 84px;
  resize: vertical;
  line-height: 1.5;
}

.field-input--compact {
  width: 180px;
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

.send-result {
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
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

.meta-item--wide {
  grid-column: 1 / -1;
}

.table-scroll {
  overflow-x: auto;
}

.dense-table th,
.dense-table td {
  white-space: nowrap;
}

.dense-table td.msg-content {
  white-space: normal;
  word-break: break-word;
  min-width: 120px;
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
  cursor: pointer;
}

.link-button:hover:not(:disabled) {
  text-decoration: underline;
}

.download-link {
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 500;
  text-decoration: none;
}

.download-link:hover {
  text-decoration: underline;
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

.ws-status--open {
  border-color: rgba(22, 163, 74, 0.4);
  color: var(--color-success);
}

.ws-status--error {
  border-color: rgba(220, 38, 38, 0.4);
  color: var(--color-danger);
}

.ws-events {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
  max-height: 320px;
  overflow-y: auto;
}

.ws-event {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
}

.ws-time {
  color: var(--color-text-muted);
  font-size: 11px;
}

.payload-text {
  margin: 0;
  max-height: 160px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12px;
  color: var(--color-text);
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
  .meta-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .field-input--compact {
    width: 100%;
  }
}
</style>
