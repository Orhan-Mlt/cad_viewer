// Ana denetleyici (Android MainActivity.kt karşılığı)
import { Camera, V } from './camera.js';
import { CadModel, ViewerTab, Measurement } from './model.js';
import { Format } from './format.js';
import { Renderer } from './renderer.js';
import { Overlay } from './overlay.js';
import { Gestures } from './gestures.js';
import { Core } from './core.js';
import { Store, Settings } from './store.js';

const $ = (id) => document.getElementById(id);
const FILTER_AUTO = 0, FILTER_VERTEX = 1, FILTER_EDGE = 2, FILTER_FACE = 3;
const ENT_VERTEX = 1, ENT_EDGE = 2, ENT_FACE = 3;

class App {
  constructor() {
    this.core = new Core();
    this.renderer = new Renderer($('gl'));
    this.overlay = new Overlay($('ov'));
    this.model = null; this.tabs = []; this.tabIndex = 0;
    this.measureMode = false; this.filter = FILTER_AUTO;
    this.currentPick = null; this.interacting = false; this.loupePos = null;
    this.pivot = [0, 0, 0]; this.gestureSerial = 0; this.loading = false;
    this.lastInfoJson = null; this.lastMeasureJson = null; this.uploaded = false;
    this.turntable = Settings.get('turntable', true); this.upZ = Settings.get('upZ', false);
    this.showEdges = Settings.get('edges', true);
    Format.decimals = Settings.get('decimals', 3); Format.inch = Settings.get('inch', false);
    this.gest = new Gestures($('gl'), this);
    this.gest.rollEnabled = Settings.get('roll', false);
    this.gest.loupeEnabled = () => this.measureMode;
    this.buildUi();
    this.buildEmpty();
    window.addEventListener('resize', () => this.draw());
    this.core.onProgress = (ph, v) => this.progress(ph, v);
    this.handleShared();
    if ('serviceWorker' in navigator && location.protocol !== 'file:') navigator.serviceWorker.register('sw.js').catch(() => {});
    navigator.storage?.persist?.().catch(() => {});
  }

  // ===================================================================== arayüz
  get W() { return $('gl').clientWidth; }
  get H() { return $('gl').clientHeight; }
  toast(s, ms = 2200) {
    const t = $('toast'); t.textContent = s; t.hidden = false;
    clearTimeout(this.toastT); this.toastT = setTimeout(() => { t.hidden = true; }, ms);
  }
  chip(label, fn, on = false) {
    const b = document.createElement('button'); b.className = 'chip' + (on ? ' on' : ''); b.textContent = label;
    b.onclick = (e) => { e.stopPropagation(); fn(); }; return b;
  }
  /** Basit pencere: body metin ya da [{label, fn}] liste; buttons [{label, fn}] */
  modal(title, body, buttons = [{ label: 'Tamam' }]) {
    $('modalTitle').textContent = title;
    const mb = $('modalBody'); mb.innerHTML = '';
    if (Array.isArray(body)) {
      for (const it of body) {
        const d = document.createElement('div'); d.className = 'item'; d.textContent = it.label;
        d.onclick = () => { this.closeModal(); it.fn && it.fn(); }; mb.appendChild(d);
      }
    } else mb.textContent = body;
    const bb = $('modalButtons'); bb.innerHTML = '';
    for (const b of buttons) {
      const e = document.createElement('button'); e.textContent = b.label;
      e.onclick = () => { this.closeModal(); b.fn && b.fn(); }; bb.appendChild(e);
    }
    $('modal').hidden = false;
  }
  closeModal() { $('modal').hidden = true; }
  menu(title, items) { this.modal(title, items, [{ label: 'Kapat' }]); }

  buildUi() {
    $('btnTree').onclick = () => this.toggleTree();
    $('btnOpen').onclick = () => $('file').click();
    $('btnInfo').onclick = () => this.showModelInfo();
    $('btnMore').onclick = () => this.showMoreMenu();
    $('file').onchange = (e) => { const f = e.target.files[0]; e.target.value = ''; if (f) this.openFile(f); };
    $('treeClose').onclick = () => { $('tree').hidden = true; };
    $('treeSearch').oninput = () => this.refreshTree();
    $('cardClose').onclick = () => this.clearSelection();
    $('loadCancel').onclick = () => this.toast('İptal için sayfayı yenileyin');
    $('modal').onclick = (e) => { if (e.target.id === 'modal') this.closeModal(); };
    const bottom = $('bottom');
    const bb = (key, icon, label, fn) => {
      const b = document.createElement('button'); b.dataset.k = key;
      b.innerHTML = `<span class="ic">${icon}</span>${label}`; b.onclick = fn; bottom.appendChild(b);
    };
    bb('fit', '⤢', 'Sığdır', () => this.fitView(true));
    bb('view', '◧', 'Görünüm', () => this.showViewMenu());
    bb('ghost', '◐', 'Saydam', () => this.setGhost(!(this.tab?.ghost)));
    bb('measure', '📏', 'Ölç', () => this.setMeasureMode(!this.measureMode));
    bb('clip', '✂', 'Kesit', () => this.toggleClip());
    bb('show', '👁', 'Tümünü göster', () => this.showAll());
    // ölçüm çubuğu
    const mbar = $('measureBar');
    this.filterChips = ['Otomatik', 'Nokta', 'Kenar', 'Yüzey'].map((n, i) => { const c = this.chip(n, () => this.setFilter(i)); mbar.appendChild(c); return c; });
    mbar.appendChild(this.chip('📋 Liste', () => this.showMeasureList()));
    mbar.appendChild(this.chip('🗑 Temizle', () => this.clearMeasurements()));
    // kesit çubuğu
    const cbar = $('clipBar');
    this.clipChips = ['X', 'Y', 'Z'].map((n, i) => { const c = this.chip(n, () => { if (!this.tab) return; this.tab.clipAxis = i; this.updateButtons(); this.push(); }); cbar.appendChild(c); return c; });
    cbar.appendChild(this.chip('⇅', () => { if (!this.tab) return; this.tab.clipFlip = !this.tab.clipFlip; this.push(); }));
    const cr = document.createElement('input'); cr.type = 'range'; cr.min = 0; cr.max = 1000; cr.value = 500;
    cr.oninput = () => { if (!this.tab) return; this.tab.clipPos = cr.value / 1000; this.push(); }; cbar.appendChild(cr); this.clipRange = cr;
    // patlatma çubuğu
    const ebar = $('explodeBar');
    const el = document.createElement('span'); el.className = 'lbl'; el.textContent = 'Patlat'; ebar.appendChild(el);
    const er = document.createElement('input'); er.type = 'range'; er.min = 0; er.max = 100; er.value = 33;
    er.oninput = () => { if (!this.tab) return; this.tab.explode = er.value / 100 * 1.5; this.push(); }; ebar.appendChild(er); this.explodeRange = er;
    ebar.appendChild(this.chip('✕', () => this.setExplode(false)));
    this.updateButtons();
  }

