const CACHE_NAME = 'ai-trader-signals-v1'
const APP_SHELL = [
  '/',
  '/manifest.webmanifest',
  '/static/index.html',
  '/static/styles.css',
  '/static/app.js',
  '/static/icon.svg'
]

self.addEventListener('install', event => {
  event.waitUntil(caches.open(CACHE_NAME).then(cache => cache.addAll(APP_SHELL)))
  self.skipWaiting()
})

self.addEventListener('activate', event => {
  event.waitUntil(
    caches.keys().then(keys =>
      Promise.all(keys.filter(key => key !== CACHE_NAME).map(key => caches.delete(key)))
    )
  )
  self.clients.claim()
})

self.addEventListener('fetch', event => {
  const request = event.request
  const url = new URL(request.url)
  if (request.method !== 'GET' || url.origin !== self.location.origin) return
  if (url.pathname.startsWith('/api/')) {
    event.respondWith(fetch(request).catch(() => new Response(
      JSON.stringify({ detail: 'Offline. Reconnect to refresh market data.' }),
      { status: 503, headers: { 'Content-Type': 'application/json' } }
    )))
    return
  }
  event.respondWith(
    caches.match(request).then(cached => cached || fetch(request))
  )
})

self.addEventListener('push', event => {
  let data = { title: 'AI-Trader signal', body: 'A new signal is available.', url: '/' }
  if (event.data) {
    try {
      data = { ...data, ...event.data.json() }
    } catch (error) {
      console.error('Could not parse push notification payload', error)
    }
  }
  event.waitUntil(self.registration.showNotification(data.title, {
    body: data.body,
    icon: '/static/icon.svg',
    badge: '/static/icon.svg',
    data: { url: data.url || '/' },
    tag: 'signal-' + Date.now()
  }))
})

self.addEventListener('notificationclick', event => {
  event.notification.close()
  const target = new URL(event.notification.data?.url || '/', self.location.origin).href
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(clients => {
      const existing = clients.find(client => new URL(client.url).origin === self.location.origin)
      if (existing) {
        existing.navigate(target)
        return existing.focus()
      }
      return self.clients.openWindow(target)
    })
  )
})
