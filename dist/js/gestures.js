// Dokunmatik ve fare hareketleri (Android CadGLView.kt karşılığı)
// tek parmak: döndür | iki parmak: kaydır + sıkıştırarak zoom (+ isteğe bağlı çevirme)
// dokunma / çift dokunma / uzun basma (ölçüm modunda büyüteç). Fare: sol=döndür, sağ/orta=kaydır, tekerlek=zoom
export class Gestures {
  constructor(el, L) {
    this.el = el; this.L = L;
    this.pts = new Map();
    this.mode = 0; // 0 yok, 1 döndür, 2 iki parmak, 3 bekle, 4 büyüteç, 5 fare kaydırma
    this.rollEnabled = false;
    this.loupeEnabled = () => false;
    this.slop = 8; this.lastTap = 0; this.lastTapPos = null; this.longTimer = null; this.tapTimer = null;
    el.style.touchAction = 'none';
    el.addEventListener('pointerdown', e => this.down(e));
    el.addEventListener('pointermove', e => this.move(e));
    el.addEventListener('pointerup', e => this.up(e));
    el.addEventListener('pointercancel', e => this.up(e, true));
    el.addEventListener('contextmenu', e => e.preventDefault());
    el.addEventListener('wheel', e => {
      e.preventDefault();
      const r = el.getBoundingClientRect();
      this.L.onZoom(Math.exp(-e.deltaY * 0.0015), e.clientX - r.left, e.clientY - r.top);
      clearTimeout(this.wheelEnd);
      this.wheelEnd = setTimeout(() => this.L.onGestureEnd(), 150);
    }, { passive: false });
  }
  pos(e) { const r = this.el.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top]; }
  two() {
    const [a, b] = [...this.pts.values()];
    return { cx: (a[0] + b[0]) / 2, cy: (a[1] + b[1]) / 2, span: Math.hypot(a[0] - b[0], a[1] - b[1]), ang: Math.atan2(b[1] - a[1], b[0] - a[0]) };
  }
  cancelTimers() { clearTimeout(this.longTimer); this.longTimer = null; }
  down(e) {
    this.el.setPointerCapture?.(e.pointerId);
    const p = this.pos(e);
    this.pts.set(e.pointerId, p);
    if (this.pts.size === 1) {
      this.mode = e.pointerType === 'mouse' && e.button !== 0 ? 5 : 0;
      this.started = false; this.down0 = p; this.last = p; this.downTime = performance.now();
      this.L.onGestureStart(p[0], p[1]);
      this.cancelTimers();
      if (this.mode === 0) this.longTimer = setTimeout(() => {
        this.longTimer = null;
        if (this.mode !== 0) return;
        if (this.loupeEnabled()) { this.mode = 4; this.started = true; this.L.onLoupe(this.last[0], this.last[1]); }
        else { this.mode = 3; this.longFired = true; this.L.onLongPress(this.last[0], this.last[1]); }
      }, 500);
      this.longFired = false;
    } else if (this.pts.size === 2 && this.mode !== 4) {
      this.cancelTimers();
      this.mode = 2; this.started = true; this.prev = this.two();
    }
  }
  move(e) {
    if (!this.pts.has(e.pointerId)) return;
    const p = this.pos(e);
    this.pts.set(e.pointerId, p);
    if (this.mode === 4) { this.last = p; this.L.onLoupe(p[0], p[1]); return; }
    if (this.mode === 5) { const dx = p[0] - this.last[0], dy = p[1] - this.last[1]; this.last = p; this.L.onPan(dx, dy); return; }
    if (this.pts.size === 1 && (this.mode === 0 || this.mode === 1)) {
      if (this.mode === 0) {
        if (Math.hypot(p[0] - this.down0[0], p[1] - this.down0[1]) > this.slop) { this.mode = 1; this.started = true; this.cancelTimers(); this.last = p; }
        else this.last = p;
        return;
      }
      const dx = p[0] - this.last[0], dy = p[1] - this.last[1];
      this.last = p;
      if (dx || dy) this.L.onOrbit(dx, dy);
    } else if (this.mode === 2 && this.pts.size >= 2) {
      const t = this.two(), pv = this.prev;
      if (t.cx !== pv.cx || t.cy !== pv.cy) this.L.onPan(t.cx - pv.cx, t.cy - pv.cy);
      if (pv.span > 10 && t.span > 10 && t.span !== pv.span) this.L.onZoom(t.span / pv.span, t.cx, t.cy);
      if (this.rollEnabled) {
        let da = t.ang - pv.ang;
        if (da > Math.PI) da -= 2 * Math.PI; if (da < -Math.PI) da += 2 * Math.PI;
        if (da) this.L.onRoll(da);
      }
      this.prev = t;
    }
  }
  up(e, cancelled) {
    if (!this.pts.has(e.pointerId)) return;
    const p = this.pos(e);
    this.pts.delete(e.pointerId);
    if (this.pts.size > 0) { if (this.mode === 2) this.mode = 3; return; }
    this.cancelTimers();
    const mode = this.mode;
    this.mode = 0;
    if (mode === 4) { this.L.onLoupeEnd(cancelled ? -1 : p[0], cancelled ? -1 : p[1]); return; }
    if (this.started) { this.L.onGestureEnd(); return; }
    if (cancelled || this.longFired || mode !== 0) return;
    // dokunma / çift dokunma
    const now = performance.now();
    if (this.lastTapPos && now - this.lastTap < 300 && Math.hypot(p[0] - this.lastTapPos[0], p[1] - this.lastTapPos[1]) < 30) {
      clearTimeout(this.tapTimer); this.tapTimer = null; this.lastTap = 0; this.lastTapPos = null;
      this.L.onDoubleTap(p[0], p[1]);
      return;
    }
    this.lastTap = now; this.lastTapPos = p;
    this.tapTimer = setTimeout(() => { this.tapTimer = null; this.L.onTap(p[0], p[1]); }, 280);
  }
}
