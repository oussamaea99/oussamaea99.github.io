// Keeps the app's own files on the phone so it opens instantly (messages come from Firebase).
const CACHE = 'calc-v15';
const FILES = ['./', './index.html', './app.js', './style.css', './config.js', './manifest.json', './icon-192.png'];
self.addEventListener('install', e => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES))); self.skipWaiting(); });
self.addEventListener('activate', e => { e.waitUntil(caches.keys().then(k => Promise.all(k.filter(n => n !== CACHE).map(n => caches.delete(n))))); self.clients.claim(); });
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  // Firebase library files are versioned and never change: keep them, so the app opens fast
  if (u.hostname === 'www.gstatic.com' && u.pathname.startsWith('/firebasejs/')) {
    e.respondWith(caches.match(e.request).then(hit => hit || fetch(e.request).then(r => { const c = r.clone(); caches.open(CACHE).then(x => x.put(e.request, c)); return r; })));
    return;
  }
  if (u.origin !== location.origin || e.request.method !== 'GET') return;
  // newest version when online, saved copy when offline
  // always ask the server (no stale browser copy), fall back to the saved copy when offline
  e.respondWith(fetch(e.request.url, { cache: 'no-cache' }).then(r => { const c = r.clone(); caches.open(CACHE).then(x => x.put(e.request, c)); return r; })
    .catch(() => caches.match(e.request)));
});
// Empty push from the relay = a new message. Skip it only if the chat is already on screen.
self.addEventListener('push', e => {
  e.waitUntil(clients.matchAll({ type: 'window', includeUncontrolled: true }).then(l => {
    if (l.some(c => c.focused)) return;
    return self.registration.showNotification('الحاسبة', { body: '📌 عندك تذكير جديد', icon: 'icon-192.png', badge: 'icon-192.png', tag: 'msg', renotify: true });
  }));
});
self.addEventListener('notificationclick', e => {
  e.notification.close();
  e.waitUntil(clients.matchAll({ type: 'window' }).then(l => l.length ? l[0].focus() : clients.openWindow('./')));
});
