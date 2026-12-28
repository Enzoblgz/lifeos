/* Réseau d'abord (mises à jour immédiates), cache si hors ligne. */
const CACHE = 'lifeos-v5';
const FILES = ['./', './index.html', './style.css', './core.js', './ui.js', './supabase.js', './manifest.webmanifest', './icon-512.png'];
const BYPASS_PREFIXES = ['/auth/', '/rest/', '/realtime/', '/storage/'];
self.addEventListener('install', e => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES))); self.skipWaiting(); });
self.addEventListener('activate', e => {
  e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))));
  self.clients.claim();
});
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET') return;
  const url = new URL(e.request.url);
  if (url.origin !== location.origin) return;
  if (BYPASS_PREFIXES.some(p => url.pathname.startsWith(p))) return;
  e.respondWith(fetch(e.request).then(res => {
    if (res.ok && res.type === 'basic') {
      const copy = res.clone();
      caches.open(CACHE).then(c => c.put(e.request, copy));
    }
    return res;
  }).catch(() => caches.match(e.request, { ignoreSearch: true }).then(r => {
    if (r) return r;
    if (e.request.mode === 'navigate') return caches.match('./index.html');
    return Response.error();
  })));
});
