import { get, post } from './client'

export function createExport(payload) {
  return post('/exports', payload)
}

export function confirmExport(exportId) {
  return post(`/exports/${exportId}/confirm`)
}

export function cancelExport(exportId) {
  return post(`/exports/${exportId}/cancel`)
}

export function listExports() {
  return get('/exports')
}