  buildEmpty() {
    const e = $('empty'); e.innerHTML = '';
    const h = document.createElement('h1'); h.textContent = 'CAD Görüntüleyici'; e.appendChild(h);
    const p = document.createElement('p'); p.textContent = 'STEP (.stp / .step), DXF ve DWG dosyalarını açın.\nDosyalar sunucuya gönderilmez, cihazınızda işlenir.'; p.style.whiteSpace = 'pre-line'; e.appendChild(p);
    const b = document.createElement('button'); b.className = 'open'; b.textContent = '📂  Dosya Aç'; b.onclick = () => $('file').click(); e.appendChild(b);
    const rec = Store.recent();
    if (rec.length) {
      const t = document.createElement('h2'); t.textContent = 'Son açılanlar'; e.appendChild(t);
      for (const o of rec.slice(0, 10)) {
        const r = document.createElement('button'); r.className = 'rec';
        r.innerHTML = `• ${escapeHtml(o.name)}<small>${new Date(o.date).toLocaleString('tr-TR')} · ${(o.size / 1048576).toFixed(1)} MB</small>`;
        r.onclick = () => this.openRecent(o); e.appendChild(r);
      }
    }
    const hint = document.createElement('div'); hint.className = 'hint';
    hint.textContent = isIOS()
      ? 'İpucu: Safari\'de Paylaş → "Ana Ekrana Ekle" ile uygulama gibi kullanın; son açılanlar kalıcı olur. WhatsApp dosyaları için önce "Dosyalar\'a Kaydet" deyin.'
      : 'İpucu: tarayıcı menüsünden "Ana ekrana ekle" ile uygulama gibi kullanın. Ana ekrana eklenince WhatsApp\'ta dosyayı Paylaş → CAD Görüntüleyici ile doğrudan açabilirsiniz.';
    e.appendChild(hint);
  }

  // ===================================================================== dosya açma
  fileKey(f) { return `${f.name}|${f.size}|${f.lastModified || 0}`; }

  async openFile(f) {
    const key = this.fileKey(f);
    Store.addRecent(f.name, key, f.size);
    const cache = await Store.getCache(key);
    const data = cache ? null : await f.arrayBuffer();
    this.startLoad(f.name, key, data, cache, f.size);
  }

  async openRecent(o) {
    const cache = await Store.getCache(o.key);
    if (cache) { this.startLoad(o.name, o.key, null, cache, o.size); return; }
    Store.removeRecent(o.key); this.buildEmpty();
    this.modal('Dosya artık açılamıyor', `"${o.name}" önbellekte bulunamadı (temizlenmiş olabilir).\n\nLütfen dosyayı 📂 Dosya Aç ile yeniden seçin.`);
  }

  async handleShared() {
    if (!location.search.includes('shared')) return;
    history.replaceState(null, '', location.pathname);
    const files = await Store.takeShared();
    if (files.length) this.openFile(files[0].file);
  }

  async loadBytes(name, buf) { // test ve paylaşım için
    const f = new File([buf], name, { lastModified: 1 });
    return this.openFile(f);
  }

  startLoad(name, key, data, cache, size) {
    if (this.loading) { this.toast('Bir dosya zaten yükleniyor'); return; }
    this.loading = true; this.uploaded = false;
    $('loading').hidden = false; $('empty').hidden = true;
    this.loadName = name;
    $('loadText').textContent = (cache ? 'Önbellekten açılıyor…\n' : 'Dosya okunuyor…\n') + name;
    $('loadBar').removeAttribute('value');
    const t0 = performance.now();
    const transfer = [data, cache].filter(Boolean);
    this.core.call('load', { name, data, cache, saveCache: true }, transfer).then(async (r) => {
      const m = new CadModel(name);
      m.parse(r.tree); m.stats = JSON.parse(r.stats);
      if (m.is2D) m.parseTexts(r.texts);
      m.loadMs = Math.round(performance.now() - t0);
      this.hasDwg = r.hasDwg;
      if (r.cacheBytes) Store.putCache(key, r.cacheBytes.buffer).then(ok => console.log('önbellek', ok));
      this.loading = false; $('loading').hidden = true;
      this.setModel(m, r.parts);
      console.log(`Yüklendi ${name}: ${m.loadMs} ms`, m.stats);
    }).catch((e) => {
      this.loading = false; $('loading').hidden = true;
      if (!this.model) { $('empty').hidden = false; this.buildEmpty(); }
      this.modal('Dosya açılamadı', String(e.message || e));
    });
  }

