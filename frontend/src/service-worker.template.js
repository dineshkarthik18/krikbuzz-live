const cachePrefix = 'krikbuzz-shell-'
const cacheName = cachePrefix + '__SHELL_VERSION__'
const files = __SHELL_FILES__
const staticPaths = new Set(files)

self.addEventListener('install', event => {
  const requests = files.map(path => new Request(path, {
    credentials: 'omit', cache: 'reload', redirect: 'error',
  }))
  event.waitUntil(caches.open(cacheName).then(cache => cache.addAll(requests)))
})

self.addEventListener('activate', event => {
  event.waitUntil((async () => {
    const oldCaches = (await caches.keys()).filter(name => name.startsWith(cachePrefix) && name !== cacheName)
    await Promise.all(oldCaches.map(name => caches.delete(name)))
    await self.clients.claim()
  })())
})

self.addEventListener('fetch', event => {
  const { request } = event
  const url = new URL(request.url)
  if (request.method !== 'GET' || url.origin !== self.location.origin || request.headers.has('authorization')) return

  // Handle only the app's home navigation and the exact, build-owned static
  // files. API requests and the WebSocket always go straight to the network.
  if (request.mode === 'navigate' && url.pathname === '/') {
    event.respondWith(caches.open(cacheName).then(cache => cache.match('/'))
      .then(shell => shell ?? fetch(request)))
  } else if (!url.search && url.pathname !== '/' && staticPaths.has(url.pathname)) {
    event.respondWith(caches.open(cacheName).then(cache => cache.match(request))
      .then(asset => asset ?? fetch(request)))
  }
})
