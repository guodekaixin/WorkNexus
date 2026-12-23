import { get, post } from './client'

// Storage keys shared with client.js. client.js keeps its TOKEN_KEY module-private,
// so the same literal key name is declared here for the auth helpers.
export const TOKEN_KEY = 'worknexus_token'
export const USER_KEY = 'worknexus_user'

function safeGet(key) {
  try {
    if (typeof window === 'undefined') return null
    return window.localStorage.getItem(key)
  } catch {
    return null
  }
}

function safeSet(key, value) {
  try {
    if (typeof window === 'undefined') return
    window.localStorage.setItem(key, value)
  } catch {
    // Ignore storage access errors (private mode, disabled storage).
  }
}

function safeRemove(key) {
  try {
    if (typeof window === 'undefined') return
    window.localStorage.removeItem(key)
  } catch {
    // Ignore storage access errors (private mode, disabled storage).
  }
}

function toStringList(value) {
  if (!Array.isArray(value)) return []
  return value.filter((item) => typeof item === 'string')
}

function normalizeUser(source) {
  if (!source || typeof source !== 'object') return null
  return {
    userId: source.userId ?? null,
    username: typeof source.username === 'string' ? source.username : '',
    roles: toStringList(source.roles),
    permissions: toStringList(source.permissions),
    expiresAt: source.expiresAt ?? null,
  }
}

/**
 * POST /api/auth/login, then persist the token and profile in localStorage.
 * Resolves with { token, user }.
 */
export async function login(username, password) {
  const data = await post('/auth/login', { username, password })
  if (!data || typeof data !== 'object' || typeof data.token !== 'string' || !data.token) {
    const error = new Error('登录响应缺少令牌')
    error.code = 'INVALID_RESPONSE'
    throw error
  }
  const user = normalizeUser(data)
  safeSet(TOKEN_KEY, data.token)
  safeSet(USER_KEY, JSON.stringify(user))
  return { token: data.token, user }
}

/**
 * GET /api/auth/me using the stored bearer token.
 */
export function fetchMe() {
  return get('/auth/me')
}

/**
 * Clears the stored token and profile.
 */
export function logout() {
  safeRemove(TOKEN_KEY)
  safeRemove(USER_KEY)
}

export function getStoredToken() {
  const token = safeGet(TOKEN_KEY)
  return token && token.trim() ? token : null
}

/**
 * Reads the cached user profile safely; returns null when absent or malformed.
 */
export function getStoredUser() {
  const raw = safeGet(USER_KEY)
  if (!raw) return null
  try {
    const parsed = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null
    return normalizeUser(parsed)
  } catch {
    return null
  }
}
