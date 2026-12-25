import { get, post, request } from './client'

export function getTopics() {
  return get('/forum/topics')
}

export function getPosts(params) {
  return get('/forum/posts', params)
}

export function getPost(id) {
  return get(`/forum/posts/${encodeURIComponent(id)}`)
}

export function createPost(body) {
  return post('/forum/posts', body)
}

export function createComment(postId, body) {
  return post(`/forum/posts/${encodeURIComponent(postId)}/comments`, body)
}

export function likePost(postId) {
  return post(`/forum/posts/${encodeURIComponent(postId)}/like`)
}

export function unlikePost(postId) {
  return request(`/forum/posts/${encodeURIComponent(postId)}/like`, { method: 'DELETE' })
}
