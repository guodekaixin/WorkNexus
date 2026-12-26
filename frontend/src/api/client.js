const API_BASE = '/api'
const TOKEN_KEY = 'worknexus_token'
const UNAUTHORIZED_EVENT = 'worknexus:unauthorized'

let mcpRequestId = 0

function getToken() {
  try {
    return window.localStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

function clearToken() {
  try {
    window.localStorage.removeItem(TOKEN_KEY)
  } catch {
    // Ignore storage access errors (private mode, disabled storage).
  }
}

function resolveUrl(path) {
  const target = String(path || '')
  if (
    target === API_BASE ||
    target.startsWith(`${API_BASE}/`) ||
    target.startsWith('/mcp') ||
    target.startsWith('/actuator') ||
    target.startsWith('/ws')
  ) {
    return target
  }
  return `${API_BASE}${target.startsWith('/') ? '' : '/'}${target}`
}

function buildQuery(params) {
  if (!params) return ''
  if (params instanceof URLSearchParams) return params.toString()
  const search = new URLSearchParams()
  Object.entries(params).forEach(([key, value]) => {
    if (value === undefined || value === null || value === '') return
    search.append(key, String(value))
  })
  return search.toString()
}

function createApiError(message, { code = null, status = 0, payload = null } = {}) {
  const error = new Error(message)
  error.code = code
  error.status = status
  error.payload = payload
  return error
}

async function parseBody(response) {
  if (response.status === 204) return null
  const text = await response.text()
  if (!text) return null
  const contentType = response.headers.get('content-type') || ''
  if (contentType.includes('application/json')) {
    try {
      return JSON.parse(text)
    } catch {
      return text
    }
  }
  return text
}

function notifyUnauthorized(path) {
  if (typeof window === 'undefined' || typeof window.dispatchEvent !== 'function') return
  window.dispatchEvent(
    new CustomEvent(UNAUTHORIZED_EVENT, { detail: { status: 401, path } }),
  )
}

/**
 * Fetch wrapper with base /api.
 * Non-2xx responses are parsed from {code, message} into an Error carrying code and status.
 */
export async function request(path, options = {}) {
  const { headers: customHeaders, ...rest } = options
  const headers = new Headers(customHeaders || {})
  const token = getToken()
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`)
  }

  const url = resolveUrl(path)
  let response
  try {
    response = await fetch(url, { ...rest, headers })
  } catch (cause) {
    if (cause && cause.name === 'AbortError') throw cause
    throw createApiError('无法连接后端服务，请确认后端已启动', {
      code: 'NETWORK_ERROR',
      status: 0,
    })
  }

  const data = await parseBody(response)

  if (!response.ok) {
    if (response.status === 401) {
      clearToken()
      notifyUnauthorized(url)
    }
    const body = data && typeof data === 'object' ? data : {}
    let message =
      body.message ||
      body.error ||
      (typeof data === 'string' && data) ||
      `请求失败（HTTP ${response.status}）`
    if (response.status === 429) {
      message = body.message || '操作过于频繁，请稍后再试'
    }
    const code = body.code !== undefined && body.code !== null ? String(body.code) : null
    throw createApiError(message, { code, status: response.status, payload: data })
  }

  return data
}

export function get(path, params, options = {}) {
  const query = buildQuery(params)
  const url = query ? `${path}${path.includes('?') ? '&' : '?'}${query}` : path
  return request(url, { ...options, method: 'GET' })
}

function jsonRequestOptions(method, body, options = {}) {
  const headers = new Headers(options.headers || {})
  headers.set('Content-Type', 'application/json')
  return {
    ...options,
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  }
}

export function post(path, body, options = {}) {
  return request(path, jsonRequestOptions('POST', body, options))
}

export function put(path, body, options = {}) {
  return request(path, jsonRequestOptions('PUT', body, options))
}

export function del(path, options = {}) {
  return request(path, { ...options, method: 'DELETE' })
}

function toFormData(fields) {
  if (fields instanceof FormData) return fields
  const formData = new FormData()
  if (fields && typeof fields === 'object') {
    Object.entries(fields).forEach(([key, value]) => {
      if (value === undefined || value === null) return
      if (Array.isArray(value)) {
        value.forEach((item) => formData.append(key, item))
      } else {
        formData.append(key, value)
      }
    })
  }
  return formData
}

export function upload(path, formData, options = {}) {
  const body = toFormData(formData)
  const headers = new Headers(options.headers || {})
  // Let the browser set the multipart boundary automatically.
  headers.delete('Content-Type')
  return request(path, { ...options, method: 'POST', headers, body })
}

/**
 * JSON-RPC 2.0 call to the backend MCP endpoint (POST /mcp).
 * Resolves with the JSON-RPC `result`; rejects on transport or JSON-RPC errors.
 */
export async function mcp(method, params) {
  mcpRequestId += 1
  const payload = { jsonrpc: '2.0', id: mcpRequestId, method }
  if (params !== undefined) payload.params = params
  const data = await request('/mcp', jsonRequestOptions('POST', payload))
  if (data && typeof data === 'object' && data.error) {
    throw createApiError(data.error.message || 'MCP 调用失败', {
      code: data.error.code ?? null,
      status: 200,
      payload: data,
    })
  }
  return data && typeof data === 'object' && 'result' in data ? data.result : data
}

/**
 * Opens a WebSocket to /ws/notify and subscribes to the conversation topic on open.
 * handlers: { onMessage(payload, event), onOpen(event), onClose(event), onError(event) }
 */
export function wsSubscribe(conversationId, handlers = {}) {
  const { onMessage, onOpen, onClose, onError } = handlers
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
  const socket = new WebSocket(`${protocol}//${window.location.host}/ws/notify`)
  const subscribeCommand = JSON.stringify({
    action: 'subscribe',
    topic: `/topic/conversation/${conversationId}`,
  })

  socket.addEventListener('open', (event) => {
    socket.send(subscribeCommand)
    if (typeof onOpen === 'function') onOpen(event)
  })

  socket.addEventListener('message', (event) => {
    if (typeof onMessage !== 'function') return
    let payload = event.data
    if (typeof event.data === 'string') {
      try {
        payload = JSON.parse(event.data)
      } catch {
        payload = event.data
      }
    }
    onMessage(payload, event)
  })

  if (typeof onClose === 'function') {
    socket.addEventListener('close', (event) => onClose(event))
  }
  if (typeof onError === 'function') {
    socket.addEventListener('error', (event) => onError(event))
  }

  return socket
}

export default {
  request,
  get,
  post,
  put,
  upload,
  mcp,
  wsSubscribe,
}
