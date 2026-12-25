import { get, post } from './client'

let statePromise = null

/**
 * Reads the bootstrap state once per browser session and caches the result.
 * A failed request is not cached so the next call can retry.
 */
export function getBootstrapState() {
  if (!statePromise) {
    statePromise = get('/bootstrap/state').catch((cause) => {
      statePromise = null
      throw cause
    })
  }
  return statePromise
}

/**
 * Creates the unique top-level account on first visit and marks the cached
 * bootstrap state as initialized so later guards see the new state.
 */
export async function createTopAdmin(payload) {
  const result = await post('/bootstrap/top-admin', payload)
  statePromise = Promise.resolve({ initialized: true, topAdminExists: true })
  return result
}

export default {
  getBootstrapState,
  createTopAdmin,
}
