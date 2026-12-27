import react from '@vitejs/plugin-react'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { loadEnv } from 'vite'
import type { Plugin } from 'vite'
import { defineConfig } from 'vitest/config'

function offlineShell(): Plugin {
  const shellFiles = [
    '/', '/krikbuzz.svg', '/assets/stadium.png', '/assets/manifest.webmanifest',
    '/assets/krikbuzz-192.png', '/assets/krikbuzz-512.png',
  ]
  return {
    name: 'krikbuzz-offline-shell',
    apply: 'build',
    enforce: 'post',
    generateBundle(_options, bundle) {
      const source = readFileSync(new URL('./src/service-worker.template.js', import.meta.url), 'utf8')
      const hash = createHash('sha256').update(source)
      for (const path of shellFiles) {
        const file = path === '/' ? './index.html' : './public' + path
        hash.update(readFileSync(new URL(file, import.meta.url)))
      }
      const assets = Object.keys(bundle).sort().filter(path => path.startsWith('assets/'))
      hash.update(JSON.stringify(assets))
      this.emitFile({
        type: 'asset', fileName: 'sw.js',
        source: source.replace('__SHELL_VERSION__', hash.digest('hex').slice(0, 16))
          .replace('__SHELL_FILES__', JSON.stringify([...shellFiles, ...assets.map(path => '/' + path)])),
      })
    },
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'KRICKBUZZ_')
  const target = env.KRICKBUZZ_BACKEND_URL || 'http://127.0.0.1:8080'
  const proxy = {
    '/api': { target, changeOrigin: true },
    '/ws': { target, ws: true, changeOrigin: true, rewriteWsOrigin: true },
  }
  return {
    plugins: [react(), offlineShell()],
    server: { host: '127.0.0.1', port: 5173, strictPort: true, proxy },
    preview: { host: '127.0.0.1', proxy },
    test: { environment: 'jsdom', restoreMocks: true },
  }
})
