// Ölçü çizgileri, etiketler, DXF yazıları, eksen göstergesi, vurgular ve büyüteç çerçevesi (Android OverlayView.kt)
import { V } from './camera.js';
import { Format } from './format.js';
import { loupeRect } from './renderer.js';

const AXIS_COL = ['rgb(240,80,80)', 'rgb(90,210,90)', 'rgb(90,150,255)'];
const GOLD = 'rgb(255,196,60)', ORANGE = 'rgb(255,140,30)';

export class Overlay {
  constructor(canvas) {
    this.canvas = canvas;
    this.g = canvas.getContext('2d');
    this.labelRects = [];
  }
  /** Dokunulan ölçü etiketinin sırası (yoksa -1) */
  labelAt(x, y) {
    const pad = 8;
    for (let k = this.labelRects.length - 1; k >= 0; k--) {
      const [i, r] = this.labelRects[k];
      if (x >= r[0] - pad && x <= r[2] + pad && y >= r[1] - pad && y <= r[3] + pad) return i;
    }
    return -1;
  }
  draw(tab, extra) {
    const c = this.canvas, dpr = Math.min(window.devicePixelRatio || 1, 3);
    const w = c.clientWidth, h = c.clientHeight;
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) { c.width = Math.round(w * dpr); c.height = Math.round(h * dpr); }
    const g = this.g;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    this.labelRects = [];
    if (!tab || w <= 0 || h <= 0) return;
    const cam = tab.camera;
    if (tab.model.is2D && tab.model.texts.length) this.drawTexts(g, tab, w, h);
    // vurgular (kalın kenar + noktalar)
    if (extra.hlLines || extra.hlPoints) {
      g.lineCap = 'round'; g.strokeStyle = ORANGE; g.lineWidth = 4.5;
      const s = extra.hlLines;
      if (s) for (let k = 0; k + 5 < s.length; k += 6) {
        const a = cam.project([s[k], s[k + 1], s[k + 2]], w, h), b = cam.project([s[k + 3], s[k + 4], s[k + 5]], w, h);
        if (a && b) { g.beginPath(); g.moveTo(a[0], a[1]); g.lineTo(b[0], b[1]); g.stroke(); }
      }
      const p = extra.hlPoints;
      if (p) for (let k = 0; k + 2 < p.length; k += 3) {
        const a = cam.project([p[k], p[k + 1], p[k + 2]], w, h);
        if (a) { this.dot(g, a, 7, ORANGE); this.dot(g, a, 3, '#fff'); }
      }
    }
    tab.measurements.forEach((m, i) => {
      const pr = m.pair;
      if (pr) { this.drawPair(g, tab, i, m, pr, w, h); return; }
      const a = m.p1 && cam.project(m.p1, w, h), b = m.p2 && cam.project(m.p2, w, h);
      let lx, ly;
      if (a && b) { this.line(g, a, b, GOLD, 2.2); this.dot(g, a, 4.5, GOLD); this.dot(g, b, 4.5, GOLD); lx = (a[0] + b[0]) / 2; ly = (a[1] + b[1]) / 2; }
      else if (a) { this.dot(g, a, 4.5, GOLD); lx = a[0]; ly = a[1] - 14; } else return;
      this.labelRects.push([i, this.label(g, `${i + 1}: ${m.label}`, lx, ly, GOLD)]);
    });
    this.drawAxes(g, cam, h);
    if (extra.loupe) {
      const r = loupeRect(w, h, extra.loupe[0], extra.loupe[1]);
      const cx = r[0] + r[2] / 2, cy = r[1] + r[3] / 2, q = 10;
      g.strokeStyle = 'rgb(255,154,60)'; g.lineWidth = 2; g.strokeRect(r[0], r[1], r[2], r[3]);
      g.strokeStyle = 'rgb(255,230,80)'; g.lineWidth = 1.5;
      g.beginPath();
      g.moveTo(cx - 3 * q, cy); g.lineTo(cx - q, cy); g.moveTo(cx + q, cy); g.lineTo(cx + 3 * q, cy);
      g.moveTo(cx, cy - 3 * q); g.lineTo(cx, cy - q); g.moveTo(cx, cy + q); g.lineTo(cx, cy + 3 * q);
      g.stroke();
      this.dot(g, [cx, cy], 2.5, 'rgb(255,230,80)');
      g.strokeStyle = 'rgb(255,154,60)'; g.beginPath(); g.arc(extra.loupe[0], extra.loupe[1], 26, 0, Math.PI * 2); g.stroke();
    }
  }
  line(g, a, b, col, wdt, dash) {
    g.strokeStyle = col; g.lineWidth = wdt; g.lineCap = 'round'; g.setLineDash(dash || []);
    g.beginPath(); g.moveTo(a[0], a[1]); g.lineTo(b[0], b[1]); g.stroke(); g.setLineDash([]);
  }
  dot(g, p, r, col) { g.fillStyle = col; g.beginPath(); g.arc(p[0], p[1], r, 0, Math.PI * 2); g.fill(); }
  label(g, s, x, y, stroke) {
    g.font = 'bold 13px system-ui, sans-serif';
    const tw = g.measureText(s).width, pad = 5, th = 13;
    const r = [x - tw / 2 - pad, y - th - pad, x + tw / 2 + pad, y + pad * 0.6];
    g.fillStyle = 'rgba(20,22,26,0.8)'; g.strokeStyle = stroke; g.lineWidth = 1.2;
    g.beginPath(); if (g.roundRect) g.roundRect(r[0], r[1], r[2] - r[0], r[3] - r[1], 6); else g.rect(r[0], r[1], r[2] - r[0], r[3] - r[1]); g.fill(); g.stroke();
    g.fillStyle = '#fff'; g.fillText(s, x - tw / 2, y - 2);
    return r;
  }
  drawPair(g, tab, i, m, pr, w, h) {
    const cam = tab.camera, selected = tab.selectedMeasure === i;
    const q0 = pr.a, q1 = [pr.b[0], pr.a[1], pr.a[2]], q2 = [pr.b[0], pr.b[1], pr.a[2]], q3 = pr.b;
    const pts = [q0, q1, q2, q3].map(p => cam.project(p, w, h));
    if (pts.some(p => !p)) return;
    if (selected) for (let k = 0; k < 3; k++) {
      if (pr.delta(k) < 1e-9) continue;
      if (m.leg === k) this.line(g, pts[k], pts[k + 1], AXIS_COL[k], 4);
      else this.line(g, pts[k], pts[k + 1], AXIS_COL[k], 2.2, [10, 8]);
    }
    g.globalAlpha = selected && m.leg >= 0 ? 0.45 : 1;
    this.line(g, pts[0], pts[3], GOLD, 2.2); this.dot(g, pts[0], 4.5, GOLD); this.dot(g, pts[3], 4.5, GOLD);
    g.globalAlpha = 1;
    let lx = (pts[0][0] + pts[3][0]) / 2, ly = (pts[0][1] + pts[3][1]) / 2, stroke = GOLD;
    if (selected && m.leg >= 0 && m.leg <= 2) {
      lx = (pts[m.leg][0] + pts[m.leg + 1][0]) / 2; ly = (pts[m.leg][1] + pts[m.leg + 1][1]) / 2; stroke = AXIS_COL[m.leg];
    }
    this.labelRects.push([i, this.label(g, `${i + 1}: ${Format.pairLabel(pr, selected ? m.leg : -1)}`, lx, ly, stroke)]);
  }
  drawTexts(g, tab, w, h) {
    const cam = tab.camera, wpp = cam.worldPerPixel(cam.focusDist, h);
    let drawn = 0;
    for (const t of tab.model.texts) {
      const px = t.h / wpp;
      if (px < 3.5 || px > 600) continue;
      const p = cam.project([t.x, t.y, 0], w, h);
      if (!p || p[0] < -w || p[0] > 2 * w || p[1] < -h || p[1] > 2 * h) continue;
      g.save(); g.translate(p[0], p[1]); g.rotate(-t.rot);
      g.fillStyle = t.color === 'rgb(0,0,0)' ? '#fff' : t.color; g.font = `${px}px system-ui, sans-serif`;
      t.s.split('\n').forEach((line, k) => g.fillText(line, 0, k * px * 1.35));
      g.restore();
      if (++drawn > 4000) break;
    }
  }
  drawAxes(g, cam, h) {
    const cx = 40, cy = h - 40, len = 26;
    const axes = [[1, 0, 0], [0, 1, 0], [0, 0, 1]], names = ['X', 'Y', 'Z'];
    const order = [0, 1, 2].sort((a, b) => V.dot(axes[a], cam.back) - V.dot(axes[b], cam.back));
    g.font = 'bold 12px system-ui, sans-serif';
    for (const k of order) {
      const sx = V.dot(axes[k], cam.right), sy = -V.dot(axes[k], cam.up);
      this.line(g, [cx, cy], [cx + sx * len, cy + sy * len], AXIS_COL[k], 2.5);
      g.fillStyle = AXIS_COL[k]; g.fillText(names[k], cx + sx * (len + 8) - 4, cy + sy * (len + 8) + 4);
    }
  }
}