  progress(ph, v) {
    if (!this.loading) return;
    const p = Math.round(v * 100);
    $('loadText').textContent = (ph === 1 ? `Model dönüştürülüyor… %${p}\n` : `Görüntü hazırlanıyor… %${p}\n`) + this.loadName;
    $('loadBar').value = Math.round(v * 1000);
  }

  setModel(m, parts) {
    this.model = m;
    const t = new ViewerTab(m, -1, 'Montaj', Camera);
    this.tabs = [t]; this.tabIndex = 0; this.currentPick = null;
    this.initCamera(t);
    this.renderer.setModel(m, parts);
    this.uploaded = true;
    $('title').textContent = m.fileName;
    this.expanded = new Set(m.nodes.filter(n => n.depth < 1 && n.children.length).map(n => n.id));
    $('card').hidden = true;
    this.refreshTabs(); this.refreshTree(); this.updateButtons(); this.push();
  }

  isReady() { return !!this.model && this.uploaded && !this.loading && this.renderer.frameCount > 0; }

  // ===================================================================== kamera
  worldUp() { return this.upZ ? [0, 0, 1] : [0, 1, 0]; }
  get tab() { return this.tabs[this.tabIndex] || null; }
  aspect() { return this.W / Math.max(1, this.H); }
  initCamera(t) {
    if (t.model.is2D) { t.camera.setAxes([0, 0, 1], [0, 1, 0]); t.camera.ortho = true; this.fitTab(t); return; }
    this.presetAxes(t.camera, 'iso'); this.fitTab(t);
  }
  fitTab(t) {
    const f2 = t.model.is2D && t.rootNode < 0 && !t.hidden.some(x => x) ? t.model.fit2D() : null;
    if (f2) { t.camera.fit(f2[0], f2[1], this.aspect()); return; }
    const vis = t.visibleList();
    const b = t.model.bounds(vis.length ? vis : t.model.instancesUnder(t.rootNode));
    if (b) t.camera.fit(b[0], b[1], this.aspect());
  }
  fitView(push) { if (!this.tab) return; this.fitTab(this.tab); if (push) this.push(); }
  presetAxes(c, name) {
    const z = this.upZ;
    const P = {
      front: z ? [[0, -1, 0], [0, 0, 1]] : [[0, 0, 1], [0, 1, 0]],
      back: z ? [[0, 1, 0], [0, 0, 1]] : [[0, 0, -1], [0, 1, 0]],
      top: z ? [[0, 0, 1], [0, 1, 0]] : [[0, 1, 0], [0, 0, -1]],
      bottom: z ? [[0, 0, -1], [0, -1, 0]] : [[0, -1, 0], [0, 0, 1]],
      right: [[1, 0, 0], z ? [0, 0, 1] : [0, 1, 0]],
      left: [[-1, 0, 0], z ? [0, 0, 1] : [0, 1, 0]],
      iso: z ? [[1, -1, 0.8], [0, 0, 1]] : [[1, 0.8, 1], [0, 1, 0]],
    }[name] || null;
    if (P) c.setAxes(P[0], P[1]);
  }
  setView(name) {
    const t = this.tab; if (!t) return;
    if (t.model.is2D) { this.fitTab(t); this.push(); return; }
    this.presetAxes(t.camera, name); this.fitTab(t); this.push();
  }
  showViewMenu() {
    if (!this.model) return;
    if (this.model.is2D) { this.toast('2D çizimde görünüm sabittir (üstten)'); return; }
    const items = [['front', 'Ön'], ['back', 'Arka'], ['top', 'Üst'], ['bottom', 'Alt'], ['right', 'Sağ'], ['left', 'Sol'], ['iso', 'İzometrik']]
      .map(([k, n]) => ({ label: n, fn: () => this.setView(k) }));
    const o = this.tab.camera.ortho;
    items.push({ label: (o ? '✓ ' : '') + 'Ortografik (paralel) izdüşüm', fn: () => { this.tab.camera.switchOrtho(!this.tab.camera.ortho); this.push(); } });
    items.push({ label: '💥 Patlatılmış görünüm', fn: () => this.setExplode(true) });
    this.menu('Görünüm', items);
  }

  // ===================================================================== hareketler
  pickParams(t, f) {
    const h = Math.max(1, this.H), tol = 14;
    return t.camera.ortho ? [tol, t.camera.orthoHeight / h, 0, f] : [tol, 0, 2 * Math.tan(t.camera.fovY / 2) / h, f];
  }
  pickReq(t, x, y, f, maskOverride) {
    return this.core.call('pick', {
      ray: t.camera.ray(x, y, this.W, this.H), params: this.pickParams(t, f),
      mask: maskOverride || t.pickableMask(), clip: t.clipPlane(), offsets: t.explodeOffsets(),
    });
  }
  onGestureStart(x, y) {
    const t = this.tab, m = this.model; if (!t || !m) return;
    const serial = ++this.gestureSerial;
    const b = m.bounds(t.visibleList());
    this.pivot = b ? [0, 1, 2].map(k => (b[0][k] + b[1][k]) / 2) : t.camera.target;
    if (m.is2D) return;
    this.pickReq(t, x, y, FILTER_FACE).then(r => {
      if (!r || serial !== this.gestureSerial || this.tab !== t) return;
      this.pivot = [r[3], r[4], r[5]];
      const depth = V.dot(V.sub(this.pivot, t.camera.eye), V.mul(t.camera.back, -1));
      if (depth > t.camera.minDist && !t.camera.ortho) t.camera.focusDist = depth;
    }).catch(() => {});
  }
  onOrbit(dx, dy) {
    const t = this.tab; if (!t) return;
    this.interacting = true;
    if (t.model.is2D) { t.camera.pan(dx, dy, this.H); this.push(); return; }
    t.camera.orbit(dx, dy, this.pivot, this.turntable, this.worldUp(), 0.4 * Math.PI / 180);
    this.push();
  }
  onPan(dx, dy) { const t = this.tab; if (!t) return; this.interacting = true; t.camera.pan(dx, dy, this.H); this.push(); }
  onZoom(f, cx, cy) { const t = this.tab; if (!t) return; this.interacting = true; t.camera.zoomAt(f, cx, cy, this.W, this.H); this.push(); }
  onRoll(a) { const t = this.tab; if (!t) return; t.camera.roll(-a, this.pivot); this.push(); }
  onGestureEnd() { if (this.interacting) { this.interacting = false; this.push(); } }
  onLoupe(x, y) { this.loupePos = [x, y]; this.push(); }
  onLoupeEnd(x, y) { this.loupePos = null; this.push(); if (x >= 0) this.onTap(x, y); }

