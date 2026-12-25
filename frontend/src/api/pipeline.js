import { get, post } from './client'

const FULL_STEPS = ['PARSE', 'RECONSTRUCT', 'VALIDATE', 'CLASSIFY', 'ARCHIVE']
const CLASSIFY_ONLY_STEPS = ['PARSE', 'CLASSIFY', 'ARCHIVE']

export function stepsForMode(mode) {
  return mode === 'CLASSIFY_ONLY' ? CLASSIFY_ONLY_STEPS : FULL_STEPS
}

export function runFullPipeline({ dataRecordId, traceId }) {
  return post('/pipeline/full', { dataRecordId, traceId: traceId || undefined })
}

export function runClassifyOnly({ dataRecordId, traceId }) {
  return post('/pipeline/classify-only', { dataRecordId, traceId: traceId || undefined })
}

export function runClassifySmart({ dataRecordId, traceId }) {
  return post('/pipeline/classify-smart', { dataRecordId, traceId: traceId || undefined })
}

export function getStepSnapshot(taskId, step) {
  return get(`/tasks/${taskId}/snapshots/${step}`)
}

export function listPipelineTasks(limit = 50) {
  return get('/pipeline/tasks', { limit })
}

export function getPipelineCheckpoint(taskId) {
  return get(`/pipeline/tasks/${encodeURIComponent(taskId)}/checkpoint`)
}

export function resumePipeline(taskId) {
  return post(`/pipeline/tasks/${encodeURIComponent(taskId)}/resume`)
}

/**
 * Subscribes to the pipeline SSE progress stream.
 * Returns the EventSource so the caller can close it on completion or unmount.
 */
export function subscribeProgress(taskId, { onProgress, onError } = {}) {
  const source = new EventSource(`/api/pipeline/tasks/${taskId}/progress`)
  source.addEventListener('progress', (event) => {
    if (typeof onProgress !== 'function') return
    try {
      onProgress(JSON.parse(event.data))
    } catch {
      onProgress({ step: event.data, pct: null })
    }
  })
  if (typeof onError === 'function') {
    source.addEventListener('error', onError)
  }
  return source
}
