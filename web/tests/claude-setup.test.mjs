import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, rmdirSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { configure } from '../../infra/setup-claude.mjs'

test('Desktop setup preserves other servers and rejects collisions without changing the file', t => {
  const folder = mkdtempSync(join(tmpdir(), 'spotlock-desktop-test-'))
  const file = join(folder, 'claude_desktop_config.json')
  t.after(() => { rmSync(file); rmdirSync(folder) })
  writeFileSync(file, JSON.stringify({ preference: 1, mcpServers: { existing: { command: 'demo' } } }))
  configure(file)
  configure(file)
  const result = JSON.parse(readFileSync(file, 'utf8'))
  assert.equal(result.preference, 1)
  assert.equal(result.mcpServers.existing.command, 'demo')
  assert.match(result.mcpServers.spotlock.args[0], /mcp-stdio.mjs$/)
  assert.equal(result.mcpServers.spotlock.env, undefined)
  for (const original of ['{', '{"mcpServers":{"spotlock":{"command":"other"}}}']) {
    writeFileSync(file, original)
    assert.throws(() => configure(file))
    assert.equal(readFileSync(file, 'utf8'), original)
  }
})