  async onTap(x, y) {
    const t = this.tab, m = this.model; if (!t || !m) return;
    const hit = this.measureMode ? -1 : this.overlay.labelAt(x, y);
    if (hit >= 0 && hit < t.measurements.length) { this.showMeasureCard(t, hit); return; }
    const f = this.measureMode ? this.filter : (m.is2D ? FILTER_AUTO : FILTER_FACE);
    if (t.ghost && !this.measureMode) {
      const all = new Uint8Array(m.instances.length).map((_, i) => t.isVisible(i) ? 1 : 0);
      const r = await this.pickReq(t, x, y, f, all);
      if (r) { const i = r[0]; t.focused.has(i) ? t.focused.delete(i) : t.focused.add(i); t.selectedInstance = i; this.showPartCard(i); }
      this.push(); return;
    }
    const r = await this.pickReq(t, x, y, f);
    let pick = null;
    if (r) {
      const geom = await this.core.call('geom', { ent: r });
      const info = JSON.parse(await this.core.call('info', { ent: r }));
      pick = { arr: r, instance: r[0], type: r[1], point: [r[3], r[4], r[5]], geom, info };
    }
    this.onPicked(t, pick);
  }

  async onPicked(t, p) {
    if (t !== this.tab) return;
    if (!this.measureMode && t.model.is2D) {
      if (!p) { this.clearSelection(); return; }
      this.currentPick = p; t.selectedInstance = p.instance; this.lastInfoJson = JSON.stringify(p.info);
      const inf = Format.info(p.info), nodeId = t.model.instances[p.instance].node;
      this.showInfo(inf.title, inf.lines.join('\n').replace('Parça:', 'Katman:'), [
        { label: '🙈 Katmanı gizle', fn: () => this.hideInstance(p.instance) },
        { label: '📏 Ölçüme başla', fn: () => this.setMeasureMode(true) },
        { label: '🌳 Katmanlar', fn: () => { $('tree').hidden = false; this.reveal(nodeId); } },
      ]);
      this.push(); return;
    }
    if (!this.measureMode) {
      if (!p) { this.clearSelection(); return; }
      t.selectedInstance = p.instance; this.currentPick = null;
      this.showPartCard(p.instance); this.refreshTree(); this.push(); return;
    }
    if (!p) { t.pending = null; this.currentPick = null; $('card').hidden = true; this.push(); return; }
    this.lastInfoJson = JSON.stringify(p.info);
    const pend = t.pending;
    if (!pend) {
      t.pending = p; this.currentPick = p;
      const inf = Format.info(p.info);
      this.showInfo(inf.title, inf.lines.join('\n') + '\n\nİkinci bir geometri seçerek mesafe ölçün.', [{
        label: '📌 Sabitle', fn: () => {
          const c = p.info.center || p.info.point || p.point;
          t.measurements.push(new Measurement(p, null, p.info, inf.title, inf.lines, c, null, inf.label));
          t.pending = null; this.currentPick = null; $('card').hidden = true; this.push();
        },
      }]);
      this.push(); return;
    }
    this.currentPick = p;
    const res = JSON.parse(await this.core.call('measure', { a: pend.arr, b: p.arr }));
    this.lastMeasureJson = JSON.stringify(res);
    const title = `${Format.info(pend.info).title} ↔ ${Format.info(p.info).title}`;
    const lines = Format.measure(res), pairs = Format.pairs(res);
    t.measurements.push(new Measurement(pend, p, res, title, lines, res.p1, res.p2, pairs[0] ? Format.pairLabel(pairs[0], -1) : '', pairs));
    t.pending = null; this.currentPick = null;
    this.showMeasureCard(t, t.measurements.length - 1);
  }

  async onDoubleTap(x, y) {
    const t = this.tab, m = this.model; if (!t || !m) return;
    if (m.is2D) { t.camera.zoomAt(2, x, y, this.W, this.H); this.push(); return; }
    const r = await this.pickReq(t, x, y, FILTER_FACE);
    if (!r) { this.fitView(true); return; }
    t.camera.centerOn([r[3], r[4], r[5]]);
    t.camera.zoomAt(1.6, this.W / 2, this.H / 2, this.W, this.H);
    this.push();
  }

  async onLongPress(x, y) {
    const t = this.tab, m = this.model; if (!t || !m) return;
    const r = await this.pickReq(t, x, y, m.is2D ? FILTER_AUTO : FILTER_FACE);
    if (r) { t.selectedInstance = r[0]; this.push(); this.showNodeMenu(m.instances[r[0]].node); }
  }

