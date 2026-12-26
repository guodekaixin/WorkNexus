import { get, post } from './client'

const BASE = '/assistant'

function sessionPath(id) {
  return `${BASE}/sessions/${encodeURIComponent(id)}`
}

function resultPath(id) {
  return `${BASE}/results/${encodeURIComponent(id)}`
}

export function createSession(body = {}) {
  return post(`${BASE}/sessions`, body)
}

export function listSessions() {
  return get(`${BASE}/sessions`)
}

export function getSession(id) {
  return get(sessionPath(id))
}

export function ask(sessionId, content) {
  return post(`${sessionPath(sessionId)}/messages`, { content })
}

export function submitWork(sessionId, body) {
  return post(`${sessionPath(sessionId)}/submit`, body)
}

export function acceptResult(id) {
  return post(`${resultPath(id)}/accept`)
}

export function reviseResult(id, body) {
  return post(`${resultPath(id)}/revise`, body)
}

export function rejectResult(id, reason) {
  const body = reason !== undefined && reason !== null && reason !== '' ? { reason } : {}
  return post(`${resultPath(id)}/reject`, body)
}

export function getResultSteps(id) {
  return get(`${resultPath(id)}/steps`)
}

export function getPendingResults() {
  return get(`${BASE}/results/pending`)
}

export function getCategories() {
  return get(`${BASE}/categories`)
}

export function getTools() {
  return get(`${BASE}/tools`)
}

export function ragAsk(question) { return post(`${BASE}/rag/ask`, { question }) }
