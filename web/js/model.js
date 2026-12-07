// Model, sekme ve ölçüm yapıları (Android Model.kt / ViewerTab.kt karşılığı)
export class CadModel {
  constructor(fileName) {
    this.fileName = fileName;
    this.nodes = []; this.instances = []; this.parts = []; this.stats = {}; this.texts = []; this.loadMs = 0;
  }
  get is2D() { return !!this.stats.is2D; }
  parse(json) {
    const o = JSON.parse(json);
    this.nodes = o.nodes.map(n => ({ id: n.id, parent: n.p, depth: n.d, name: n.n, instance: n.i, hiddenInit: n.h === 1, children: [] }));
    for (const n of this.nodes) if (n.parent >= 0) this.nodes[n.parent].children.push(n.id);
    this.parts = o.parts.map(p => ({ name: p.n || 'Parça', vertexCount: p.v, triCount: p.t, segCount: p.e, bmin: p.min, bmax: p.max }));
    this.instances = o.instances.map(n => ({ node: n.node, part: n.part, matrix: new Float32Array(n.m), m: n.m, color: n.c || null }));
    const N = this.instances.length;
    this.instMin = new Array(N); this.instMax = new Array(N); this.instSphere = new Float32Array(N * 4);
    this.instances.forEach((inst, i) => {
      const p = this.parts[inst.part], m = inst.m;
      const mn = [Infinity, Infinity, Infinity], mx = [-Infinity, -Infinity, -Infinity];
      for (let c = 0; c < 8; c++) {
        const x = c & 1 ? p.bmax[0] : p.bmin[0], y = c & 2 ? p.bmax[1] : p.bmin[1], z = c & 4 ? p.bmax[2] : p.bmin[2];
        for (let r = 0; r < 3; r++) {
          const w = m[r] * x + m[4 + r] * y + m[8 + r] * z + m[12 + r];
          mn[r] = Math.min(mn[r], w); mx[r] = Math.max(mx[r], w);
        }
      }
      this.instMin[i] = mn; this.instMax[i] = mx;
      this.instSphere[4 * i] = (mn[0] + mx[0]) / 2; this.instSphere[4 * i + 1] = (mn[1] + mx[1]) / 2; this.instSphere[4 * i + 2] = (mn[2] + mx[2]) / 2;
      this.instSphere[4 * i + 3] = Math.hypot(mx[0] - mn[0], mx[1] - mn[1], mx[2] - mn[2]) / 2;
    });
  }
  parseTexts(json) {
    this.texts = JSON.parse(json).map(t => ({ x: t[0], y: t[1], h: t[2], rot: t[3], s: t[4], color: `rgb(${t[5]},${t[6]},${t[7]})` }));
  }
  get totalSegments() { return this.instances.reduce((a, i) => a + this.parts[i.part].segCount, 0); }
  instancesUnder(nodeId) {
    if (nodeId < 0) return this.instances.map((_, i) => i);
    const out = [], stack = [nodeId];
    while (stack.length) {
      const n = this.nodes[stack.pop()];
      if (n.instance >= 0) out.push(n.instance);
      for (const c of n.children) stack.push(c);
    }
    return out;
  }
  bounds(insts) {
    if (!insts.length) return null;
    const mn = [Infinity, Infinity, Infinity], mx = [-Infinity, -Infinity, -Infinity];
    for (const i of insts) for (let k = 0; k < 3; k++) { mn[k] = Math.min(mn[k], this.instMin[i][k]); mx[k] = Math.max(mx[k], this.instMax[i][k]); }
    return [mn, mx];
  }
  fit2D() {
    const f = this.stats.fit;
    if (!f || f[2] - f[0] <= 0 || f[3] - f[1] <= 0) return null;
    return [[f[0], f[1], 0], [f[2], f[3], 0]];
  }
  nodeOfInstance(i) { return this.nodes[this.instances[i].node]; }
}

/** Bir ölçü çizgisi */
export class MPair {
  constructor(key, symbol, name, a, b, dist) { Object.assign(this, { key, symbol, name, a, b, dist }); }
  delta(k) { return Math.abs(this.b[k] - this.a[k]); }
}

export class Measurement {
  constructor(a, b, result, title, lines, p1, p2, label, pairs = []) {
    Object.assign(this, { a, b, result, title, lines, p1, p2, label, pairs });
    this.active = 0; this.leg = -1;
  }
  get pair() { return this.pairs[this.active] || null; }
}

export class ViewerTab {
  constructor(model, rootNode, title, CameraCls) {
    this.model = model; this.rootNode = rootNode; this.title = title;
    this.camera = new CameraCls();
    const n = model.instances.length;
    this.hidden = new Uint8Array(n); this.inScope = new Uint8Array(n);
    this.ghost = false; this.focused = new Set(); this.selectedInstance = -1;
    this.measurements = []; this.pending = null; this.selectedMeasure = -1;
    this.clipOn = false; this.clipAxis = 2; this.clipFlip = false; this.clipPos = 0.5; this.explode = 0;
    for (const i of model.instancesUnder(rootNode)) this.inScope[i] = 1;
    for (const nd of model.nodes) if (nd.hiddenInit && nd.instance >= 0) this.hidden[nd.instance] = 1;
  }
  isVisible(i) { return this.inScope[i] && !this.hidden[i]; }
  visibleList() { const o = []; for (let i = 0; i < this.hidden.length; i++) if (this.isVisible(i)) o.push(i); return o; }
  pickableMask() {
    const m = new Uint8Array(this.hidden.length);
    for (let i = 0; i < m.length; i++) m[i] = this.isVisible(i) && (!this.ghost || !this.focused.size || this.focused.has(i)) ? 1 : 0;
    return m;
  }
  clipPlane() {
    if (!this.clipOn) return null;
    const vis = this.visibleList();
    const b = this.model.bounds(vis.length ? vis : this.model.instances.map((_, i) => i));
    if (!b) return null;
    const pos = b[0][this.clipAxis] + (b[1][this.clipAxis] - b[0][this.clipAxis]) * this.clipPos;
    const n = [0, 0, 0];
    n[this.clipAxis] = this.clipFlip ? 1 : -1;
    return [n[0], n[1], n[2], -n[this.clipAxis] * pos];
  }
  explodeOffsets() {
    if (this.explode <= 1e-6) return null;
    const all = this.model.instancesUnder(this.rootNode), b = this.model.bounds(all);
    if (!b) return null;
    const c = [0, 1, 2].map(k => (b[0][k] + b[1][k]) / 2), s = this.model.instSphere;
    const out = new Float32Array(this.model.instances.length * 3);
    for (const i of all) for (let k = 0; k < 3; k++) out[3 * i + k] = (s[4 * i + k] - c[k]) * this.explode;
    return out;
  }
}