  // ===================================================================== kartlar
  showInfo(title, body, actions = []) {
    $('cardTitle').textContent = title; $('cardBody').textContent = body;
    const a = $('cardActions'); a.innerHTML = '';
    for (const it of actions) a.appendChild(this.chip(it.label, it.fn, it.on));
    a.hidden = !actions.length; $('card').hidden = false;
  }
  showMeasureCard(t, idx) {
    const m = t.measurements[idx]; if (!m) return;
    t.selectedMeasure = idx;
    const actions = []; let body = '';
    const pr = m.pair;
    if (pr) {
      body += `${pr.name}: ${Format.len(pr.dist)}\nΔX ${Format.num(pr.delta(0))}   ΔY ${Format.num(pr.delta(1))}   ΔZ ${Format.num(pr.delta(2))}\n`;
      if (m.lines.length) body += '\n' + m.lines.join('\n');
      ['X', 'Y', 'Z'].forEach((ax, k) => actions.push({
        label: `${m.leg === k ? '● ' : ''}Δ${ax} ${Format.num(pr.delta(k))}`, on: m.leg === k,
        fn: () => { m.leg = m.leg === k ? -1 : k; this.showMeasureCard(t, idx); },
      }));
      if (m.pairs.length > 1) m.pairs.forEach((q, k) => { if (k !== m.active) actions.push({ label: `${q.symbol} ${q.name}`, fn: () => { m.active = k; m.leg = -1; this.showMeasureCard(t, idx); } }); });
    } else body = m.lines.join('\n');
    actions.push({ label: '🗑 Sil', fn: () => { t.measurements.splice(idx, 1); t.selectedMeasure = -1; $('card').hidden = true; this.push(); } });
    this.showInfo(`Ölçüm ${idx + 1}: ${m.title}`, body.trimEnd(), actions);
    this.push();
  }
  showPartCard(inst) {
    const m = this.model, node = m.nodeOfInstance(inst), part = m.parts[m.instances[inst].part];
    const same = m.instances.filter(i => i.part === m.instances[inst].part).length;
    const path = []; let p = node.parent;
    while (p >= 0) { path.unshift(m.nodes[p].name); p = m.nodes[p].parent; }
    let body = path.length ? `Konum: ${path.join(' › ')}\n` : '';
    body += `Parça: ${part.name}` + (same > 1 ? `  (montajda ${same} adet)` : '');
    const t = this.tab;
    this.showInfo(node.name, body, [
      { label: '🗗 Yeni sekmede aç', fn: () => this.openNodeInNewTab(node.id) },
      { label: '🙈 Gizle', fn: () => this.hideInstance(inst) },
      { label: '📐 Özellikler', fn: () => this.showProps(inst) },
      { label: '🎯 Odakla', fn: () => this.focusInstance(inst) },
      { label: '🌳 Ağaçta göster', fn: () => { $('tree').hidden = false; this.reveal(node.id); } },
      { label: t && t.ghost && t.focused.has(inst) ? '◐ Saydam yap' : '◐ Net göster', fn: () => this.toggleFocus(inst) },
    ]);
  }
  clearSelection() {
    const t = this.tab;
    if (t) { t.selectedInstance = -1; t.pending = null; t.selectedMeasure = -1; }
    this.currentPick = null; $('card').hidden = true; this.refreshTree(); this.push();
  }

