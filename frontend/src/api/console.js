import { get, post, request } from './client'

export function getConsoleSummary() {
  return get('/console/summary')
}

export function getConsoleUsers() {
  return get('/console/users')
}

export function createConsoleUser(body) {
  return post('/console/users', body)
}

export function setConsoleUserStatus(userId, status) {
  return request(`/console/users/${encodeURIComponent(userId)}/status`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ status }),
  })
}

export function getConsoleApprovals() {
  return get('/console/approvals')
}

export function getConsoleAudit() {
  return get('/console/audit')
}

export function submitApproval(body) {
  return post('/approvals', body)
}

export function decideApproval(approvalId, decision) {
  return post(`/approvals/${encodeURIComponent(approvalId)}/decision`, { decision })
}
