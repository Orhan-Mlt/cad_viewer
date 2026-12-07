// Kamera ve vektör yardımcıları (Android Camera.kt'nin karşılığı)
export const V = {
  sub: (a, b) => [a[0] - b[0], a[1] - b[1], a[2] - b[2]],
  add: (a, b) => [a[0] + b[0], a[1] + b[1], a[2] + b[2]],
  mul: (a, s) => [a[0] * s, a[1] * s, a[2] * s],
  dot: (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2],
  cross: (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]],
  len: (a) => Math.hypot(a[0], a[1], a[2]),
  norm(a) { const l = V.len(a); return l < 1e-300 ? [0, 0, 1] : V.mul(a, 1 / l); },
  rot(v, k, ang) {
    const c = Math.cos(ang), s = Math.sin(ang), kxv = V.cross(k, v), kdv = V.dot(k, v);
    return [0, 1, 2].map(i => v[i] * c + kxv[i] * s + k[i] * kdv * (1 - c));
  },
};

export class Camera {
  constructor() {
    this.eye = [0, 0, 100]; this.right = [1, 0, 0]; this.up = [0, 1, 0]; this.back = [0, 0, 1];
    this.focusDist = 100; this.ortho = false; this.orthoHeight = 100; this.fovY = 40 * Math.PI / 180; this.minDist = 1e-3;
  }
  copy() { const c = new Camera(); c.set(this); return c; }
  set(o) {
    this.eye = [...o.eye]; this.right = [...o.right]; this.up = [...o.up]; this.back = [...o.back];
    this.focusDist = o.focusDist; this.ortho = o.ortho; this.orthoHeight = o.orthoHeight; this.fovY = o.fovY; this.minDist = o.minDist;
  }
  get target() { return V.sub(this.eye, V.mul(this.back, this.focusDist)); }
  reortho() {
    this.back = V.norm(this.back);
    this.right = V.norm(V.cross(this.up, this.back));
    this.up = V.norm(V.cross(this.back, this.right));
  }
  viewMatrix(out) {
    const r = this.right, u = this.up, b = this.back, e = this.eye;
    out[0] = r[0]; out[4] = r[1]; out[8] = r[2];
    out[1] = u[0]; out[5] = u[1]; out[9] = u[2];
    out[2] = b[0]; out[6] = b[1]; out[10] = b[2];
    out[12] = -V.dot(r, e); out[13] = -V.dot(u, e); out[14] = -V.dot(b, e);
    out[3] = 0; out[7] = 0; out[11] = 0; out[15] = 1;
    return out;
  }
  projMatrix(out, aspect, near, far) {
    out.fill(0);
    if (this.ortho) {
      const h = this.orthoHeight / 2, w = h * aspect;
      out[0] = 1 / w; out[5] = 1 / h; out[10] = -2 / (far - near); out[14] = -(far + near) / (far - near); out[15] = 1;
    } else {
      const f = 1 / Math.tan(this.fovY / 2);
      out[0] = f / aspect; out[5] = f; out[10] = (far + near) / (near - far); out[11] = -1; out[14] = 2 * far * near / (near - far);
    }
    return out;
  }
  ray(sx, sy, w, h) {
    const nx = 2 * sx / w - 1, ny = 1 - 2 * sy / h, aspect = w / h;
    if (this.ortho) {
      const hh = this.orthoHeight / 2;
      let o = V.add(V.add(this.eye, V.mul(this.right, nx * hh * aspect)), V.mul(this.up, ny * hh));
      o = V.add(o, V.mul(this.back, this.focusDist * 4));
      return [o[0], o[1], o[2], -this.back[0], -this.back[1], -this.back[2]];
    }
    const t = Math.tan(this.fovY / 2);
    const d = V.norm(V.add(V.add(V.mul(this.right, nx * t * aspect), V.mul(this.up, ny * t)), V.mul(this.back, -1)));
    return [this.eye[0], this.eye[1], this.eye[2], d[0], d[1], d[2]];
  }
  worldPerPixel(dist, h) { return this.ortho ? this.orthoHeight / h : 2 * dist * Math.tan(this.fovY / 2) / h; }
  applyRot(axisIn, ang, pivot) {
    if (ang === 0) return;
    const axis = V.norm(axisIn);
    this.eye = V.add(pivot, V.rot(V.sub(this.eye, pivot), axis, ang));
    this.right = V.rot(this.right, axis, ang); this.up = V.rot(this.up, axis, ang); this.back = V.rot(this.back, axis, ang);
  }
  orbit(dx, dy, pivot, turntable, worldUp, radPerPx) {
    const a = -dx * radPerPx, b = -dy * radPerPx;
    this.applyRot(turntable ? worldUp : this.up, a, pivot);
    if (turntable) {
      const nb = V.rot(this.back, this.right, b);
      if (Math.abs(V.dot(nb, worldUp)) < 0.995) this.applyRot(this.right, b, pivot);
    } else this.applyRot(this.right, b, pivot);
    this.reortho();
  }
  roll(ang, pivot) { this.applyRot(this.back, ang, pivot); this.reortho(); }
  pan(dx, dy, h) {
    const wpp = this.worldPerPixel(this.focusDist, h);
    this.eye = V.add(this.eye, V.add(V.mul(this.right, -dx * wpp), V.mul(this.up, dy * wpp)));
  }
  zoomAt(factorIn, sx, sy, w, h) {
    let factor = factorIn;
    if (this.ortho) {
      const nx = 2 * sx / w - 1, ny = 1 - 2 * sy / h, aspect = w / h;
      const newH = Math.max(this.orthoHeight / factor, this.minDist);
      factor = this.orthoHeight / newH;
      const off = V.add(V.mul(this.right, nx * this.orthoHeight / 2 * aspect), V.mul(this.up, ny * this.orthoHeight / 2));
      this.eye = V.add(this.eye, V.mul(off, 1 - 1 / factor));
      this.orthoHeight = newH;
      this.focusDist = this.orthoHeight / (2 * Math.tan(this.fovY / 2));
    } else {
      const newDist = Math.max(this.focusDist / factor, this.minDist);
      factor = this.focusDist / newDist;
      const r = this.ray(sx, sy, w, h), dir = [r[3], r[4], r[5]];
      const cosA = Math.max(1e-3, V.dot(dir, V.mul(this.back, -1)));
      const p = V.add(this.eye, V.mul(dir, this.focusDist / cosA));
      this.eye = V.add(this.eye, V.mul(V.sub(p, this.eye), 1 - 1 / factor));
      this.focusDist = newDist;
      this.orthoHeight = 2 * this.focusDist * Math.tan(this.fovY / 2);
    }
  }
  switchOrtho(on) {
    if (on === this.ortho) return;
    if (on) this.orthoHeight = 2 * this.focusDist * Math.tan(this.fovY / 2);
    else this.focusDist = this.orthoHeight / Math.max(1e-9, 2 * Math.tan(this.fovY / 2));
    this.ortho = on;
  }
  fit(mn, mx, aspect) {
    const c = [(mn[0] + mx[0]) / 2, (mn[1] + mx[1]) / 2, (mn[2] + mx[2]) / 2];
    let r = V.len(V.sub(mx, mn)) / 2;
    if (r < 1e-9) r = 1;
    let ex = 0, ey = 0, ez = 0;
    for (let k = 0; k < 8; k++) {
      const p = [k & 1 ? mx[0] : mn[0], k & 2 ? mx[1] : mn[1], k & 4 ? mx[2] : mn[2]];
      const v = V.sub(p, c);
      ex = Math.max(ex, Math.abs(V.dot(v, this.right))); ey = Math.max(ey, Math.abs(V.dot(v, this.up))); ez = Math.max(ez, Math.abs(V.dot(v, this.back)));
    }
    ex = Math.max(ex, r * 1e-3); ey = Math.max(ey, r * 1e-3);
    const ty = Math.tan(this.fovY / 2), tx = ty * aspect, margin = 1.12;
    const d = Math.max(ex / tx, ey / ty) * margin + ez;
    this.eye = V.add(c, V.mul(this.back, d));
    this.focusDist = d;
    this.orthoHeight = Math.max(2 * ey, 2 * ex / aspect) * margin;
    this.minDist = r * 1e-4;
  }
  setAxes(backDir, upDir) {
    this.back = V.norm(backDir); this.up = V.norm(upDir);
    this.right = V.norm(V.cross(this.up, this.back));
    this.up = V.norm(V.cross(this.back, this.right));
  }
  centerOn(p) {
    const d = V.dot(V.sub(p, this.eye), V.mul(this.back, -1));
    const cur = V.add(this.eye, V.mul(this.back, -d));
    this.eye = V.add(this.eye, V.sub(p, cur));
    if (d > this.minDist) this.focusDist = d;
  }
  project(p, w, h) {
    const v = V.sub(p, this.eye);
    const x = V.dot(v, this.right), y = V.dot(v, this.up), z = -V.dot(v, this.back), aspect = w / h;
    if (this.ortho) {
      const hh = this.orthoHeight / 2;
      return [(x / (hh * aspect) + 1) / 2 * w, (1 - y / hh) / 2 * h];
    }
    if (z <= 1e-9) return null;
    const t = Math.tan(this.fovY / 2);
    return [(x / (z * t * aspect) + 1) / 2 * w, (1 - y / (z * t)) / 2 * h];
  }
}

export function mat4mul(out, a, b) {
  for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) {
    out[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3];
  }
  return out;
}
