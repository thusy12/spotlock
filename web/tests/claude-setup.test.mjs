import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, rmdirSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { configure } from '../../infra/setup-claude.mjs'

test('Desktop setup preserves other servers and rejects collisions without changing the file', t => {
  const folder = mkdtempSync(join(tmpdir(), 'spotlock-desktop-test-'))
  const profile = join(folder, 'Claude')
  const file = join(profile, 'claude_desktop_config.json')
  mkdirSync(profile)
  for (const name of ['APPDATA', 'LOCALAPPDATA']) {
    const old = process.env[name]
    process.env[name] = folder
    t.after(() => {
      if (old === undefined) delete process.env[name]
      else process.env[name] = old
    })
  }
  t.after(() => { rmSync(file); rmdirSync(profile); rmdirSync(folder) })
  writeFileSync(file, JSON.stringify({ preference: 1, mcpServers: { existing: { command: 'demo' } } }))
  configure()
  configure()
  const result = JSON.parse(readFileSync(file, 'utf8'))
  assert.equal(result.preference, 1)
  assert.equal(result.mcpServers.existing.command, 'demo')
  assert.match(result.mcpServers.spotlock.args[0], /mcp-stdio.mjs$/)
  assert.equal(result.mcpServers.spotlock.env, undefined)
  for (const original of ['{', '{"mcpServers":{"spotlock":{"command":"other"}}}']) {
    writeFileSync(file, original)
    assert.throws(configure)
    assert.equal(readFileSync(file, 'utf8'), original)
  }
})

test('CLI rejects file paths even with the expected filename', () => {
  const script = fileURLToPath(new URL('../../infra/setup-claude.mjs', import.meta.url))
  for (const name of ['../claude_desktop_config.json', 'other-claude_desktop_config.json']) {
    const run = spawnSync(process.execPath, [script, '--config', name], { encoding: 'utf8' })
    assert.equal(run.status, 1)
    assert.match(run.stderr, /without a file path/)
  }
})
