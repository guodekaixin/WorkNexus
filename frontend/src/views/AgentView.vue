<script setup>
import { computed, onMounted, ref } from 'vue'
import { initializeMcp, listTools, callTool } from '../api/agent'

const TOOL_TEMPLATES = {
  query_documents: { keyword: '', limit: 5 },
  submit_import: {
    workspaceId: 1,
    operatorId: 101,
    fileName: 'mcp-demo.txt',
    mime: 'text/plain',
    sizeBytes: 128,
  },
  create_task_draft: {
    name: 'MCP 草稿任务书',
    itemsJson: '[{"title":"草稿项"}]',
    createdBy: 101,
  },
}

const templates = Object.fromEntries(
  Object.entries(TOOL_TEMPLATES).map(([name, value]) => [name, JSON.stringify(value, null, 2)]),
)

const serverInfo = ref(null)
const protocolVersion = ref('')
const tools = ref([])
const listBusy = ref(false)
const listLoaded = ref(false)
const listError = ref(null)
const listElapsedMs = ref(null)

const selectedTool = ref('')
const argumentsText = ref('')
const callBusy = ref(false)
const callError = ref(null)
const callResult = ref(null)

const selectedToolDef = computed(() => tools.value.find((t) => t.name === selectedTool.value) || null)

const protocolRows = computed(() => [
  { label: 'endpoint', value: 'POST /mcp' },
  { label: 'transport', value: 'JSON-RPC 2.0 over HTTP' },
  { label: 'protocolVersion', value: protocolVersion.value || '—' },
  { label: 'server', value: serverInfo.value ? `${serverInfo.value.name} ${serverInfo.value.version}` : '—' },
])

function describeError(cause) {
  const code = cause && cause.code !== undefined && cause.code !== null ? String(cause.code) : ''
  const message = (cause && cause.message) || '请求失败，请稍后重试'
  return { code, message }
}

function validationError(message) {
  return { code: 'VALIDATION', message }
}

function toolProperties(tool) {
  const schema = tool && tool.inputSchema ? tool.inputSchema : {}
  const props = schema.properties && typeof schema.properties === 'object' ? schema.properties : {}
  const required = Array.isArray(schema.required) ? schema.required : []
  return Object.entries(props).map(([name, spec]) => {
    const def = spec && typeof spec === 'object' ? spec : {}
    const extra = []
    if (def.default !== undefined) extra.push(`default=${JSON.stringify(def.default)}`)
    if (Array.isArray(def.enum)) extra.push(`enum=${def.enum.join('|')}`)
    if (def.maximum !== undefined) extra.push(`max=${def.maximum}`)
    return {
      name,
      type: def.type || 'any',
      required: required.includes(name),
      description: def.description || '',
      extra: extra.join(' · '),
    }
  })
}

async function handleList() {
  if (listBusy.value) return
  listBusy.value = true
  listError.value = null
  const started = performance.now()
  try {
    const [init, listed] = await Promise.all([initializeMcp(), listTools()])
    protocolVersion.value = init && init.protocolVersion ? init.protocolVersion : ''
    serverInfo.value = init && init.serverInfo ? init.serverInfo : null
    const list = listed && Array.isArray(listed.tools) ? listed.tools : []
    tools.value = list
    listLoaded.value = true
    listElapsedMs.value = Math.round(performance.now() - started)
    if (!list.some((t) => t.name === selectedTool.value)) {
      selectedTool.value = ''
      argumentsText.value = ''
    }
  } catch (cause) {
    listError.value = describeError(cause)
  } finally {
    listBusy.value = false
  }
}

function handleToolChange() {
  argumentsText.value = templates[selectedTool.value] || '{}'
  callError.value = null
  callResult.value = null
}

function parseArguments() {
  const raw = argumentsText.value.trim()
  if (!raw) {
    return { error: validationError('arguments 不能为空（至少传 {}）') }
  }
  let parsed
  try {
    parsed = JSON.parse(raw)
  } catch {
    return { error: validationError('arguments 不是合法的 JSON') }
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return { error: validationError('arguments 必须是 JSON 对象') }
  }
  return { value: parsed }
}

