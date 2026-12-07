// Kalıcı depolama: son açılanlar + işlenmiş model önbelleği (IndexedDB) ve ayarlar (localStorage)
const DB = 'cad-goruntuleyici', VER = 1;
let dbp = null;
function db() {
  if (!dbp) dbp = new Promise((res, rej) => {
    const r = indexedDB.open(DB, VER);
    r.onupgradeneeded = () => {
      const d = r.result;
      if (!d.objectStoreNames.contains('cache')) d.createObjectStore('cache', { keyPath: 'key' });
      if (!d.objectStoreNames.contains('shared')) d.createObjectStore('shared', { keyPath: 'id' });
    };
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
  return dbp;
}
function tx(store, mode, fn) {
  return db().then(d => new Promise((res, rej) => {
    const t = d.transaction(store, mode), s = t.objectStore(store);
    let out;
    Promise.resolve(fn(s)).then(v => { out = v; });
    t.oncomplete = () => res(out);
    t.onerror = () => rej(t.error);
    t.onabort = () => rej(t.error);
  }));
}
const req = (r) => new Promise((res, rej) => { r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); });

export const Settings = {
  get(k, def) { try { const v = localStorage.getItem('cad.' + k); return v === null ? def : JSON.parse(v); } catch (e) { return def; } },
  set(k, v) { try { localStorage.setItem('cad.' + k, JSON.stringify(v)); } catch (e) {} },
};

export const Store = {
  get limitMB() { return Settings.get('cacheMB', 300); },
  set limitMB(v) { Settings.set('cacheMB', v); this.trim(); },

  recent() { return Settings.get('recent', []); },
  addRecent(name, key, size) {
    const r = this.recent().filter(o => o.key !== key);
    r.unshift({ name, key, size, date: Date.now() });
    Settings.set('recent', r.slice(0, 15));
  },
  removeRecent(key) { Settings.set('recent', this.recent().filter(o => o.key !== key)); },

  async getCache(key) {
    try {
      const o = await tx('cache', 'readwrite', s => req(s.get(key)).then(v => { if (v) { v.used = Date.now(); s.put(v); } return v; }));
      return o ? o.bytes : null;
    } catch (e) { return null; }
  },
  async hasCache(key) { try { return !!(await tx('cache', 'readonly', s => req(s.getKey(key)))); } catch (e) { return false; } },
  async putCache(key, bytes) {
    if (this.limitMB <= 0 || bytes.byteLength > this.limitMB * 1048576) return false;
    try {
      const est = await navigator.storage?.estimate?.();
      if (est && est.quota && est.usage + bytes.byteLength > est.quota * 0.9) await this.trim(bytes.byteLength);
      await tx('cache', 'readwrite', s => s.put({ key, bytes, size: bytes.byteLength, used: Date.now() }));
      await this.trim();
      return true;
    } catch (e) { console.warn('önbellek yazılamadı', e); return false; }
  },
  async list() { try { return await tx('cache', 'readonly', s => req(s.getAll())); } catch (e) { return []; } },
  async totalBytes() { return (await this.list()).reduce((a, o) => a + o.size, 0); },
  /** sınırı (ve istenirse ek yer) aşan eski kayıtları sil */
  async trim(extra = 0) {
    const all = (await this.list()).sort((a, b) => b.used - a.used);
    let total = extra;
    const limit = this.limitMB * 1048576;
    const del = [];
    for (const o of all) { total += o.size; if (this.limitMB <= 0 || total > limit) del.push(o.key); }
    if (del.length) await tx('cache', 'readwrite', s => { del.forEach(k => s.delete(k)); });
  },
  async clear() { await tx('cache', 'readwrite', s => s.clear()); },
  async takeShared() {
    try {
      const all = await tx('shared', 'readwrite', s => req(s.getAll()).then(v => { s.clear(); return v; }));
      return all || [];
    } catch (e) { return []; }
  },
};