  // ===================================================================== gizleme, sekmeler, ağaç
  hideInstance(i) { const t = this.tab; t.hidden[i] = 1; if (t.selectedInstance === i) t.selectedInstance = -1; $('card').hidden = true; this.refreshTree(); this.push(); this.toast('Gizlendi. 👁 ile hepsini geri getirebilirsiniz.'); }
  toggleHideNode(nodeId) {
    const t = this.tab, m = this.model;
    const insts = m.instancesUnder(nodeId).filter(i => t.inScope[i]);
    const all = insts.every(i => t.hidden[i]);
    for (const i of insts) t.hidden[i] = all ? 0 : 1;
    this.refreshTree(); this.push();
  }
  showOnly(nodeId) { const t = this.tab, keep = new Set(this.model.instancesUnder(nodeId)); t.hidden.forEach((_, i) => { t.hidden[i] = keep.has(i) ? 0 : 1; }); this.refreshTree(); this.fitView(false); this.push(); }
  showAll() { const t = this.tab; if (!t) return; t.hidden.fill(0); this.refreshTree(); this.push(); }
  focusInstance(i) { const b = this.model.bounds([i]); if (b) { this.tab.camera.fit(b[0], b[1], this.aspect()); this.push(); } }
  toggleFocus(i) {
    const t = this.tab;
    if (!t.ghost) { t.ghost = true; t.focused.clear(); t.focused.add(i); } else if (t.focused.has(i)) t.focused.delete(i); else t.focused.add(i);
    this.updateButtons(); this.push(); this.showPartCard(i);
  }
  openNodeInNewTab(nodeId) {
    const m = this.model, node = m.nodes[nodeId];
    const t = new ViewerTab(m, nodeId, node.name, Camera);
    if (this.tab) t.camera.set(this.tab.camera); else this.presetAxes(t.camera, 'iso');
    this.fitTab(t);
    this.tabs.push(t); this.tabIndex = this.tabs.length - 1;
    $('card').hidden = true; this.refreshTree(); this.refreshTabs(); this.updateButtons(); this.push();
  }
  switchTab(i) {
    if (i < 0 || i >= this.tabs.length) return;
    this.tabIndex = i; this.currentPick = null; $('card').hidden = true;
    $('explodeBar').hidden = !(this.tabs[i].explode > 0);
    this.refreshTabs(); this.updateButtons(); this.refreshTree(); this.push();
  }
  closeTab(i) { if (i <= 0) return; this.tabs.splice(i, 1); this.switchTab(Math.min(this.tabIndex >= i ? this.tabIndex - 1 : this.tabIndex, this.tabs.length - 1)); }
  refreshTabs() {
    const el = $('tabs'); el.innerHTML = ''; el.hidden = this.tabs.length <= 1;
    this.tabs.forEach((t, i) => {
      const d = document.createElement('div'); d.className = 'tab' + (i === this.tabIndex ? ' sel' : '');
      const s = document.createElement('span'); s.textContent = t.title.length > 26 ? t.title.slice(0, 25) + '…' : t.title; d.appendChild(s);
      if (i > 0) { const x = document.createElement('span'); x.className = 'x'; x.textContent = '✕'; x.onclick = (e) => { e.stopPropagation(); this.closeTab(i); }; d.appendChild(x); }
      d.onclick = () => this.switchTab(i);
      el.appendChild(d);
    });
  }
  toggleTree() { if (!this.model) return; $('tree').hidden = !$('tree').hidden; this.refreshTree(); }
  reveal(nodeId) {
    const m = this.model; let p = m.nodes[nodeId].parent;
    while (p >= 0) { this.expanded.add(p); p = m.nodes[p].parent; }
    this.refreshTree();
    document.querySelector(`.row[data-id="${nodeId}"]`)?.scrollIntoView({ block: 'center' });
  }
  refreshTree() {
    const list = $('treeList'); if (!list || !this.model || $('tree').hidden) return;
    const m = this.model, t = this.tab, q = $('treeSearch').value.trim().toLocaleLowerCase('tr-TR');
    const inScope = (id) => { if (!t || t.rootNode < 0) return true; let p = id; while (p >= 0) { if (p === t.rootNode) return true; p = m.nodes[p].parent; } return false; };
    const rows = [];
    if (q) { for (const n of m.nodes) if (n.name.toLocaleLowerCase('tr-TR').includes(q) && inScope(n.id)) rows.push(n.id); }
    else {
      const roots = t && t.rootNode >= 0 ? [t.rootNode] : m.nodes.filter(n => n.parent < 0).map(n => n.id);
      const walk = (id) => { rows.push(id); if (this.expanded.has(id)) for (const c of m.nodes[id].children) walk(c); };
      roots.forEach(walk);
    }
    const baseDepth = t && t.rootNode >= 0 ? m.nodes[t.rootNode].depth : 0;
    list.innerHTML = '';
    const frag = document.createDocumentFragment();
    for (const id of rows) {
      const n = m.nodes[id];
      const insts = m.instancesUnder(id), hidden = insts.length > 0 && insts.every(i => t.hidden[i]);
      const sel = t.selectedInstance >= 0 && m.instances[t.selectedInstance].node === id;
      const r = document.createElement('div'); r.className = 'row' + (hidden ? ' hid' : ''); r.dataset.id = id;
      r.style.paddingLeft = (q ? 0 : (n.depth - baseDepth) * 14) + 'px';
      const ar = document.createElement('span'); ar.className = 'ar'; ar.textContent = n.children.length ? (this.expanded.has(id) ? '▾' : '▸') : '';
      ar.onclick = () => { if (!n.children.length) return; this.expanded.has(id) ? this.expanded.delete(id) : this.expanded.add(id); this.refreshTree(); };
      const eye = document.createElement('span'); eye.className = 'eye'; eye.textContent = hidden ? '◌' : '●'; eye.style.color = hidden ? '#888' : 'rgb(120,200,255)';
      eye.onclick = () => this.toggleHideNode(id);
      const nm = document.createElement('span'); nm.className = 'nm' + (n.children.length ? ' asm' : '') + (sel ? ' sel' : '');
      nm.textContent = n.children.length ? `${n.name}  (${n.children.length})` : n.name;
      nm.onclick = () => this.onNodeTap(id);
      let lt = null;
      nm.onpointerdown = () => { lt = setTimeout(() => { lt = 'fired'; this.showNodeMenu(id); }, 550); };
      nm.onpointerup = nm.onpointerleave = () => { if (lt && lt !== 'fired') clearTimeout(lt); };
      nm.oncontextmenu = (e) => { e.preventDefault(); this.showNodeMenu(id); };
      r.append(ar, eye, nm); frag.appendChild(r);
    }
    list.appendChild(frag);
  }
  onNodeTap(id) {
    const n = this.model.nodes[id], t = this.tab;
    if (n.instance >= 0) { t.selectedInstance = n.instance; this.showPartCard(n.instance); } else $('card').hidden = true;
    this.refreshTree(); this.push();
  }
  showNodeMenu(nodeId) {
    const m = this.model, n = m.nodes[nodeId];
    const items = [
      { label: '🗗 Yeni sekmede aç', fn: () => this.openNodeInNewTab(nodeId) },
      { label: '🙈 Gizle / Göster', fn: () => this.toggleHideNode(nodeId) },
      { label: 'Sadece bunu göster', fn: () => this.showOnly(nodeId) },
      { label: '🎯 Odakla', fn: () => { const b = m.bounds(m.instancesUnder(nodeId)); if (b) { this.tab.camera.fit(b[0], b[1], this.aspect()); this.push(); } } },
    ];
    if (n.instance >= 0) items.push({ label: '📐 Özellikler', fn: () => this.showProps(n.instance) });
    items.push({ label: '◐ Saydam modda net göster', fn: () => { const t = this.tab; t.ghost = true; t.focused = new Set(m.instancesUnder(nodeId)); this.updateButtons(); this.push(); } });
    this.menu(n.name, items);
  }

