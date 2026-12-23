import { get, post } from './client'

export function listReviews(status = 'PENDING') {
  return get('/reviews', { status })
}

export function submitReview(id, body) {
  return post(`/reviews/${id}/submit`, body)
}

export function approveAgent(id) {
  return post(`/reviews/${id}/approve-agent`, {})
}
