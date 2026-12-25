import { get, post } from './client'

export function getNotifications(params) {
  return get('/notifications', params)
}

export function getUnreadCount() {
  return get('/notifications/unread-count')
}

export function markRead(id) {
  return post(`/notifications/${encodeURIComponent(id)}/read`)
}

export function markAllRead() {
  return post('/notifications/read-all')
}
