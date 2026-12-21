// Windows setup for the local, read-only Spotlock MCP bridge.
import { spawnSync } from 'node:child_process'
import { existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, renameSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const bridge = fileURLToPath(new URL('./mcp-stdio.mjs', import.meta.url))
const filename = 'claude_desktop_config.json'
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value)

function checkEntry(path, directory) {
  const stat = lstatSync(path, { throwIfNoEntry: false })
  if (stat && (stat.isSymbolicLink() || (directory ? !stat.isDirectory() : !stat.isFile()))) {
    throw new Error('Unexpected Claude profile entry. Use Developer settings to configure the bridge manually.')
  }
}

function profile(root, ...parts) {
  let folder = root
  for (const part of parts) {
    folder = join(folder, part)
    checkEntry(folder, true)
  }
  return join(folder, filename)
}

export function configure() {
  const path = configPath()
  checkEntry(path, false)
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
  const classic = profile(process.env.APPDATA, 'Claude')
  const packages = join(process.env.LOCALAPPDATA, 'Packages')
  checkEntry(packages, true)
  const locations = existsSync(packages) ? readdirSync(packages)
    .filter(name => /^Claude_[a-z0-9]+$/i.test(name))
    .map(name => profile(packages, name, 'LocalCache', 'Roaming', 'Claude')) : []
  const existing = [...locations, classic].filter(path => existsSync(path))
  if (existing.length > 1 || locations.length > 1) {
    throw new Error('Multiple Claude profiles. Configure the bridge manually in Developer settings.')
  }
  return existing[0] ?? locations[0] ?? classic
}

function main() {
  const args = process.argv.slice(2)
  if (args.length !== 1 || !['--install', '--config'].includes(args[0])) {
    throw new Error('Use --install or --config without a file path.')
  }
  if (process.platform !== 'win32') throw new Error('This setup helper requires Windows.')
  if (args[0] === '--install') {
    const winget = join(homedir(), 'AppData', 'Local', 'Microsoft', 'WindowsApps', 'winget.exe')
    const install = spawnSync(winget, ['install', '--id', 'Anthropic.Claude', '--exact', '--source', 'winget'],
      { stdio: 'inherit', shell: false })
    if (install.status !== 0) throw new Error('WinGet did not complete. Install from https://claude.com/download and run --config.')
  }
  configure()
  console.log('Spotlock bridge configured. Set SPOTLOCK_MCP_KEY in the environment and restart Claude Desktop.')
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try { main() }
  catch (error) { console.error(error.message); process.exitCode = 1 }
}
