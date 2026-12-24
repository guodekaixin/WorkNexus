import { mcp } from './client'

export function initializeMcp() {
  return mcp('initialize')
}

export function listTools() {
  return mcp('tools/list')
}

export function callTool(name, args) {
  return mcp('tools/call', { name, arguments: args })
}
