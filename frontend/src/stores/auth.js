import { computed, reactive, ref } from 'vue'
import {
  getStoredToken,
  getStoredUser,
  login as loginRequest,
  logout as clearAuthStorage,
} from '../api/auth'

const DEMO_STORAGE_KEY = 'worknexus_demo'
const UNAUTHORIZED_EVENT = 'worknexus:unauthorized'

function readDemoFlag() {
  try {
    if (typeof window === 'undefined') return false
    return window.localStorage.getItem(DEMO_STORAGE_KEY) === '1'
  } catch {
    return false
  }
}

function writeDemoFlag(enabled) {
  try {
    if (typeof window === 'undefined') return
    if (enabled) window.localStorage.setItem(DEMO_STORAGE_KEY, '1')
    else window.localStorage.removeItem(DEMO_STORAGE_KEY)
  } catch {
    // Ignore storage access errors.
  }
}

const user = ref(getStoredUser())
const token = ref(getStoredToken())
// Demo mode is an unauthenticated local preview for backend AUTH_ENABLED=false.
const demoMode = ref(readDemoFlag())
const isAuthenticated = computed(() => Boolean(token.value))

let unauthorizedListenerAttached = false

function handleUnauthorized() {
  token.value = null
  user.value = null
  demoMode.value = false
  clearAuthStorage()
  writeDemoFlag(false)
}

/**
 * Restores token/profile/demo state from localStorage and subscribes once to
 * the client.js unauthorized event so expired sessions clear reactive state.
 */
export function initAuth() {
  token.value = getStoredToken()
  user.value = getStoredUser()
  demoMode.value = readDemoFlag()
  if (
    !unauthorizedListenerAttached &&
    typeof window !== 'undefined' &&
    typeof window.addEventListener === 'function'
  ) {
    window.addEventListener(UNAUTHORIZED_EVENT, handleUnauthorized)
    unauthorizedListenerAttached = true
  }
}

export async function loginAction(username, password) {
  const session = await loginRequest(username, password)
  token.value = session.token
  user.value = session.user
  demoMode.value = false
  writeDemoFlag(false)
  return session.user
}

export function enterDemoMode() {
  clearAuthStorage()
  token.value = null
  user.value = null
  demoMode.value = true
  writeDemoFlag(true)
}

export function logoutAction() {
  clearAuthStorage()
  token.value = null
  user.value = null
  demoMode.value = false
  writeDemoFlag(false)
}

export { user, token, demoMode, isAuthenticated }

export const authStore = reactive({
  user,
  token,
  demoMode,
  isAuthenticated,
  initAuth,
  loginAction,
  enterDemoMode,
  logoutAction,
})

export default authStore