  // ===================================================================== modlar
  setGhost(on) {
    const t = this.tab; if (!t) return;
    t.ghost = on;
    if (on && !t.focused.size && t.selectedInstance >= 0) t.focused.add(t.selectedInstance);
    if (on) this.toast(t.focused.size ? 'Saydam mod açık' : 'Saydam mod: net görmek istediğiniz parçalara dokunun');
    this.updateButtons(); this.push();
  }
  setExplode(on) {
    const t = this.tab; if (!t) return;
    if (on && this.measureMode) this.setMeasureMode(false);
    $('explodeBar').hidden = !on;
    if (on) { if (t.explode <= 0) t.explode = 0.5; this.explodeRange.value = Math.round(t.explode / 1.5 * 100); } else t.explode = 0;
    this.push();
  }
  setMeasureMode(on) {
    if (on && (this.tab?.explode || 0) > 0) { this.setExplode(false); this.toast('Ölçüm için patlatılmış görünüm kapatıldı'); }
    this.measureMode = on; $('measureBar').hidden = !on;
    if (this.tab) this.tab.pending = null;
    this.currentPick = null;
    if (on) this.showInfo('Ölçüm modu', 'Bir köşe, kenar, daire ya da yüzeye dokunun.\n• Tek seçim: çap, yarıçap, uzunluk, alan\n• İki seçim: mesafe, ΔX/ΔY/ΔZ, açı, merkezler\n• Hassas seçim: parmağınızı basılı tutun, büyüteçte artıyı noktaya getirip bırakın.\nFiltre ile sadece nokta, kenar veya yüzey seçebilirsiniz.');
    else $('card').hidden = true;
    this.updateButtons(); this.push();
  }
  setFilter(f) { this.filter = f; this.updateButtons(); }
  clearMeasurements() { const t = this.tab; if (!t) return; t.measurements = []; t.pending = null; t.selectedMeasure = -1; this.currentPick = null; $('card').hidden = true; this.push(); }
  showMeasureList() {
    const t = this.tab; if (!t || !t.measurements.length) { this.toast('Henüz ölçüm yok'); return; }
    this.menu('Ölçümler (açmak için dokunun)', t.measurements.map((m, i) => ({ label: `${i + 1}. ${m.title}\n   ${m.lines.join('\n   ')}`, fn: () => this.showMeasureCard(t, i) })));
  }
  toggleClip() { const t = this.tab; if (!t) return; t.clipOn = !t.clipOn; this.clipRange.value = Math.round(t.clipPos * 1000); this.updateButtons(); this.push(); }
  updateButtons() {
    const t = this.tab;
    const mark = (k, on) => document.querySelector(`#bottom button[data-k="${k}"]`)?.classList.toggle('on', !!on);
    mark('ghost', t?.ghost); mark('measure', this.measureMode); mark('clip', t?.clipOn);
    $('clipBar').hidden = !t?.clipOn;
    this.filterChips.forEach((c, i) => c.classList.toggle('on', i === this.filter));
    this.clipChips.forEach((c, i) => c.classList.toggle('on', !!t && i === t.clipAxis));
  }

  // ===================================================================== çizim durumu
  push() {
    const t = this.tab, m = this.model;
    if (!t || !m) { this.renderer.state = null; this.draw(); return; }
    const n = m.instances.length;
    const vis = new Uint8Array(n); for (let i = 0; i < n; i++) vis[i] = t.isVisible(i);
    const ghost = t.ghost && t.focused.size ? new Uint8Array(n).map((_, i) => t.focused.has(i) ? 0 : 1) : null;
    let hlF = [], hlL = [], hlP = [];
    const add = (p) => { if (!p) return; (p.type === ENT_FACE ? hlF : p.type === ENT_EDGE ? hlL : hlP).push(p.geom); };
    add(this.currentPick);
    const sm = t.measurements[t.selectedMeasure];
    if (sm) { add(sm.a); add(sm.b); }
    if (t.pending && t.pending !== this.currentPick) add(t.pending);
    const cat = (arr) => { if (!arr.length) return null; const len = arr.reduce((a, x) => a + x.length, 0), o = new Float32Array(len); let k = 0; for (const x of arr) { o.set(x, k); k += x.length; } return o; };
    this.extra = { hlLines: cat(hlL), hlPoints: cat(hlP), loupe: this.loupePos };
    this.renderer.state = {
      cam: t.camera.copy(), visible: vis, ghost, selected: this.measureMode ? -1 : t.selectedInstance,
      hlFaces: cat(hlF), clip: t.clipPlane(), showEdges: this.showEdges, interacting: this.interacting,
      loupe: this.loupePos, offsets: t.explodeOffsets(),
    };
    this.draw();
  }
  draw() {
    if (this.drawPending) return;
    this.drawPending = true;
    requestAnimationFrame(() => {
      this.drawPending = false;
      this.renderer.draw();
      this.overlay.draw(this.tab, this.extra || {});
    });
  }

