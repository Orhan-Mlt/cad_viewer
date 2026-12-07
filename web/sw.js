// Servis çalışanı: çevrimdışı çalışma (önce ağ, olmazsa önbellek) ve paylaşım hedefi (Android)
const CACHE = 'cad-app-v1';
self.addEventListener('install', (e) => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));

function putShared(file) {
  return new Promise((res, rej) => {
    const r = indexedDB.open('cad-goruntuleyici', 1);
    r.onupgradeneeded = () => {
      const d = r.result;
      if (!d.objectStoreNames.contains('cache')) d.createObjectStore('cache', { keyPath: 'key' });
      if (!d.objectStoreNames.contains('shared')) d.createObjectStore('shared', { keyPath: 'id' });
    };
    r.onsuccess = () => { const t = r.result.transaction('shared', 'readwrite'); t.objectStore('shared').put({ id: Date.now(), file }); t.oncomplete = res; t.onerror = rej; };
    r.onerror = rej;
  });
}

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method === 'POST' && url.pathname.endsWith('/share')) {
    e.respondWith((async () => {
      const fd = await e.request.formData();
      const f = fd.get('file');
      if (f) await putShared(f);
      return Response.redirect('./?shared=1', 303);
    })());
    return;
  }
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  e.respondWith((async () => {
    const c = await caches.open(CACHE);
    try {
      const r = await fetch(e.request);
      if (r.ok) c.put(e.request, r.clone());
      return r;
    } catch (err) {
      const m = await c.match(e.request, { ignoreSearch: true });
      if (m) return m;
      throw err;
    }
  })());
});
