import { get, post } from './client'

export function listAuditLogs(params) {
  return get('/audit-logs', params)
}

export function recordCrossScopeRead(body) {
  return post('/audit-logs/cross-scope-read', body)
}
