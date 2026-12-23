import { get, post, upload } from './client'

export const ALLOWED_EXTENSIONS = [
  'png', 'jpg', 'jpeg', 'gif', 'webp',
  'mp4', 'mov', 'webm',
  'pdf', 'doc', 'docx', 'xls', 'xlsx', 'csv', 'json', 'txt', 'md', 'zip',
]

export function uploadFile({ file, workspaceId, uploaderId }) {
  const formData = new FormData()
  formData.append('file', file)
  formData.append('workspaceId', String(workspaceId))
  if (uploaderId !== undefined && uploaderId !== null && uploaderId !== '') {
    formData.append('uploaderId', String(uploaderId))
  }
  return upload('/files/upload', formData)
}

export function getFileUrl(fileAssetId, params) {
  return get(`/files/${fileAssetId}/url`, params)
}

export function createImport(body) {
  return post('/imports', body)
}
