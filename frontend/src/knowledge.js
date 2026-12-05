export async function knowledgeRequest(projectId, suffix = '', options) {
  const response = await fetch('/api/knowledge/' + encodeURIComponent(projectId) + suffix, options)
  if (!response.ok) {
    const body = await response.json().catch(() => ({}))
    throw new Error(body.error || '知识库请求失败（HTTP ' + response.status + '）')
  }
  return response.status === 204 ? null : response.json()
}
