// Ölçüm sonuçlarını Türkçe metne çevirir (Android Format.kt karşılığı)
import { MPair } from './model.js';

export const Format = {
  decimals: 3,
  inch: false,
  conv(mm) { return this.inch ? mm / 25.4 : mm; },
  get unit() { return this.inch ? 'in' : 'mm'; },
  fmt(v, d) { return Number(v).toLocaleString('tr-TR', { minimumFractionDigits: d, maximumFractionDigits: d }); },
  num(mm) { return this.fmt(this.conv(mm), this.decimals); },
  len(mm) { return this.num(mm) + ' ' + this.unit; },
  area(a) { return this.inch ? this.fmt(a / 645.16, this.decimals) + ' in²' : this.fmt(a, Math.min(2, this.decimals)) + ' mm²'; },
  vol(v) { return this.inch ? this.fmt(v / 16387.064, this.decimals) + ' in³' : this.fmt(v, Math.min(2, this.decimals)) + ' mm³'; },
  deg(d) { return this.fmt(d, 2) + '°'; },
  plain(d, dec = 3) { return this.fmt(d, dec); },
  xyz(p) { return p ? `X ${this.num(p[0])}  Y ${this.num(p[1])}  Z ${this.num(p[2])}` : '-'; },

  info(j) {
    const lines = [];
    let title, label;
    const k = j.kind;
    if (k === 'vertex') { title = 'Köşe noktası'; lines.push(this.xyz(j.point)); label = 'Nokta'; }
    else if (k === 'center') {
      title = 'Daire merkezi'; lines.push(this.xyz(j.center));
      lines.push(`Çap: Ø${this.len(j.diameter)}   Yarıçap: R${this.len(j.radius)}`); label = `Merkez Ø${this.num(j.diameter)}`;
    } else if (k === 'edge') {
      if (j.curve === 'line') {
        title = 'Doğrusal kenar'; lines.push(`Uzunluk: ${this.len(j.length)}`);
        lines.push(`ΔX ${this.num(j.dx)}   ΔY ${this.num(j.dy)}   ΔZ ${this.num(j.dz)}`); label = `L ${this.num(j.length)}`;
      } else if (j.curve === 'circle') {
        const arc = j.arc ?? 360;
        title = arc > 359.9 ? 'Dairesel kenar' : 'Yay (dairesel)';
        lines.push(`Çap: Ø${this.len(j.diameter)}`); lines.push(`Yarıçap: R${this.len(j.radius)}`);
        lines.push(arc <= 359.9 ? `Yay açısı: ${this.deg(arc)}   Yay uzunluğu: ${this.len(j.length)}` : `Çevre: ${this.len(j.length)}`);
        lines.push(`Merkez: ${this.xyz(j.center)}`);
        label = arc > 359.9 ? `Ø${this.num(j.diameter)}` : `R${this.num(j.radius)}`;
      } else if (j.curve === 'ellipse') {
        title = 'Elips kenar'; lines.push(`Büyük yarıçap: ${this.len(j.major)}   Küçük: ${this.len(j.minor)}`);
        lines.push(`Uzunluk: ${this.len(j.length)}`); label = `L ${this.num(j.length)}`;
      } else { title = 'Eğri kenar'; lines.push(`Uzunluk: ${this.len(j.length)}`); label = `L ${this.num(j.length)}`; }
    } else if (k === 'face') {
      const s = j.surface;
      if (s === 'plane') {
        title = 'Düz yüzey';
        if (j.normal) lines.push(`Normal: (${this.plain(j.normal[0])}; ${this.plain(j.normal[1])}; ${this.plain(j.normal[2])})`);
        label = 'Düzlem';
      } else if (s === 'cylinder') {
        title = 'Silindirik yüzey'; lines.push(`Çap: Ø${this.len(j.diameter)}   Yarıçap: R${this.len(j.radius)}`);
        if (j.axis) lines.push(`Eksen yönü: (${this.plain(j.axis[0])}; ${this.plain(j.axis[1])}; ${this.plain(j.axis[2])})`);
        label = `Ø${this.num(j.diameter)}`;
      } else if (s === 'cone') {
        title = 'Konik yüzey'; lines.push(`Yarım açı: ${this.deg(j.halfAngle)}   Tepe açısı: ${this.deg(2 * j.halfAngle)}`);
        label = `Koni ${this.deg(2 * j.halfAngle)}`;
      } else if (s === 'sphere') {
        title = 'Küresel yüzey'; lines.push(`Çap: Ø${this.len(j.diameter)}   Yarıçap: R${this.len(j.radius)}`); label = `SØ${this.num(j.diameter)}`;
      } else if (s === 'torus') {
        title = 'Torus yüzey'; lines.push(`Büyük R: ${this.len(j.major)}   Küçük r: ${this.len(j.minor)}`); label = `r${this.num(j.minor)}`;
      } else { title = 'Serbest yüzey'; label = 'Yüzey'; }
      lines.push(`Alan: ${this.area(j.area)}`);
    } else { title = 'Nokta'; lines.push(this.xyz(j.point)); label = 'Nokta'; }
    lines.push(`Parça: ${j.node || ''}`);
    return { title, lines, label };
  },

  pairs(j) {
    const out = [];
    const two = (k) => (j[k] && j[k].length === 2 ? j[k] : null);
    if (j.perp !== undefined && two('perpPts')) out.push(new MPair('perp', '⊥', 'Dik (paralel)', j.perpPts[0], j.perpPts[1], j.perp));
    if (j.cperp !== undefined && two('cperpPts')) out.push(new MPair('cperp', '⊥⊙', 'Merkezden düzleme dik', j.cperpPts[0], j.cperpPts[1], j.cperp));
    if (j.centerDist !== undefined && j.c1 && j.c2) out.push(new MPair('center', '⊙', 'Merkezler', j.c1, j.c2, j.centerDist));
    else if (j.axisDist !== undefined && two('axisPts')) out.push(new MPair('axis', '⫽', 'Eksenler', j.axisPts[0], j.axisPts[1], j.axisDist));
    if (j.min >= 0 && j.p1 && j.p2) out.push(new MPair('min', '↔', 'En kısa', j.p1, j.p2, j.min));
    return out;
  },

  pairLabel(m, leg) { return leg >= 0 && leg <= 2 ? `Δ${'XYZ'[leg]} ${this.len(m.delta(leg))}` : `${m.symbol} ${this.len(m.dist)}`; },

  measure(j) {
    const lines = [];
    const min = j.min ?? -1;
    if (j.perp !== undefined) lines.push(`Dik mesafe: ${this.len(j.perp)}`);
    if (j.cperp !== undefined) lines.push(`Merkezden düzleme dik: ${this.len(j.cperp)}`);
    if (j.centerDist !== undefined) lines.push(`Merkezler arası: ${this.len(j.centerDist)}`);
    if (j.axisDist !== undefined && j.centerDist === undefined) lines.push(`Eksenler arası: ${this.len(j.axisDist)}`);
    if (min >= 0) lines.push(`En kısa mesafe: ${this.len(min)}`);
    if (j.angle !== undefined && !(j.centerDist !== undefined && j.angle < 0.01)) lines.push(`Açı: ${this.deg(j.angle)}`);
    return lines;
  },
};
