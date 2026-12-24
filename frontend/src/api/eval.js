import { post } from './client'

export function runEval(body) {
  return post('/eval/runs', body)
}