function prettyText(text) {
  if (typeof text !== 'string') return String(text)
  const trimmed = text.trim()
  if (!trimmed) return text
  try {
    return JSON.stringify(JSON.parse(trimmed), null, 2)
  } catch {
    return text
  }
}

async function handleCall() {
  if (callBusy.value) return
  callError.value = null
  callResult.value = null
  if (!selectedTool.value) {
    callError.value = validationError('请先加载工具清单并选择工具')
    return
  }
  const parsed = parseArguments()
  if (parsed.error) {
    callError.value = parsed.error
    return
  }
  callBusy.value = true
  const started = performance.now()
  try {
    const result = await callTool(selectedTool.value, parsed.value)
    const content = result && Array.isArray(result.content) ? result.content : []
    const text = content
      .map((item) => (item && typeof item.text === 'string' ? item.text : ''))
      .filter((part) => part !== '')
      .join('\n')
    callResult.value = {
      tool: selectedTool.value,
      isError: Boolean(result && result.isError),
      text,
      pretty: prettyText(text),
      elapsedMs: Math.round(performance.now() - started),
    }
  } catch (cause) {
    callError.value = describeError(cause)
  } finally {
    callBusy.value = false
  }
}

onMounted(() => {
  handleList()
})
</script>

<template>
  <section class="agent-view">
    <header class="page-header">
      <h1 class="page-title">Agent 与 MCP</h1>
      <p class="page-subtitle">MCP 控制台：POST /mcp（JSON-RPC 2.0）的 initialize、tools/list 与 tools/call</p>
    </header>

    <div class="two-col">
      <section class="card panel" aria-labelledby="mcp-list-title">
        <h2 id="mcp-list-title" class="panel-title">MCP 工具清单</h2>
        <p class="panel-desc">
          页面打开时自动加载；点击按钮会同时调用 initialize 与 tools/list，读取后端外放的工具定义与协议信息。
        </p>

        <div v-if="listError" class="error-banner" role="alert">
          <span v-if="listError.code" class="error-code font-mono">{{ listError.code }}</span>
          <span>{{ listError.message }}</span>
        </div>

        <div class="form-actions">
          <button type="button" class="btn btn-primary" :disabled="listBusy" @click="handleList">
            {{ listBusy ? '加载中...' : '加载工具清单' }}
          </button>
          <span v-if="listLoaded" class="form-hint">
            共 {{ tools.length }} 个工具<span v-if="listElapsedMs !== null"> · {{ listElapsedMs }} ms</span>
          </span>
        </div>

        <p v-if="!listLoaded && !listBusy" class="empty-hint">尚未加载工具清单。</p>
        <p v-else-if="listLoaded && !tools.length" class="empty-hint">后端未返回任何工具。</p>

        <ul v-if="tools.length" class="tool-list">
          <li v-for="tool in tools" :key="tool.name" class="tool-card">
            <div class="tool-head">
              <span class="tool-name font-mono">{{ tool.name }}</span>
              <span v-for="item in toolProperties(tool).filter((p) => p.required)" :key="item.name" class="tool-chip">
                必填 {{ item.name }}
              </span>
            </div>
            <p class="tool-desc">{{ tool.description }}</p>
            <ul class="prop-list">
              <li v-for="prop in toolProperties(tool)" :key="prop.name" class="prop-item">
                <div class="prop-head">
                  <span class="prop-name font-mono">{{ prop.name }}</span>
                  <span class="prop-type font-mono">{{ prop.type }}</span>
                  <span v-if="prop.required" class="prop-required">required</span>
                  <span v-if="prop.extra" class="prop-extra font-mono">{{ prop.extra }}</span>
                </div>
                <p class="prop-desc">{{ prop.description }}</p>
              </li>
            </ul>
          </li>
        </ul>

        <div class="divider"></div>
        <h3 class="block-title">协议信息</h3>
        <dl class="meta-grid">
          <div v-for="row in protocolRows" :key="row.label" class="meta-item">
            <dt class="font-mono">{{ row.label }}</dt>
            <dd class="font-mono">{{ row.value }}</dd>
          </div>
        </dl>
      </section>

      <section class="card panel" aria-labelledby="mcp-call-title">
        <h2 id="mcp-call-title" class="panel-title">tools/call 调用</h2>
        <p class="panel-desc">
          选择工具、编辑 JSON 对象参数后调用；业务级失败由后端在 result.isError 中返回，传输/JSON-RPC 失败显示为错误条。
        </p>

        <div v-if="callError" class="error-banner" role="alert">
          <span v-if="callError.code" class="error-code font-mono">{{ callError.code }}</span>
          <span>{{ callError.message }}</span>
        </div>

        <form class="stack-form" @submit.prevent="handleCall">
          <div class="field">
            <label class="field-label" for="mcp-tool">工具 name</label>
            <select id="mcp-tool" v-model="selectedTool" class="field-input" @change="handleToolChange">
              <option value="">请选择工具</option>
              <option v-for="tool in tools" :key="tool.name" :value="tool.name">{{ tool.name }}</option>
            </select>
            <p v-if="selectedToolDef" class="form-hint">{{ selectedToolDef.description }}</p>
          </div>

          <div class="field">
            <label class="field-label" for="mcp-arguments">arguments（JSON 对象）</label>
            <textarea
              id="mcp-arguments"
              v-model="argumentsText"
              class="field-input field-textarea font-mono"
              rows="10"
              spellcheck="false"
            ></textarea>
          </div>

          <div class="form-actions">
            <button type="submit" class="btn btn-primary" :disabled="callBusy">
              {{ callBusy ? '调用中...' : '调用工具' }}
            </button>
          </div>
        </form>

        <div v-if="callResult" class="result-box" role="status">
          <div v-if="!callResult.isError" class="success-banner">
            <span>tools/call 返回成功（isError=false）</span>
          </div>
          <div v-else class="error-banner">
            <span>工具返回业务错误（isError=true），详见下方文本</span>
          </div>
          <dl class="meta-grid">
            <div class="meta-item">
              <dt>name</dt>
              <dd class="font-mono">{{ callResult.tool }}</dd>
            </div>
            <div class="meta-item">
              <dt>isError</dt>
              <dd class="font-mono">{{ callResult.isError }}</dd>
            </div>
            <div class="meta-item">
              <dt>耗时</dt>
              <dd class="font-mono">{{ callResult.elapsedMs }} ms</dd>
            </div>
          </dl>
          <pre class="result-pre" aria-label="工具返回文本">{{ callResult.pretty }}</pre>
        </div>
        <p v-else-if="!callBusy" class="empty-hint">选择工具并填写 JSON 参数后点击「调用工具」。</p>
      </section>
    </div>
  </section>
