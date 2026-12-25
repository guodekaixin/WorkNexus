import { get } from './client'

export function getProfile() {
  return get('/me/profile')
}

export function getFullPhone() {
  return get('/me/phone')
}

export function getProfileViews(limit = 50) {
  return get('/me/profile-views', { limit })
}

export function getMyTasks() {
  return get('/me/tasks')
}

export function viewProfile(userId, purpose) {
  return get(`/profiles/${userId}`, { purpose })
}
