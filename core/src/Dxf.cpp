// DXF (ASCII) okuyucu: varlıkları OCCT kenarlarına çevirir; böylece seçim ve ölçüm
// motoru (uzunluk, çap, mesafe, ΔX/ΔY) DXF çizimlerinde de aynen çalışır.
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeVertex.hxx>
#include <BRep_Builder.hxx>
#include <GeomAPI_Interpolate.hxx>
#include <Geom_BSplineCurve.hxx>
#include <TColgp_HArray1OfPnt.hxx>
#include <Standard_Failure.hxx>
#include <TColStd_Array1OfInteger.hxx>
#include <TColStd_Array1OfReal.hxx>
#include <TColgp_Array1OfPnt.hxx>
#include <TopExp.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Compound.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Vertex.hxx>
#include <gp_Ax2.hxx>
#include <gp_Circ.hxx>
#include <gp_Elips.hxx>

#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <map>
#include <sstream>
#include <unordered_map>

#include "DocumentImpl.h"

namespace cad {

namespace {

const int kCp1254[128] = {8364, 65533, 8218, 402, 8222, 8230, 8224, 8225, 710, 8240, 352, 8249, 338, 65533, 65533, 65533,
                          65533, 8216, 8217, 8220, 8221, 8226, 8211, 8212, 732, 8482, 353, 8250, 339, 65533, 65533, 376,
                          160, 161, 162, 163, 164, 165, 166, 167, 168, 169, 170, 171, 172, 173, 174, 175,
                          176, 177, 178, 179, 180, 181, 182, 183, 184, 185, 186, 187, 188, 189, 190, 191,
                          192, 193, 194, 195, 196, 197, 198, 199, 200, 201, 202, 203, 204, 205, 206, 207,
                          286, 209, 210, 211, 212, 213, 214, 215, 216, 217, 218, 219, 220, 304, 350, 223,
                          224, 225, 226, 227, 228, 229, 230, 231, 232, 233, 234, 235, 236, 237, 238, 239,
                          287, 241, 242, 243, 244, 245, 246, 247, 248, 249, 250, 251, 252, 305, 351, 255};

void appendUtf8(std::string& o, unsigned cp) {
  if (cp < 0x80) o += (char)cp;
  else if (cp < 0x800) { o += (char)(0xC0 | (cp >> 6)); o += (char)(0x80 | (cp & 0x3F)); }
  else if (cp < 0x10000) { o += (char)(0xE0 | (cp >> 12)); o += (char)(0x80 | ((cp >> 6) & 0x3F)); o += (char)(0x80 | (cp & 0x3F)); }
  else { o += (char)(0xF0 | (cp >> 18)); o += (char)(0x80 | ((cp >> 12) & 0x3F)); o += (char)(0x80 | ((cp >> 6) & 0x3F)); o += (char)(0x80 | (cp & 0x3F)); }
}

bool validUtf8(const std::string& s) {
  size_t i = 0;
  while (i < s.size()) {
    unsigned char c = s[i];
    int n = c < 0x80 ? 0 : (c >> 5) == 6 ? 1 : (c >> 4) == 14 ? 2 : (c >> 3) == 30 ? 3 : -1;
    if (n < 0 || i + n >= s.size() + (n == 0 ? 1 : 0)) return n == 0;
    for (int k = 1; k <= n; ++k)
      if (i + k >= s.size() || (s[i + k] & 0xC0) != 0x80) return false;
    i += n + 1;
  }
  return true;
}

std::string toUtf8Text(const std::string& in, bool utf8File) {
  std::string s;
  if (utf8File && validUtf8(in)) s = in;
  else {
    for (unsigned char c : in) {
      if (c < 0x80) s += (char)c;
      else appendUtf8(s, (unsigned)kCp1254[c - 128]);
    }
  }
  // \U+XXXX kaçışları ve %% özel kodları
  std::string o;
  for (size_t i = 0; i < s.size(); ++i) {
    if (s[i] == '\\' && i + 6 < s.size() + 1 && (s[i + 1] == 'U' || s[i + 1] == 'u') && i + 2 < s.size() && s[i + 2] == '+') {
      unsigned cp = (unsigned)strtoul(s.substr(i + 3, 4).c_str(), nullptr, 16);
      appendUtf8(o, cp);
      i += 6;
      continue;
    }
    if (s[i] == '%' && i + 2 < s.size() && s[i + 1] == '%') {
      char c = (char)tolower(s[i + 2]);
      if (c == 'c') { o += "Ø"; i += 2; continue; }
      if (c == 'd') { o += "°"; i += 2; continue; }
      if (c == 'p') { o += "±"; i += 2; continue; }
      if (c == 'u' || c == 'o') { i += 2; continue; }
    }
    o += s[i];
  }
  return o;
}

// MTEXT biçim kodlarını temizle
std::string stripMText(const std::string& in) {
  std::string o;
  for (size_t i = 0; i < in.size(); ++i) {
    char c = in[i];
    if (c == '{' || c == '}') continue;
    if (c == '\\' && i + 1 < in.size()) {
      char n = in[i + 1];
      if (n == 'P' || n == 'n') { o += '\n'; ++i; continue; }
      if (n == '~') { o += ' '; ++i; continue; }
      if (n == '\\' || n == '{' || n == '}') { o += n; ++i; continue; }
      if (n == 'S') {  // yığılmış kesir: \S1^2; -> 1/2
        size_t e = in.find(';', i);
        if (e == std::string::npos) e = in.size();
        std::string fr = in.substr(i + 2, e - i - 2);
        for (char& ch : fr) if (ch == '^' || ch == '#') ch = '/';
        o += fr;
        i = e;
        continue;
      }
      if (strchr("ACFHQTWfcpLlOoKk", n)) {
        if (strchr("LlOoKk", n)) { ++i; continue; }
        size_t e = in.find(';', i);
        i = (e == std::string::npos) ? in.size() : e;
        continue;
      }
    }
    o += c;
  }
  return o;
}

struct Group {
  int code;
  std::string v;
};

struct Ent {
  std::string type;
  std::vector<Group> g;
  std::vector<Ent> sub;  // POLYLINE köşeleri
  std::string str(int code, const std::string& def = "") const {
    for (const auto& x : g) if (x.code == code) return x.v;
    return def;
  }
  double num(int code, double def = 0) const {
    for (const auto& x : g) if (x.code == code) return atof(x.v.c_str());
    return def;
  }
  int inum(int code, int def = 0) const {
    for (const auto& x : g) if (x.code == code) return atoi(x.v.c_str());
    return def;
  }
  bool has(int code) const {
    for (const auto& x : g) if (x.code == code) return true;
    return false;
  }
};

struct Block {
  double bx = 0, by = 0;
  std::vector<Ent> ents;
};

struct Layer {
  int color = 7;
  bool off = false;
};

// 2B afin dönüşüm: x' = a x + b y + c ; y' = d x + e y + f
struct Aff {
  double a = 1, b = 0, c = 0, d = 0, e = 1, f = 0;
  void apply(double x, double y, double& ox, double& oy) const {
    ox = a * x + b * y + c;
    oy = d * x + e * y + f;
  }
  Aff mul(const Aff& o) const {  // this * o
    Aff r;
    r.a = a * o.a + b * o.d; r.b = a * o.b + b * o.e; r.c = a * o.c + b * o.f + c;
    r.d = d * o.a + e * o.d; r.e = d * o.b + e * o.e; r.f = d * o.c + e * o.f + f;
    return r;
  }
  static Aff tr(double x, double y) { Aff r; r.c = x; r.f = y; return r; }
  static Aff rot(double ang) { Aff r; r.a = cos(ang); r.b = -sin(ang); r.d = sin(ang); r.e = cos(ang); return r; }
  static Aff sc(double sx, double sy) { Aff r; r.a = sx; r.e = sy; return r; }
  double det() const { return a * e - b * d; }
  // benzerlik dönüşümü mü (dönme + eşit ölçek, aynalı olabilir)?
  bool similar(double& s, double& theta, bool& mirror) const {
    double s1 = sqrt(a * a + d * d), s2 = sqrt(b * b + e * e);
    if (s1 < 1e-15 || fabs(s1 - s2) > 1e-9 * std::max(s1, s2)) return false;
    double dot = a * b + d * e;
    if (fabs(dot) > 1e-9 * s1 * s2) return false;
    s = s1;
    theta = atan2(d, a);
    mirror = det() < 0;
    return true;
  }
};

void aciColor(int aci, float out[3]) {
  static const float base[10][3] = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}, {0, 1, 1}, {0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0.5f, 0.5f, 0.5f}, {0.75f, 0.75f, 0.75f}};
  aci = std::abs(aci);
  if (aci >= 1 && aci <= 9) { out[0] = base[aci][0]; out[1] = base[aci][1]; out[2] = base[aci][2]; return; }
  if (aci >= 250 && aci <= 255) {
    float v = 0.2f + (aci - 250) * 0.16f;
    out[0] = out[1] = out[2] = v;
    return;
  }
  if (aci < 10 || aci > 249) { out[0] = out[1] = out[2] = 1; return; }
  double h = ((aci / 10) - 1) * 15.0;
  int k = aci % 10;
  double v = k < 2 ? 1.0 : k < 4 ? 0.8 : k < 6 ? 0.6 : k < 8 ? 0.5 : 0.3;
  double sat = (k % 2 == 0) ? 1.0 : 0.5;
  double c = v * sat, x = c * (1 - fabs(fmod(h / 60.0, 2) - 1)), m = v - c;
  double r = 0, g = 0, b = 0;
  if (h < 60) { r = c; g = x; } else if (h < 120) { r = x; g = c; } else if (h < 180) { g = c; b = x; }
  else if (h < 240) { g = x; b = c; } else if (h < 300) { r = x; b = c; } else { r = c; b = x; }
  out[0] = (float)(r + m); out[1] = (float)(g + m); out[2] = (float)(b + m);
}

}  // namespace

