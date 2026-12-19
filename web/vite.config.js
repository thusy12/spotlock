import { fileURLToPath } from 'node:url'
import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [{
    name: 'spotlock-scan-shell',
    apply: 'build',
    enforce: 'post',
    generateBundle(_, bundle) {
      const assets = ['/scan', '/scan.webmanifest', '/scan-192.png', '/scan-512.png',
        ...Object.keys(bundle).filter(path => path.startsWith('assets/')).map(path => '/' + path)]
      const template = readFileSync(new URL('./src/scan-worker.js', import.meta.url), 'utf8')
      const version = createHash('sha256').update(template + JSON.stringify(assets)).digest('hex').slice(0, 16)
      this.emitFile({ type: 'asset', fileName: 'scan-sw.js',
        source: template.replace('__SCAN_ASSETS__', JSON.stringify(assets)).replace('__SCAN_VERSION__', JSON.stringify(version)) })
    },
  }],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
})
