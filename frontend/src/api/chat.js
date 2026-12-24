import { get, post, put, wsSubscribe } from './client'

export function listConversations() {
  return get('/chat/conversations')
}

export function createConversation(body) {
  return post('/chat/conversations', body)
}

export function listMessages(conversationId, after = 0) {
  return get(`/chat/conversations/${conversationId}/messages`, { after })
}

export function sendMessage(conversationId, body) {
  return post(`/chat/conversations/${conversationId}/messages`, body)
}

export function markRead(conversationId, msgId) {
  return put(`/chat/conversations/${conversationId}/read`, { msgId })
}

export function subscribeConversation(conversationId, handlers) {
  return wsSubscribe(conversationId, handlers)
}
