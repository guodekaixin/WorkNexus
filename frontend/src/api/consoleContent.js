import { get, post, put, del } from './client'

export function getCategories() {
  return get('/console/categories')
}

export function createCategory(payload) {
  return post('/console/categories', payload)
}

export function updateCategory(id, payload) {
  return put(`/console/categories/${id}`, payload)
}

export function deleteCategory(id) {
  return del(`/console/categories/${id}`)
}

export function getTags() {
  return get('/console/tags')
}

export function createTag(payload) {
  return post('/console/tags', payload)
}

export function deleteTag(id) {
  return del(`/console/tags/${id}`)
}

export function setDocumentTags(documentId, tagIds) {
  return post(`/console/documents/${documentId}/tags`, { tagIds })
}

export function getDatasetSummary() {
  return get('/console/eval/dataset')
}

export function freezeHoldout(ratio = 0.2) {
  return post('/console/eval/holdout/freeze', { ratio })
}

export function unfreezeHoldout() {
  return post('/console/eval/holdout/unfreeze')
}
