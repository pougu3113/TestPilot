const base = '/api/test-plans'

export async function api(path, data) {
  const response = await fetch(base + path, data === undefined ? {} : {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data),
  })
  if (!response.ok) throw new Error(await readError(response))
  return response.json()
}

async function readError(response) {
  try {
    const body = await response.json()
    return body.error || body.message || '请求失败（HTTP ' + response.status + '）'
  } catch {
    return '请求失败（HTTP ' + response.status + '）'
  }
}

export async function stream(path, payload, receive) {
  const response = await fetch(base + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify(payload),
  })
  if (!response.ok) throw new Error(await readError(response))
  if (!response.body || !response.headers.get('Content-Type')?.includes('text/event-stream')) {
    throw new Error('后端未返回 SSE 数据流')
  }
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let pending = ''
  try {
    while (true) {
      const chunk = await reader.read()
      pending += decoder.decode(chunk.value, { stream: !chunk.done })
      let separator
      while ((separator = /\r?\n\r?\n/.exec(pending))) {
        const frame = pending.slice(0, separator.index)
        pending = pending.slice(separator.index + separator[0].length)
        let kind = 'message'
        const data = []
        for (const line of frame.split(/\r?\n/)) {
          if (line.startsWith('event:')) kind = line.slice(6).trim()
          if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''))
        }
        if (!data.length) continue
        const value = JSON.parse(data.join('\n'))
        if (kind === 'workflow-error') throw new Error(value.message)
        receive(kind, value)
      }
      if (chunk.done) break
    }
  } finally {
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}
