import { get } from './client'

export function getMyFiles() {
  return get('/library/files')
}

export function getSharedWithMe() {
  return get('/library/shared')
}

export function getDistributions() {
  return get('/library/distributions')
}

export function getAssistantOutputs() {
  return get('/library/assistant-outputs')
}
