// The production build inserts a versioned asset list. Never cache API responses or auth callbacks.
const assets = __SCAN_ASSETS__
const prefix = 'spotlock-scan-'
const cacheName = prefix + __SCAN_VERSION__

self.addEventListener('install', event => {
  event.waitUntil(caches.open(cacheName).then(cache => cache.addAll(assets)))
})
self.addEventListener('activate', event => {
  event.waitUntil((async () => {
    const names = await caches.keys()
    await Promise.all(names.filter(name => name.startsWith(prefix) && name !== cacheName).map(name => caches.delete(name)))
    await self.clients.claim()
  })())
})
self.addEventListener('fetch', event => {
  const url = new URL(event.request.url)
  if (event.request.method !== 'GET' || url.origin !== self.location.origin || !assets.includes(url.pathname)) return
  event.respondWith((async () => {
    const cache = await caches.open(cacheName)
    const hit = await cache.match(url.pathname)
    return hit ?? fetch(event.request)
  })())
})
