// Arka plan iş parçacığı: WebAssembly çekirdeğini çalıştırır (Android'deki worker thread karşılığı)
importScripts('cadcore.js');
let M = null, doc = 0;
const ready = CadCore({ locateFile: (f) => f }).then((m) => {
  M = m;
  try { M.FS.mkdir('/w'); } catch (e) {}
  const t = cstr('/w'); M._cc_set_temp(t); M._free(t);
});

function cstr(s) { const n = M.lengthBytesUTF8(s) + 1, p = M._malloc(n); M.stringToUTF8(s, p, n); return p; }
function takeStr(p) { const s = M.UTF8ToString(p); M._free(p); return s; }
function f64(arr) { const p = M._malloc(arr.length * 8); M.HEAPF64.set(arr, p >> 3); return p; }
function f32(arr) { const p = M._malloc(arr.length * 4); M.HEAPF32.set(arr, p >> 2); return p; }
function u8(arr) { const p = M._malloc(Math.max(1, arr.length)); M.HEAPU8.set(arr, p); return p; }

function loadDoc(msg) {
  const t0 = performance.now();
  let h = M._cc_create(), ok = false, fromCache = false;
  if (msg.cache) {
    M.FS.writeFile('/w/c.cadc', new Uint8Array(msg.cache));
    const p = cstr('/w/c.cadc'); ok = !!M._cc_load_cache(h, p); M._free(p);
    try { M.FS.unlink('/w/c.cadc'); } catch (e) {}
    if (ok) fromCache = true; else { M._cc_destroy(h); h = M._cc_create(); }
  }
  if (!ok) {
    if (!msg.data) { M._cc_destroy(h); return { error: 'Önbellek okunamadı. Dosyayı yeniden açın.' }; }
    M.FS.writeFile('/w/in', new Uint8Array(msg.data));
    msg.data = null;
    const p = cstr('/w/in'); ok = !!M._cc_load(h, p); M._free(p);
    try { M.FS.unlink('/w/in'); } catch (e) {}
  }
  if (!ok) { const err = takeStr(M._cc_error(h)); M._cc_destroy(h); return { error: err || 'Dosya açılamadı' }; }
  const tree = takeStr(M._cc_tree(h)), stats = takeStr(M._cc_stats(h)), texts = takeStr(M._cc_texts(h));
  const np = JSON.parse(tree).parts.length;
  const parts = [], transfer = [];
  const sz = M._malloc(4);
  const get = (i, which, Ctor) => {
    const ptr = M._cc_part_buf(h, i, which, sz), bytes = M.HEAP32[sz >> 2];
    if (!ptr || !bytes) return null;
    const out = new Ctor(M.HEAPU8.slice(ptr, ptr + bytes).buffer);
    transfer.push(out.buffer);
    return out;
  };
  for (let i = 0; i < np; i++) parts.push({ pos: get(i, 0, Float32Array), nrm: get(i, 1, Float32Array), col: get(i, 2, Uint8Array), idx: get(i, 3, Uint32Array), edge: get(i, 4, Float32Array) });
  M._free(sz);
  let cacheBytes = null;
  if (msg.saveCache && !fromCache) {
    const p = cstr('/w/out.cadc');
    if (M._cc_save_cache(h, p)) { cacheBytes = M.FS.readFile('/w/out.cadc'); transfer.push(cacheBytes.buffer); }
    M._free(p);
    try { M.FS.unlink('/w/out.cadc'); } catch (e) {}
  }
  if (doc) M._cc_destroy(doc);
  doc = h;
  return { result: { tree, stats, texts, parts, cacheBytes, fromCache, ms: performance.now() - t0, hasDwg: !!M._cc_has_dwg() }, transfer };
}

function pick(a) {
  const r = f64(a.ray), pr = f64(a.params), mk = a.mask ? u8(a.mask) : 0, cl = a.clip ? f64(a.clip) : 0, of = a.offsets ? f32(a.offsets) : 0, out = M._malloc(48);
  const ok = M._cc_pick(doc, r, pr, mk, cl, of, out);
  const res = ok ? Array.from(M.HEAPF64.subarray(out >> 3, (out >> 3) + 6)) : null;
  [r, pr, mk, cl, of, out].forEach(p => p && M._free(p));
  return res;
}

function entCall(fn, e) { const p = f64(e); const s = takeStr(fn(doc, p)); M._free(p); return s; }

self.onmessage = async (ev) => {
  const { id, cmd, args } = ev.data;
  try {
    await ready;
    let res = null, transfer = [];
    switch (cmd) {
      case 'load': { const o = loadDoc(args); if (o.error) throw new Error(o.error); res = o.result; transfer = o.transfer; break; }
      case 'pick': res = doc ? pick(args) : null; break;
      case 'geom': {
        const p = f64(args.ent), cnt = M._malloc(4), g = M._cc_geom(doc, p, cnt), n = M.HEAP32[cnt >> 2];
        res = new Float32Array(M.HEAPF32.slice(g >> 2, (g >> 2) + n)); transfer = [res.buffer];
        M._free(p); M._free(cnt); M._free(g); break;
      }
      case 'info': res = entCall(M._cc_info, args.ent); break;
      case 'measure': { const a = f64(args.a), b = f64(args.b); res = takeStr(M._cc_measure(doc, a, b)); M._free(a); M._free(b); break; }
      case 'props': res = takeStr(M._cc_props(doc, args.inst)); break;
      case 'hasDwg': res = !!M._cc_has_dwg(); break;
    }
    self.postMessage({ id, result: res }, transfer);
  } catch (e) {
    self.postMessage({ id, error: String(e && e.message || e) });
  }
};
