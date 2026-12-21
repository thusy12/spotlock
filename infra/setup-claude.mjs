// Windows setup for the local, read-only Spotlock MCP bridge.
import { spawnSync } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, readdirSync, renameSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const bridge = fileURLToPath(new URL('./mcp-stdio.mjs', import.meta.url))
const filename = 'claude_desktop_config.json'
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value)

export function configure(path) {
  const original = existsSync(path) ? readFileSync(path, 'utf8') : '{}'
  let config
  try {
    config = JSON.parse(original.replace(/^\uFEFF/, ''))
  } catch {
    throw new Error('Invalid Claude configuration. File left unchanged.')
  }
  if (!object(config) || ('mcpServers' in config && !object(config.mcpServers))) {
    throw new Error('Unexpected Claude configuration. File left unchanged.')
  }
  config.mcpServers ??= {}
  const entry = { command: process.execPath, args: [bridge] }
  if ('spotlock' in config.mcpServers) {
    if (JSON.stringify(config.mcpServers.spotlock) === JSON.stringify(entry)) return
    throw new Error('A different Spotlock entry already exists. Review it in Claude Desktop settings.')
  }
  config.mcpServers.spotlock = entry
  mkdirSync(dirname(path), { recursive: true })
  const temp = path + '.' + process.pid + '.tmp'
  writeFileSync(temp, JSON.stringify(config, null, 2) + '\n', { flag: 'wx', mode: 0o600 })
  renameSync(temp, path)
}

function configPath() {
  const classic = join(process.env.APPDATA, 'Claude', filename)
  const packages = join(process.env.LOCALAPPDATA, 'Packages')
  const locations = existsSync(packages) ? readdirSync(packages)
    .filter(name => /^Claude_/i.test(name))
    .map(name => join(packages, name, 'LocalCache', 'Roaming', 'Claude', filename)) : []
  const existing = [...locations, classic].filter(path => existsSync(path))
  if (existing.length > 1 || locations.length > 1) throw new Error('Multiple Claude profiles. Use --config with the file from Developer settings.')
  return existing[0] ?? locations[0] ?? classic
}

function main() {
  const [, , action, file] = process.argv
  if (action === '--install' && process.platform === 'win32') {
    const install = spawnSync('winget.exe', ['install', '--id', 'Anthropic.Claude', '--exact', '--source', 'winget'],
      { stdio: 'inherit' })
    if (install.status !== 0) throw new Error('WinGet did not complete. Install from https://claude.com/download and run --config with the Claude settings file.')
  } else if (action !== '--config' || !file) {
    throw new Error('Use --install on Windows or --config <path to claude_desktop_config.json>.')
  }
  const path = action === '--install' ? configPath() : resolve(file)
  if (!path.endsWith(filename)) throw new Error('Expected claude_desktop_config.json')
  configure(path)
  console.log('Spotlock bridge configured. Set SPOTLOCK_MCP_KEY in the environment and restart Claude Desktop.')
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try { main() }
  catch (error) { console.error(error.message); process.exitCode = 1 }
}
