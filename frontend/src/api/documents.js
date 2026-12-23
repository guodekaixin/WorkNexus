import { get, post } from './client'

export function shareDocument(documentId, body) {
  return post(`/documents/${documentId}/share`, body)
}

export function distributeDocument(documentId, body) {
  return post(`/documents/${documentId}/distribute`, body)
}

export function acceptDistribution(distributionId, userId) {
  return post(`/distributions/${distributionId}/accept`, { userId })
}

export function rejectDistribution(distributionId, userId) {
  return post(`/distributions/${distributionId}/reject`, { userId })
}

export function revokeDistribution(distributionId, userId) {
  return post(`/distributions/${distributionId}/revoke`, { userId })
}

export function listMyDistributions(userId, box) {
  return get('/distributions/mine', box ? { userId, box } : { userId })
}

export function viewDocument(documentId, userId) {
  return get(`/documents/${documentId}/view`, { userId })
}

export function expireAcl() {
  return post('/documents/acl/expire', {})
}
