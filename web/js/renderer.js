// WebGL2 çizici (Android CadRenderer.kt karşılığı)
import { V, mat4mul } from './camera.js';

const MESH_VS = `#version 300 es
layout(location=0) in vec3 aPos; layout(location=1) in vec3 aNrm; layout(location=2) in vec4 aCol;
uniform mat4 uVP; uniform mat4 uM; uniform mat4 uV;
out vec3 vN; out vec4 vC; out vec3 vW; out vec3 vVP;
void main(){ vec4 w = uM * vec4(aPos,1.0); vW = w.xyz; vec4 vp = uV * w; vVP = vp.xyz;
  vN = mat3(uV) * mat3(uM) * aNrm; vC = aCol; gl_Position = uVP * w; }`;
const MESH_FS = `#version 300 es
precision highp float;
in vec3 vN; in vec4 vC; in vec3 vW; in vec3 vVP;
uniform vec4 uOverride; uniform float uAlpha; uniform float uHighlight; uniform vec4 uClip; uniform int uClipOn; uniform int uOrtho;
out vec4 frag;
void main(){
  if (uClipOn == 1 && dot(vec4(vW,1.0), uClip) < 0.0) discard;
  vec3 base = uOverride.a > 0.0 ? uOverride.rgb : vC.rgb;
  vec3 n = normalize(vN); vec3 v = uOrtho == 1 ? vec3(0.0,0.0,1.0) : normalize(-vVP);
  bool backSide = !gl_FrontFacing; if (backSide) n = -n;
  float d = abs(dot(n, v)); vec3 l2 = normalize(vec3(-0.4,0.8,0.45)); float d2 = max(dot(n,l2),0.0);
  float spec = pow(max(dot(reflect(-v,n),v),0.0),64.0)*0.10;
  vec3 c = base*(0.28+0.62*d+0.18*d2)+vec3(spec);
  if (backSide && uClipOn == 1) c = mix(c, vec3(0.85,0.35,0.25), 0.6);
  c = mix(c, vec3(1.0,0.62,0.2), uHighlight*0.45);
  frag = vec4(c, uAlpha*vC.a); }`;
const LINE_VS = `#version 300 es
layout(location=0) in vec3 aPos; uniform mat4 uMVP; uniform mat4 uM; uniform float uPointSize; out vec3 vW;
void main(){ vW = (uM*vec4(aPos,1.0)).xyz; gl_Position = uMVP*vec4(aPos,1.0); gl_PointSize = uPointSize; }`;
const LINE_FS = `#version 300 es
precision mediump float; in vec3 vW; uniform vec4 uColor; uniform vec4 uClip; uniform int uClipOn; uniform int uRound; out vec4 frag;
void main(){ if (uClipOn == 1 && dot(vec4(vW,1.0), uClip) < 0.0) discard;
  if (uRound == 1) { vec2 c = gl_PointCoord - 0.5; if (dot(c,c) > 0.25) discard; } frag = uColor; }`;
const BG_VS = `#version 300 es
out float vY; void main(){ vec2 p = vec2(gl_VertexID==1?3.0:-1.0, gl_VertexID==2?3.0:-1.0); vY = p.y*0.5+0.5; gl_Position = vec4(p,0.0,1.0); }`;
const BG_FS = `#version 300 es
precision mediump float; in float vY; out vec4 frag;
void main(){ frag = vec4(mix(vec3(0.10,0.11,0.13), vec3(0.27,0.30,0.35), clamp(vY,0.0,1.0)), 1.0); }`;

export const LOUPE_ZOOM = 3;
export function loupeRect(w, h, fx, fy) {
  const size = Math.floor(Math.min(w, h) * 0.42), margin = Math.floor(Math.min(w, h) * 0.03);
  const x = fx > w / 2 ? margin : w - size - margin;
  const y = fy < size + 2 * margin ? h - size - margin : margin;
  return [x, y, size, size];
}