</template>

<style scoped>
.agent-view {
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
.panel-desc {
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

.block-title {
  color: var(--color-text);
  font-size: 13px;
  font-weight: 700;
}

.divider {
  height: 1px;
  background: var(--color-border);
}

.empty-hint,
.form-hint {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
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

.tool-list,
.prop-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.tool-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-background);
  min-width: 0;
}

.tool-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.tool-name {
  color: var(--color-primary);
  font-size: 13px;
  font-weight: 700;
}

.tool-chip {
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--color-accent-soft);
  color: var(--color-primary);
  font-size: 11px;
  font-weight: 600;
}

.tool-desc {
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.prop-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 6px 8px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  min-width: 0;
}

.prop-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.prop-name {
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
}

.prop-type {
  color: var(--color-text-muted);
  font-size: 11px;
}

.prop-required {
  color: var(--color-warning);
  font-size: 11px;
  font-weight: 600;
}

.prop-extra {
  color: var(--color-text-muted);
  font-size: 11px;
  word-break: break-word;
}

.prop-desc {
  color: var(--color-text-muted);
  font-size: 12px;
  line-height: 1.5;
  word-break: break-word;
}

.result-box {
  display: flex;
  flex-direction: column;
  gap: 10px;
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

.result-pre {
  margin: 0;
  padding: 12px;
  max-height: 360px;
  overflow-y: auto;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-card);
  color: var(--color-text);
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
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
  .meta-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .panel {
    padding: 16px;
  }
}
</style>
