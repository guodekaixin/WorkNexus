import { get, post, put, request } from './client'

export function createTemplate(body) {
  return post('/tasks/task-templates', body)
}

export function draftTaskItems(text) {
  return post('/tasks/task-books/draft-items', { text })
}

export function createBook(body) {
  return post('/tasks/task-books', body)
}

export function publishBook(bookId, body) {
  return post(`/tasks/task-books/${bookId}/publish`, body)
}

export function updateProgress(assignmentId, body) {
  return put(`/tasks/assignments/${assignmentId}/progress`, body)
}

export function submitReceipt(assignmentId, body) {
  return post(`/tasks/assignments/${assignmentId}/receipt`, body)
}

export function getSummary(bookId) {
  return get(`/tasks/task-books/${bookId}/summary`)
}

export function getWeeklyReport(bookId) {
  return request(`/tasks/task-books/${bookId}/weekly-report`, { method: 'GET' })
}
