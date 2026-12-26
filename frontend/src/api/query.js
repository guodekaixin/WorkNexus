import { post } from './client'

export function nlQuery(question) {
  return post('/query/nl', { question })
}