bool Document::loadDxf(const std::string& path) {
  auto t0 = std::chrono::steady_clock::now();
  phase_ = 0;
  std::ifstream in(path, std::ios::binary);
  if (!in) { error_ = "Dosya açılamadı."; phase_ = -1; return false; }
  std::string data((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());

  // --- grup kodlarını oku ---
  std::vector<Group> gs;
  gs.reserve(data.size() / 12);
  {
    size_t pos = 0;
    auto nextLine = [&](std::string& out) -> bool {
      if (pos >= data.size()) return false;
      size_t e = data.find('\n', pos);
      if (e == std::string::npos) e = data.size();
      size_t end = e;
      if (end > pos && data[end - 1] == '\r') --end;
      out.assign(data, pos, end - pos);
      pos = e + 1;
      return true;
    };
    std::string a, b;
    while (nextLine(a) && nextLine(b)) {
      size_t s = a.find_first_not_of(" \t");
      if (s == std::string::npos) continue;
      Group g;
      g.code = atoi(a.c_str() + s);
      // değerin başındaki boşlukları sadece sayısal kodlarda kırp
      if (g.code < 1 || g.code > 9) {
        size_t vs = b.find_first_not_of(" \t");
        g.v = vs == std::string::npos ? std::string() : b.substr(vs);
      } else {
        g.v = b;
      }
      gs.push_back(std::move(g));
    }
  }
  data.clear();
  data.shrink_to_fit();
  if (cancel_) { error_ = "İptal edildi"; phase_ = -1; return false; }

  // --- bölümler ---
  std::map<std::string, Layer> layers;
  std::unordered_map<std::string, Block> blocks;
  std::vector<Ent> entities;
  double unitScale = 1.0;  // mm'ye
  bool utf8 = false;
  std::string acadver;

  auto readEntities = [&](size_t& i, std::vector<Ent>& out, const char* endTag) {
    // i: bir "0" grubunda olmalı
    while (i < gs.size()) {
      if (gs[i].code != 0) { ++i; continue; }
      const std::string& t = gs[i].v;
      if (t == endTag || t == "ENDSEC") return;
      Ent e;
      e.type = t;
      ++i;
      while (i < gs.size() && gs[i].code != 0) e.g.push_back(gs[i++]);
      if (e.type == "POLYLINE") {
        while (i < gs.size() && gs[i].code == 0 && gs[i].v == "VERTEX") {
          Ent v;
          v.type = "VERTEX";
          ++i;
          while (i < gs.size() && gs[i].code != 0) v.g.push_back(gs[i++]);
          e.sub.push_back(std::move(v));
        }
        if (i < gs.size() && gs[i].code == 0 && gs[i].v == "SEQEND") {
          ++i;
          while (i < gs.size() && gs[i].code != 0) ++i;
        }
      }
      out.push_back(std::move(e));
    }
  };

  for (size_t i = 0; i < gs.size(); ++i) {
    if (!(gs[i].code == 0 && gs[i].v == "SECTION")) continue;
    if (i + 1 >= gs.size() || gs[i + 1].code != 2) continue;
    std::string sec = gs[i + 1].v;
    i += 2;
    if (sec == "HEADER") {
      for (; i < gs.size() && !(gs[i].code == 0 && gs[i].v == "ENDSEC"); ++i) {
        if (gs[i].code != 9 || i + 1 >= gs.size()) continue;
        if (gs[i].v == "$INSUNITS") {
          int u = atoi(gs[i + 1].v.c_str());
          unitScale = u == 1 ? 25.4 : u == 2 ? 304.8 : u == 5 ? 10.0 : u == 6 ? 1000.0 : 1.0;
        } else if (gs[i].v == "$DWGCODEPAGE") {
          // ANSI_1254 dışındakiler için de 1254 varsayıyoruz (Türkçe)
        } else if (gs[i].v == "$ACADVER") {
          acadver = gs[i + 1].v;
        }
      }
    } else if (sec == "TABLES") {
      for (; i < gs.size() && !(gs[i].code == 0 && gs[i].v == "ENDSEC"); ++i) {
        if (gs[i].code == 0 && gs[i].v == "LAYER") {
          std::string name;
          int color = 7, flags = 0;
          size_t j = i + 1;
          for (; j < gs.size() && gs[j].code != 0; ++j) {
            if (gs[j].code == 2) name = gs[j].v;
            else if (gs[j].code == 62) color = atoi(gs[j].v.c_str());
            else if (gs[j].code == 70) flags = atoi(gs[j].v.c_str());
          }
          if (!name.empty()) {
            Layer L;
            L.color = std::abs(color);
            L.off = color < 0 || (flags & 1);
            layers[name] = L;
          }
          i = j - 1;
        }
      }
    } else if (sec == "BLOCKS") {
      while (i < gs.size() && !(gs[i].code == 0 && gs[i].v == "ENDSEC")) {
        if (gs[i].code == 0 && gs[i].v == "BLOCK") {
          Block b;
          std::string name;
          ++i;
          while (i < gs.size() && gs[i].code != 0) {
            if (gs[i].code == 2) name = gs[i].v;
            else if (gs[i].code == 10) b.bx = atof(gs[i].v.c_str());
            else if (gs[i].code == 20) b.by = atof(gs[i].v.c_str());
            ++i;
          }
          readEntities(i, b.ents, "ENDBLK");
          if (i < gs.size() && gs[i].v == "ENDBLK") {
            ++i;
            while (i < gs.size() && gs[i].code != 0) ++i;
          }
          blocks[name] = std::move(b);
        } else {
          ++i;
        }
      }
    } else if (sec == "ENTITIES") {
      readEntities(i, entities, "ENDSEC");
    }
  }
  gs.clear();
  gs.shrink_to_fit();
  utf8 = acadver >= "AC1021";
  timeRead = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
  phase_ = 1;

  // --- geometri üretimi ---
  struct Bucket {
    TopoDS_Compound comp;
    int count = 0;
  };
  std::map<std::pair<std::string, int>, Bucket> buckets;  // (katman, renk)
  BRep_Builder bb;
  size_t edgeCount = 0;
  const double US = unitScale;

  auto addShape = [&](const std::string& layer, int aci, const TopoDS_Shape& s) {
    if (s.IsNull()) return;
    auto& B = buckets[{layer, aci}];
    if (B.count == 0) bb.MakeCompound(B.comp);
    bb.Add(B.comp, s);
    ++B.count;
    ++edgeCount;
  };
  auto P = [&](const Aff& T, double x, double y) {
    double ox, oy;
    T.apply(x, y, ox, oy);
    return gp_Pnt(ox * US, oy * US, 0);
  };
  auto addLine = [&](const std::string& L, int c, const gp_Pnt& a, const gp_Pnt& b) {
    if (a.Distance(b) < 1e-9) return;
    try { addShape(L, c, BRepBuilderAPI_MakeEdge(a, b).Edge()); } catch (const Standard_Failure&) {}
  };
  // yay: yerel merkez, yarıçap, başlangıç/bitiş (radyan, saat yönü tersine)
  auto addArc = [&](const std::string& L, int c, const Aff& T, double cx, double cy, double r, double a1, double a2, bool full) {
    if (r <= 0) return;
    double s, th;
    bool mir;
    if (T.similar(s, th, mir)) {
      gp_Pnt C = P(T, cx, cy);
      double R = r * s * US;
      double b1, b2;
      if (!mir) { b1 = a1 + th; b2 = a2 + th; }
      else { b1 = th - a2; b2 = th - a1; }
      gp_Circ circ(gp_Ax2(C, gp_Dir(0, 0, 1)), R);
      try {
        if (full) addShape(L, c, BRepBuilderAPI_MakeEdge(circ).Edge());
        else {
          while (b2 <= b1) b2 += 2 * M_PI;
          addShape(L, c, BRepBuilderAPI_MakeEdge(circ, b1, b2).Edge());
        }
      } catch (const Standard_Failure&) {}
      return;
    }
    // genel afin: çokgen yaklaşımı
    if (full) a2 = a1 + 2 * M_PI;
    while (a2 <= a1) a2 += 2 * M_PI;
    int n = std::max(8, (int)((a2 - a1) / (M_PI / 36)));
    gp_Pnt prev = P(T, cx + r * cos(a1), cy + r * sin(a1));
    for (int k = 1; k <= n; ++k) {
      double a = a1 + (a2 - a1) * k / n;
      gp_Pnt p = P(T, cx + r * cos(a), cy + r * sin(a));
      addLine(L, c, prev, p);
      prev = p;
    }
  };
  // çoklu çizgi segmenti (bulge = tan(açı/4))
  auto addSeg = [&](const std::string& L, int c, const Aff& T, double x1, double y1, double x2, double y2, double bulge) {
    if (fabs(bulge) < 1e-12) { addLine(L, c, P(T, x1, y1), P(T, x2, y2)); return; }
    double ang = 4 * atan(bulge);
    double dx = x2 - x1, dy = y2 - y1, chord = sqrt(dx * dx + dy * dy);
    if (chord < 1e-12) return;
    double r = chord / (2 * sin(fabs(ang) / 2));
    double mx = (x1 + x2) / 2, my = (y1 + y2) / 2;
    double h = sqrt(std::max(0.0, r * r - chord * chord / 4));
    // merkez: kirişe dik, bulge işaretine göre
    double nx = -dy / chord, ny = dx / chord;
    double sgn = ((bulge > 0) == (fabs(ang) < M_PI)) ? 1 : -1;
    double cx = mx + nx * h * sgn, cy = my + ny * h * sgn;
    double s1 = atan2(y1 - cy, x1 - cx), s2 = atan2(y2 - cy, x2 - cx);
    if (bulge > 0) addArc(L, c, T, cx, cy, r, s1, s2, false);
    else addArc(L, c, T, cx, cy, r, s2, s1, false);
  };

  std::function<void(const std::vector<Ent>&, const Aff&, int, const std::string&, int)> emit;
  emit = [&](const std::vector<Ent>& ents, const Aff& T, int depth, const std::string& inhLayer, int inhColor) {
    for (const Ent& e : ents) {
      if (cancel_) return;
      if (e.inum(67) == 1) continue;  // kağıt alanı
      std::string L = e.str(8, "0");
      if (L == "0" && !inhLayer.empty()) L = inhLayer;
      auto li = layers.find(L);
      int layerColor = li != layers.end() ? li->second.color : 7;
      int c = e.inum(62, 256);
      if (c == 0) c = inhColor > 0 ? inhColor : layerColor;
      else if (c == 256 || c < 0) c = layerColor;
      const std::string& t = e.type;
      try {
        if (t == "LINE") {
          addLine(L, c, P(T, e.num(10), e.num(20)), P(T, e.num(11), e.num(21)));
        } else if (t == "CIRCLE") {
          addArc(L, c, T, e.num(10), e.num(20), e.num(40), 0, 2 * M_PI, true);
        } else if (t == "ARC") {
          addArc(L, c, T, e.num(10), e.num(20), e.num(40), e.num(50) * M_PI / 180, e.num(51) * M_PI / 180, false);
        } else if (t == "LWPOLYLINE") {
          std::vector<double> xs, ys, bs;
          for (const auto& g : e.g) {
            if (g.code == 10) { xs.push_back(atof(g.v.c_str())); ys.push_back(0); bs.push_back(0); }
            else if (g.code == 20 && !ys.empty()) ys.back() = atof(g.v.c_str());
            else if (g.code == 42 && !bs.empty()) bs.back() = atof(g.v.c_str());
          }
          bool closed = (e.inum(70) & 1) != 0;
          size_t n = xs.size();
          for (size_t k = 0; k + 1 < n; ++k) addSeg(L, c, T, xs[k], ys[k], xs[k + 1], ys[k + 1], bs[k]);
          if (closed && n > 2) addSeg(L, c, T, xs[n - 1], ys[n - 1], xs[0], ys[0], bs[n - 1]);
        } else if (t == "POLYLINE") {
          int flags = e.inum(70);
          if (flags & (16 | 64)) continue;  // çokgen ağları
          std::vector<double> xs, ys, bs;
          for (const auto& v : e.sub) {
            if (v.inum(70) & 16) continue;  // spline kontrol noktası
            xs.push_back(v.num(10)); ys.push_back(v.num(20)); bs.push_back(v.num(42));
          }
          size_t n = xs.size();
          for (size_t k = 0; k + 1 < n; ++k) addSeg(L, c, T, xs[k], ys[k], xs[k + 1], ys[k + 1], bs[k]);
          if ((flags & 1) && n > 2) addSeg(L, c, T, xs[n - 1], ys[n - 1], xs[0], ys[0], bs[n - 1]);
        } else if (t == "ELLIPSE") {
          double cx = e.num(10), cy = e.num(20), mx = e.num(11), my = e.num(21), ratio = e.num(40, 1);
          double p1 = e.num(41, 0), p2 = e.num(42, 2 * M_PI);
          double R = sqrt(mx * mx + my * my);
          if (R < 1e-12) continue;
          double ax = atan2(my, mx);
          // yerel koordinatta noktalar üret (genel afin için güvenli)
          while (p2 <= p1) p2 += 2 * M_PI;
          int n = std::max(16, (int)((p2 - p1) / (M_PI / 48)));
          gp_Pnt prev;
          for (int k = 0; k <= n; ++k) {
            double p = p1 + (p2 - p1) * k / n;
            double lx = R * cos(p), ly = R * ratio * sin(p);
            double x = cx + lx * cos(ax) - ly * sin(ax), y = cy + lx * sin(ax) + ly * cos(ax);
            gp_Pnt q = P(T, x, y);
            if (k) addLine(L, c, prev, q);
            prev = q;
          }
        } else if (t == "SPLINE") {
          int deg = e.inum(71, 3);
          std::vector<double> knots, w;
          std::vector<std::pair<double, double>> cps, fps;
          for (const auto& g : e.g) {
            if (g.code == 40) knots.push_back(atof(g.v.c_str()));
            else if (g.code == 41) w.push_back(atof(g.v.c_str()));
            else if (g.code == 10) cps.push_back({atof(g.v.c_str()), 0});
            else if (g.code == 20 && !cps.empty()) cps.back().second = atof(g.v.c_str());
            else if (g.code == 11) fps.push_back({atof(g.v.c_str()), 0});
            else if (g.code == 21 && !fps.empty()) fps.back().second = atof(g.v.c_str());
          }
          bool done = false;
          if (cps.size() >= 2 && knots.size() == cps.size() + deg + 1) {
            std::vector<double> uk;
            std::vector<int> mult;
            for (double k : knots) {
              if (!uk.empty() && fabs(k - uk.back()) < 1e-10) ++mult.back();
              else { uk.push_back(k); mult.push_back(1); }
            }
            TColgp_Array1OfPnt poles(1, (int)cps.size());
            for (size_t k = 0; k < cps.size(); ++k) poles.SetValue((int)k + 1, P(T, cps[k].first, cps[k].second));
            TColStd_Array1OfReal K(1, (int)uk.size());
            TColStd_Array1OfInteger M(1, (int)uk.size());
            for (size_t k = 0; k < uk.size(); ++k) { K.SetValue((int)k + 1, uk[k]); M.SetValue((int)k + 1, mult[k]); }
            try {
              Handle(Geom_BSplineCurve) bs;
              if (w.size() == cps.size()) {
                TColStd_Array1OfReal W(1, (int)w.size());
                for (size_t k = 0; k < w.size(); ++k) W.SetValue((int)k + 1, w[k] > 0 ? w[k] : 1.0);
                bs = new Geom_BSplineCurve(poles, W, K, M, deg);
              } else {
                bs = new Geom_BSplineCurve(poles, K, M, deg);
              }
              addShape(L, c, BRepBuilderAPI_MakeEdge(bs).Edge());
              done = true;
            } catch (const Standard_Failure&) {}
          }
          if (!done && fps.size() >= 2) {
            try {
              Handle(TColgp_HArray1OfPnt) hp = new TColgp_HArray1OfPnt(1, (int)fps.size());
              for (size_t k = 0; k < fps.size(); ++k) hp->SetValue((int)k + 1, P(T, fps[k].first, fps[k].second));
              GeomAPI_Interpolate ip(hp, Standard_False, 1e-9);
              ip.Perform();
              if (ip.IsDone()) {
                addShape(L, c, BRepBuilderAPI_MakeEdge(ip.Curve()).Edge());
                done = true;
              }
            } catch (const Standard_Failure&) {}
          }
          if (!done) {
            const auto& pts = fps.size() >= 2 ? fps : cps;
            for (size_t k = 1; k < pts.size(); ++k)
              addLine(L, c, P(T, pts[k - 1].first, pts[k - 1].second), P(T, pts[k].first, pts[k].second));
          }
        } else if (t == "POINT") {
          addShape(L, c, BRepBuilderAPI_MakeVertex(P(T, e.num(10), e.num(20))).Vertex());
        } else if (t == "TEXT" || t == "MTEXT" || t == "ATTRIB") {
          std::string s;
          if (t == "MTEXT") {
            for (const auto& g : e.g) if (g.code == 3) s += g.v;
            s += e.str(1);
            s = stripMText(s);
          } else {
            s = e.str(1);
          }
          s = toUtf8Text(s, utf8);
          if (s.empty()) continue;
          double x = e.num(10), y = e.num(20), h = e.num(40, 2.5);
          double rot = e.num(50) * M_PI / 180;
          if (t == "MTEXT" && e.has(11)) rot = atan2(e.num(21), e.num(11));
          if (t != "MTEXT" && (e.inum(72) || e.inum(73)) && e.has(11)) { x = e.num(11); y = e.num(21); }
          double ox, oy;
          T.apply(x, y, ox, oy);
          double sc = sqrt(fabs(T.det()));
          Impl::Text tx;
          tx.x = ox * US; tx.y = oy * US; tx.h = h * sc * US; tx.rot = rot + atan2(T.d, T.a);
          if (t == "MTEXT") {
            int att = e.inum(71, 1);
            if (att <= 3) tx.y -= 0;  // üst hizalı: çizim tarafı yönetir
          }
          float col[3];
          aciColor(c == 7 ? 7 : c, col);
          tx.col[0] = col[0]; tx.col[1] = col[1]; tx.col[2] = col[2]; tx.col[3] = 1;
          tx.s = s;
          d_->texts.push_back(std::move(tx));
        } else if ((t == "INSERT" || t == "DIMENSION") && depth < 10) {
          auto bi = blocks.find(e.str(2));
          if (bi == blocks.end()) continue;
          const Block& B = bi->second;
          if (t == "DIMENSION") {
            emit(B.ents, T, depth + 1, L, c);
            continue;
          }
          double ix = e.num(10), iy = e.num(20), sx = e.num(41, 1), sy = e.num(42, 1), r = e.num(50) * M_PI / 180;
          int cols = std::max(1, e.inum(70, 1)), rows = std::max(1, e.inum(71, 1));
          double cs = e.num(44), rs = e.num(45);
          if (cols * rows > 10000) { cols = std::min(cols, 100); rows = std::min(rows, 100); }
          for (int ci = 0; ci < cols; ++ci)
            for (int ri = 0; ri < rows; ++ri) {
              Aff M = T.mul(Aff::tr(ix, iy)).mul(Aff::rot(r)).mul(Aff::tr(ci * cs, ri * rs)).mul(Aff::sc(sx, sy)).mul(Aff::tr(-B.bx, -B.by));
              emit(B.ents, M, depth + 1, L, c);
            }
        }
      } catch (const Standard_Failure&) {
      }
    }
  };
  emit(entities, Aff(), 0, std::string(), 7);
  entities.clear();
  if (cancel_) { error_ = "İptal edildi"; phase_ = -1; return false; }
  if (buckets.empty() && d_->texts.empty()) {
    error_ = "DXF dosyasında desteklenen geometri bulunamadı.";
    phase_ = -1;
    return false;
  }

  // --- ağaç: Çizim > katman > (renk) ---
  d_->is2D = true;
  Node root;
  root.id = 0;
  root.name = "Çizim";
  nodes_.push_back(root);
  std::map<std::string, int> layerNode;
  std::map<std::string, int> layerBucketCount;
  for (auto& kv : buckets) layerBucketCount[kv.first.first]++;
  for (auto& kv : buckets) {
    const std::string& L = kv.first.first;
    int aci = kv.first.second;
    int parent = 0;
    bool single = layerBucketCount[L] == 1;
    if (!single) {
      auto it = layerNode.find(L);
      if (it == layerNode.end()) {
        Node ln;
        ln.id = (int)nodes_.size();
        ln.parent = 0;
        ln.depth = 1;
        ln.name = L;
        nodes_.push_back(ln);
        nodes_[0].children.push_back(ln.id);
        layerNode[L] = ln.id;
        parent = ln.id;
      } else {
        parent = it->second;
      }
    }
    Node n;
    n.id = (int)nodes_.size();
    n.parent = parent;
    n.depth = single ? 1 : 2;
    n.name = single ? L : (L + " · renk " + std::to_string(aci));
    auto li = layers.find(L);
    n.hiddenInit = li != layers.end() && li->second.off;
    nodes_.push_back(n);
    nodes_[parent].children.push_back(n.id);

    Impl::Part p;
    p.shape = kv.second.comp;
    p.name = n.name;
    float col[3];
    aciColor(aci, col);
    p.hasColor = true;
    p.color = Quantity_ColorRGBA(col[0], col[1], col[2], 1.f);
    TopExp::MapShapes(p.shape, TopAbs_FACE, p.faces);
    TopExp::MapShapes(p.shape, TopAbs_EDGE, p.edges);
    TopExp::MapShapes(p.shape, TopAbs_VERTEX, p.verts);
    int partIdx = (int)d_->parts.size();
    d_->parts.push_back(std::move(p));

    Instance inst;
    inst.node = n.id;
    inst.part = partIdx;
    gp_Trsf I;
    for (int k = 0; k < 16; ++k) inst.m[k] = (k % 5 == 0) ? 1 : 0;
    inst.hasColor = true;
    inst.color[0] = col[0]; inst.color[1] = col[1]; inst.color[2] = col[2]; inst.color[3] = 1;
    nodes_[n.id].instance = (int)instances_.size();
    instances_.push_back(inst);
    d_->trsf.push_back(I);
    d_->inv.push_back(I);
  }
  // yazıların konumları için yazı-only katman olsa bile sınır kutusu gerekir
  timeTransfer = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count() - timeRead;
  if (instances_.empty()) {
    // sadece yazı var: tek noktalık bir örnek ekle
    error_ = "DXF dosyasında çizilecek geometri yok.";
    phase_ = -1;
    return false;
  }
  return buildMeshes();
}

}  // namespace cad
