// Claude Desktop starts this local process. Only JSON-RPC replies belong on stdout.
import { createInterface } from 'node:readline'

const key = process.env.SPOTLOCK_MCP_KEY
if (!/^slk_[0-9a-f]{64}$/.test(key ?? '')) {
  console.error('Set SPOTLOCK_MCP_KEY for the account that starts this bridge.')
  process.exit(1)
}
const port = Number(process.env.SPOTLOCK_MCP_PORT ?? 8080)
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid local gateway port')
const lines = createInterface({ input: process.stdin, crlfDelay: Infinity })
let version
for await (const line of lines) {
  if (!line.trim()) continue
  let message
  try {
    message = JSON.parse(line)
    const response = await fetch(`http://127.0.0.1:${port}/mcp`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'application/json, text/event-stream',
        'X-API-Key': key,
        ...(version && { 'MCP-Protocol-Version': version })
      },
      body: line,
      signal: AbortSignal.timeout(15000),
      redirect: 'error'
    })
    if (!response.ok) throw new Error('Report unavailable')
    if (response.status === 202 || message.id === undefined) continue
    const reply = await response.json()
    if (reply.jsonrpc !== '2.0' || reply.id !== message.id) throw new Error('Unexpected response')
    if (message.method === 'initialize') version = reply.result?.protocolVersion
    console.log(JSON.stringify(reply))
  } catch {
    if (message && message.id === undefined) continue
    console.log(JSON.stringify({ jsonrpc: '2.0', id: message?.id ?? null,
      error: { code: message ? -32000 : -32700, message: message
        ? 'Spotlock unavailable. Check the local gateway and API key.' : 'Invalid JSON' } }))
  }
}