export class Renderer {
  constructor(canvas) {
    this.canvas = canvas;
    const gl = canvas.getContext('webgl2', { antialias: true, preserveDrawingBuffer: true });
    if (!gl) throw new Error('Bu tarayıcı WebGL2 desteklemiyor');
    this.gl = gl;
    this.mesh = this.program(MESH_VS, MESH_FS, ['uVP', 'uM', 'uV', 'uOverride', 'uAlpha', 'uHighlight', 'uClip', 'uClipOn', 'uOrtho']);
    this.line = this.program(LINE_VS, LINE_FS, ['uMVP', 'uM', 'uPointSize', 'uColor', 'uClip', 'uClipOn', 'uRound']);
    this.bg = this.program(BG_VS, BG_FS, []);
    this.bgVao = gl.createVertexArray();
    this.hlVao = gl.createVertexArray(); this.hlVbo = gl.createBuffer();
    this.parts = []; this.model = null; this.state = null;
    this.view = new Float32Array(16); this.proj = new Float32Array(16); this.vp = new Float32Array(16);
    this.tmp = new Float32Array(16); this.mvp = new Float32Array(16); this.ident = new Float32Array([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]);
    this.frameCount = 0; this.lastDrawn = 0; this.pending = false;
  }
  program(vs, fs, names) {
    const gl = this.gl;
    const sh = (t, s) => { const o = gl.createShader(t); gl.shaderSource(o, s); gl.compileShader(o);
      if (!gl.getShaderParameter(o, gl.COMPILE_STATUS)) console.error(gl.getShaderInfoLog(o)); return o; };
    const p = gl.createProgram();
    gl.attachShader(p, sh(gl.VERTEX_SHADER, vs)); gl.attachShader(p, sh(gl.FRAGMENT_SHADER, fs)); gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) console.error(gl.getProgramInfoLog(p));
    const u = { p };
    for (const n of names) u[n] = gl.getUniformLocation(p, n);
    return u;
  }
  /** parts: [{pos,nrm,col,idx,edge}] */
  setModel(model, parts) {
    const gl = this.gl;
    for (const p of this.parts) { p.bufs.forEach(b => gl.deleteBuffer(b)); gl.deleteVertexArray(p.vao); gl.deleteVertexArray(p.evao); }
    this.parts = [];
    this.model = model;
    if (!model) return;
    for (const d of parts) {
      const bufs = [], vao = gl.createVertexArray(), evao = gl.createVertexArray();
      let idxCount = 0, edgeCount = 0;
      if (d.pos && d.idx && d.idx.length) {
        gl.bindVertexArray(vao);
        const b0 = gl.createBuffer(); bufs.push(b0); gl.bindBuffer(gl.ARRAY_BUFFER, b0); gl.bufferData(gl.ARRAY_BUFFER, d.pos, gl.STATIC_DRAW);
        gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 12, 0);
        if (d.nrm && d.nrm.length) {
          const b1 = gl.createBuffer(); bufs.push(b1); gl.bindBuffer(gl.ARRAY_BUFFER, b1); gl.bufferData(gl.ARRAY_BUFFER, d.nrm, gl.STATIC_DRAW);
          gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 3, gl.FLOAT, false, 12, 0);
        } else { gl.disableVertexAttribArray(1); gl.vertexAttrib3f(1, 0, 0, 1); }
        if (d.col && d.col.length) {
          const b2 = gl.createBuffer(); bufs.push(b2); gl.bindBuffer(gl.ARRAY_BUFFER, b2); gl.bufferData(gl.ARRAY_BUFFER, d.col, gl.STATIC_DRAW);
          gl.enableVertexAttribArray(2); gl.vertexAttribPointer(2, 4, gl.UNSIGNED_BYTE, true, 4, 0);
        } else { gl.disableVertexAttribArray(2); gl.vertexAttrib4f(2, 0.72, 0.74, 0.78, 1); }
        const b3 = gl.createBuffer(); bufs.push(b3); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, b3); gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, d.idx, gl.STATIC_DRAW);
        idxCount = d.idx.length;
        gl.bindVertexArray(null);
      }
      if (d.edge && d.edge.length) {
        gl.bindVertexArray(evao);
        const b4 = gl.createBuffer(); bufs.push(b4); gl.bindBuffer(gl.ARRAY_BUFFER, b4); gl.bufferData(gl.ARRAY_BUFFER, d.edge, gl.STATIC_DRAW);
        gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 12, 0);
        edgeCount = d.edge.length / 3;
        gl.bindVertexArray(null);
      }
      this.parts.push({ vao, evao, bufs, idxCount, edgeCount });
    }
  }
  requestRender() {
    if (this.pending) return;
    this.pending = true;
    requestAnimationFrame(() => { this.pending = false; this.draw(); });
  }
  resize() {
    const dpr = Math.min(window.devicePixelRatio || 1, 3);
    const w = Math.max(1, Math.round(this.canvas.clientWidth * dpr)), h = Math.max(1, Math.round(this.canvas.clientHeight * dpr));
    if (this.canvas.width !== w || this.canvas.height !== h) { this.canvas.width = w; this.canvas.height = h; }
    this.dpr = dpr;
  }
  draw() {
    const gl = this.gl;
    this.resize();
    const W = this.canvas.width, H = this.canvas.height;
    this.frameCount++;
    gl.viewport(0, 0, W, H);
    gl.disable(gl.DEPTH_TEST); gl.depthMask(true);
    gl.clearColor(0.12, 0.13, 0.15, 1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    gl.useProgram(this.bg.p); gl.bindVertexArray(this.bgVao); gl.drawArrays(gl.TRIANGLES, 0, 3); gl.bindVertexArray(null);
    const m = this.model, st = this.state;
    if (!m || !st || this.parts.length !== m.parts.length) return;
    this.drawModel(m, st, null, W, H);
    if (st.loupe) {
      const lp = [st.loupe[0] * this.dpr, st.loupe[1] * this.dpr];
      const r = loupeRect(W, H, lp[0], lp[1]);
      const glY = H - r[1] - r[3];
      gl.enable(gl.SCISSOR_TEST); gl.scissor(r[0], glY, r[2], r[3]); gl.viewport(r[0], glY, r[2], r[3]);
      gl.clearColor(0.16, 0.17, 0.2, 1); gl.depthMask(true); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
      const fx = 2 * lp[0] / W - 1, fy = 1 - 2 * lp[1] / H, k = LOUPE_ZOOM, sx = k * W / r[2], sy = k * H / r[3];
      const lens = new Float32Array(16); lens[0] = sx; lens[5] = sy; lens[10] = 1; lens[15] = 1; lens[12] = -sx * fx; lens[13] = -sy * fy;
      this.drawModel(m, st, lens, W, H);
      gl.disable(gl.SCISSOR_TEST); gl.viewport(0, 0, W, H);
    }
  }
  modelMatrix(m, i, offs) {
    const base = m.instances[i].matrix;
    if (!offs) return base;
    this.tmp.set(base); this.tmp[12] += offs[3 * i]; this.tmp[13] += offs[3 * i + 1]; this.tmp[14] += offs[3 * i + 2];
    return this.tmp;
  }
  drawModel(m, st, lens, W, H) {
    const gl = this.gl, cam = st.cam;
    const vis0 = [];
    for (let i = 0; i < m.instances.length; i++) if (st.visible[i]) vis0.push(i);
    const b = m.bounds(vis0.length ? vis0 : m.instances.map((_, i) => i));
    if (!b) return;
    const c = [0, 1, 2].map(k => (b[0][k] + b[1][k]) / 2);
    let r = Math.max(1e-6, V.len(V.sub(b[1], b[0])) / 2);
    const offs = st.offsets;
    if (offs) { let mx = 0; for (const v of offs) mx = Math.max(mx, Math.abs(v)); r += mx * 1.8; }
    const dc = -V.dot(V.sub(c, cam.eye), cam.back);
    let far = dc + r * 1.5, near = dc - r * 1.5;
    if (cam.ortho) { if (far < 1e-6) far = 1; if (near > far - 1e-6) near = far - 1; }
    else { far = Math.max(far, r * 1e-3); near = Math.max(near, far * 1e-4); }
    cam.viewMatrix(this.view); cam.projMatrix(this.proj, W / H, near, far);
    const vp = this.vp;
    mat4mul(vp, this.proj, this.view);
    if (lens) { const t = new Float32Array(16); mat4mul(t, lens, vp); vp.set(t); }
    // görüş alanı elemesi
    const planes = new Float32Array(24);
    for (let p = 0; p < 6; p++) {
      const row = p >> 1, sg = p % 2 === 0 ? 1 : -1;
      let a = vp[3] + sg * vp[row], bb = vp[7] + sg * vp[4 + row], cc = vp[11] + sg * vp[8 + row], dd = vp[15] + sg * vp[12 + row];
      const l = Math.max(1e-20, Math.hypot(a, bb, cc));
      planes.set([a / l, bb / l, cc / l, dd / l], 4 * p);
    }
    const sph = m.instSphere;
    const vis = vis0.filter(i => {
      let x = sph[4 * i], y = sph[4 * i + 1], z = sph[4 * i + 2]; const rr = sph[4 * i + 3];
      if (offs) { x += offs[3 * i]; y += offs[3 * i + 1]; z += offs[3 * i + 2]; }
      for (let p = 0; p < 6; p++) if (planes[4 * p] * x + planes[4 * p + 1] * y + planes[4 * p + 2] * z + planes[4 * p + 3] < -rr) return false;
      return true;
    });
    this.lastDrawn = vis.length;
    gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LEQUAL); gl.disable(gl.CULL_FACE);
    const clip = st.clip, ghost = st.ghost, M = this.mesh, L = this.line;
    gl.useProgram(M.p);
    gl.uniformMatrix4fv(M.uVP, false, vp); gl.uniformMatrix4fv(M.uV, false, this.view); gl.uniform1i(M.uOrtho, cam.ortho ? 1 : 0);
    if (clip) { gl.uniform1i(M.uClipOn, 1); gl.uniform4f(M.uClip, clip[0], clip[1], clip[2], clip[3]); } else gl.uniform1i(M.uClipOn, 0);
    gl.enable(gl.POLYGON_OFFSET_FILL); gl.polygonOffset(1, 1); gl.disable(gl.BLEND);
    const drawInst = (i, alpha, sel) => {
      const inst = m.instances[i], p = this.parts[inst.part];
      if (!p || !p.idxCount) return;
      gl.uniformMatrix4fv(M.uM, false, this.modelMatrix(m, i, offs));
      const col = inst.color;
      if (col) gl.uniform4f(M.uOverride, col[0], col[1], col[2], 1); else gl.uniform4f(M.uOverride, 0, 0, 0, 0);
      gl.uniform1f(M.uAlpha, alpha); gl.uniform1f(M.uHighlight, sel ? 1 : 0);
      gl.bindVertexArray(p.vao); gl.drawElements(gl.TRIANGLES, p.idxCount, gl.UNSIGNED_INT, 0); gl.bindVertexArray(null);
    };
    for (const i of vis) { if (ghost && ghost[i]) continue; drawInst(i, 1, st.selected === i); }
    gl.disable(gl.POLYGON_OFFSET_FILL);
    // kenarlar
    const drawEdges = m.is2D || (st.showEdges && !(st.interacting && m.totalSegments > 250000));
    const setClip = (cl) => { if (cl) { gl.uniform1i(L.uClipOn, 1); gl.uniform4f(L.uClip, cl[0], cl[1], cl[2], cl[3]); } else gl.uniform1i(L.uClipOn, 0); };
    if (drawEdges) {
      gl.useProgram(L.p); setClip(clip); gl.uniform1f(L.uPointSize, 1); gl.uniform1i(L.uRound, 0);
      gl.uniform4f(L.uColor, 0.06, 0.07, 0.08, 1);
      for (const i of vis) {
        if (ghost && ghost[i]) continue;
        const p = this.parts[m.instances[i].part];
        if (!p || !p.edgeCount) continue;
        const mm = this.modelMatrix(m, i, offs);
        mat4mul(this.mvp, vp, mm);
        gl.uniformMatrix4fv(L.uMVP, false, this.mvp); gl.uniformMatrix4fv(L.uM, false, mm);
        if (m.is2D) {
          const cc = m.instances[i].color;
          if (st.selected === i) gl.uniform4f(L.uColor, 1, 0.62, 0.2, 1);
          else if (cc) gl.uniform4f(L.uColor, cc[0], cc[1], cc[2], 1); else gl.uniform4f(L.uColor, 1, 1, 1, 1);
        }
        gl.bindVertexArray(p.evao); gl.drawArrays(gl.LINES, 0, p.edgeCount);
      }
      gl.bindVertexArray(null);
    }
    // saydam parçalar
    if (ghost) {
      gl.useProgram(M.p); gl.enable(gl.BLEND); gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA); gl.depthMask(false);
      for (const i of vis) if (ghost[i]) drawInst(i, 0.14, false);
      gl.depthMask(true); gl.disable(gl.BLEND);
    }
    // seçili yüz vurgusu
    if (st.hlFaces && st.hlFaces.length) {
      gl.useProgram(L.p); setClip(null);
      gl.uniformMatrix4fv(L.uMVP, false, vp); gl.uniformMatrix4fv(L.uM, false, this.ident);
      gl.uniform1i(L.uRound, 0); gl.uniform1f(L.uPointSize, 1);
      gl.enable(gl.BLEND); gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
      gl.enable(gl.POLYGON_OFFSET_FILL); gl.polygonOffset(-2, -2);
      gl.uniform4f(L.uColor, 1, 0.55, 0.1, 0.55);
      gl.bindVertexArray(this.hlVao); gl.bindBuffer(gl.ARRAY_BUFFER, this.hlVbo);
      gl.bufferData(gl.ARRAY_BUFFER, st.hlFaces, gl.DYNAMIC_DRAW);
      gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 12, 0);
      gl.drawArrays(gl.TRIANGLES, 0, st.hlFaces.length / 3);
      gl.bindVertexArray(null); gl.disable(gl.POLYGON_OFFSET_FILL); gl.disable(gl.BLEND);
    }
  }
  /** Çizim + ölçü katmanını birleştirip PNG blob döndürür */
  async snapshot(overlayCanvas) {
    this.draw();
    const c = document.createElement('canvas');
    c.width = this.canvas.width; c.height = this.canvas.height;
    const g = c.getContext('2d');
    g.drawImage(this.canvas, 0, 0);
    if (overlayCanvas) g.drawImage(overlayCanvas, 0, 0, c.width, c.height);
    return new Promise(res => c.toBlob(res, 'image/png'));
  }
}