  // ===================================================================== bilgi pencereleri
  async showProps(inst) {
    this.toast('Hesaplanıyor…');
    const j = JSON.parse(await this.core.call('props', { inst }));
    let s = `Parça: ${j.part}\n\n`;
    if (j.bbox) s += `Dış ölçüler (montaj eksenleri):\n  X ${Format.len(j.bbox[0])}\n  Y ${Format.len(j.bbox[1])}\n  Z ${Format.len(j.bbox[2])}\n`;
    if (j.bboxLocal) s += `Dış ölçüler (parçanın kendi ekseninde):\n  ${Format.num(j.bboxLocal[0])} × ${Format.num(j.bboxLocal[1])} × ${Format.num(j.bboxLocal[2])} ${Format.unit}\n`;
    const vol = j.volume || 0;
    s += `\nHacim: ${Format.vol(vol)}\nYüzey alanı: ${Format.area(j.area || 0)}\nAğırlık merkezi: ${Format.xyz(j.cog)}\n`;
    if (vol > 0) {
      s += '\nTahmini ağırlık:\n';
      for (const [n, rho] of [['Çelik', 7.85], ['Paslanmaz çelik', 8.0], ['Alüminyum', 2.7], ['Pirinç', 8.5], ['Bakır', 8.96], ['Dökme demir', 7.2], ['ABS / Plastik', 1.05], ['POM (Delrin)', 1.41]]) {
        const g = vol * rho / 1000;
        s += `  ${n} (${Format.plain(rho, 2)} g/cm³): ${g >= 1000 ? Format.plain(g / 1000, 3) + ' kg' : Format.plain(g, 1) + ' g'}\n`;
      }
    }
    s += `\nYüzey: ${j.faces}  Kenar: ${j.edges}`;
    this.modal(j.node, s);
  }
  showModelInfo() {
    const m = this.model; if (!m) { this.toast('Açık model yok'); return; }
    const s = m.stats, b = m.bounds(m.instances.map((_, i) => i));
    let msg = `Dosya: ${m.fileName}\n\nAğaç düğümü: ${s.nodes}\nParça örneği: ${s.instances}\nBenzersiz parça: ${s.parts}\nÜçgen: ${s.triangles}\n\n`;
    if (b) msg += `Montaj dış ölçüleri:\n  X ${Format.len(b[1][0] - b[0][0])}\n  Y ${Format.len(b[1][1] - b[0][1])}\n  Z ${Format.len(b[1][2] - b[0][2])}\n\n`;
    if (s.fromCache) msg += 'Önbellekten açıldı ⚡\n';
    msg += `Yükleme süresi: ${Format.plain(m.loadMs / 1000, 1)} sn`;
    this.modal('Model bilgisi', msg, [{ label: 'Parça listesi', fn: () => this.showPartList() }, { label: 'Tamam' }]);
  }
  showPartList() {
    const m = this.model; if (!m) return;
    const groups = new Map();
    m.instances.forEach((inst, i) => { if (!groups.has(inst.part)) groups.set(inst.part, []); groups.get(inst.part).push(i); });
    const entries = [...groups.entries()].sort((a, b) => m.parts[a[0]].name.localeCompare(m.parts[b[0]].name, 'tr'));
    this.menu(`Parça listesi (${entries.length} çeşit, ${m.instances.length} adet)`, entries.map(([p, insts]) => ({
      label: `${m.parts[p].name}   ×${insts.length}`,
      fn: () => { const t = this.tab; t.ghost = true; t.focused = new Set(insts); this.updateButtons(); this.push(); this.toast(`${m.parts[p].name} vurgulandı (saydam mod)`); },
    })));
  }
  async showCacheDialog() {
    const total = await Store.totalBytes();
    const opts = [0, 100, 300, 600, 1000];
    this.menu(`Önbellek (şu an ${(total / 1048576).toFixed(0)} MB, sınır ${Store.limitMB ? Store.limitMB + ' MB' : 'kapalı'})`, [
      ...opts.map(o => ({ label: (Store.limitMB === o ? '✓ ' : '') + (o ? `${o} MB` : 'Kapalı'), fn: () => { Store.limitMB = o; this.toast('Önbellek sınırı güncellendi'); } })),
      { label: '🗑 Önbelleği temizle', fn: async () => { await Store.clear(); this.toast('Önbellek temizlendi'); } },
    ]);
  }
  showMoreMenu() {
    const items = [
      { label: '📷 Ekran görüntüsü kaydet / paylaş', fn: () => this.saveScreenshot() },
      { label: 'Parça listesi', fn: () => this.showPartList() },
      { label: this.turntable ? 'Döndürme: Döner tabla ✓' : 'Döndürme: Serbest ✓', fn: () => { this.turntable = !this.turntable; Settings.set('turntable', this.turntable); } },
      { label: this.upZ ? 'Yukarı eksen: Z ✓' : 'Yukarı eksen: Y ✓', fn: () => { this.upZ = !this.upZ; Settings.set('upZ', this.upZ); this.setView('iso'); } },
      { label: this.showEdges ? 'Kenar çizgileri: Açık ✓' : 'Kenar çizgileri: Kapalı', fn: () => { this.showEdges = !this.showEdges; Settings.set('edges', this.showEdges); this.push(); } },
      { label: this.gest.rollEnabled ? 'İki parmakla çevirme: Açık ✓' : 'İki parmakla çevirme: Kapalı', fn: () => { this.gest.rollEnabled = !this.gest.rollEnabled; Settings.set('roll', this.gest.rollEnabled); } },
      { label: `Ondalık basamak: ${Format.decimals}`, fn: () => { Format.decimals = Format.decimals >= 4 ? 1 : Format.decimals + 1; Settings.set('decimals', Format.decimals); this.push(); } },
      { label: Format.inch ? 'Birim: inç ✓' : 'Birim: mm ✓', fn: () => { Format.inch = !Format.inch; Settings.set('inch', Format.inch); this.push(); } },
      { label: 'Önbellek…', fn: () => this.showCacheDialog() },
      { label: 'Ana ekrana ekleme', fn: () => this.modal('Ana ekrana ekleme', isIOS() ? 'Safari\'de alttaki Paylaş düğmesine (kare ve ok) dokunun, "Ana Ekrana Ekle"yi seçin.\n\nBöylece uygulama tam ekran açılır ve son açılanlar kalıcı olur.' : 'Chrome menüsünden (⋮) "Ana ekrana ekle" ya da "Uygulamayı yükle"yi seçin.\n\nAna ekrana eklendikten sonra WhatsApp\'ta dosyaya uzun basıp Paylaş → CAD Görüntüleyici ile doğrudan açabilirsiniz.') },
      { label: 'Hakkında', fn: () => fetch('version.txt').then(r => r.text()).catch(() => '?').then(v => this.modal('CAD Görüntüleyici (web)', `Sürüm ${String(v).trim()}\n\nSTEP okuma ve ölçüm: Open CASCADE Technology 7.8.1 (LGPL 2.1).\nDWG: LibreDWG (GPLv3).\nDosyalarınız sunucuya gönderilmez, cihazınızda işlenir.`)) },
    ];
    this.menu('Diğer', items);
  }
  async saveScreenshot() {
    const blob = await this.renderer.snapshot($('ov'));
    const file = new File([blob], `CAD_${Date.now()}.png`, { type: 'image/png' });
    if (navigator.canShare && navigator.canShare({ files: [file] })) { try { await navigator.share({ files: [file] }); return; } catch (e) {} }
    const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = file.name; a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  }
}

function escapeHtml(s) { return s.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }
function isIOS() { return /iPad|iPhone|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1); }

window.app = new App();
