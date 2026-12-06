// Model önbelleği: işlenmiş ağaç, mesh ve B-rep geometri tek ikili dosyada.
// Büyük STEP dosyalarının ikinci açılışı, dönüştürme aşaması atlandığı için çok hızlıdır.
#include <BinTools.hxx>
#include <Message_ProgressRange.hxx>
#include <TopExp.hxx>

#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>

#include "DocumentImpl.h"

namespace cad {

namespace {

const char kMagic[8] = {'C', 'A', 'D', 'C', 'A', 'C', 'H', '3'};

struct W {
  std::ofstream& o;
  template <typename T>
  void pod(const T& v) { o.write(reinterpret_cast<const char*>(&v), sizeof(T)); }
  void str(const std::string& s) {
    uint32_t n = (uint32_t)s.size();
    pod(n);
    o.write(s.data(), n);
  }
  template <typename T>
  void vec(const std::vector<T>& v) {
    uint64_t n = v.size();
    pod(n);
    if (n) o.write(reinterpret_cast<const char*>(v.data()), (std::streamsize)(n * sizeof(T)));
  }
};

struct R {
  std::ifstream& i;
  bool ok = true;
  template <typename T>
  void pod(T& v) {
    i.read(reinterpret_cast<char*>(&v), sizeof(T));
    if (!i) ok = false;
  }
  void str(std::string& s) {
    uint32_t n = 0;
    pod(n);
    if (!ok || n > (1u << 26)) { ok = false; return; }
    s.resize(n);
    i.read(&s[0], n);
    if (!i) ok = false;
  }
  template <typename T>
  void vec(std::vector<T>& v) {
    uint64_t n = 0;
    pod(n);
    if (!ok || n > (1ull << 34) / sizeof(T)) { ok = false; return; }
    v.resize(n);
    if (n) i.read(reinterpret_cast<char*>(v.data()), (std::streamsize)(n * sizeof(T)));
    if (!i) ok = false;
  }
};

}  // namespace

bool Document::saveCache(const std::string& path) const {
  std::string tmp = path + ".tmp";
  {
    std::ofstream o(tmp, std::ios::binary | std::ios::trunc);
    if (!o) return false;
    W w{o};
    o.write(kMagic, 8);
    uint8_t is2d = d_->is2D ? 1 : 0;
    w.pod(is2d);
    w.pod(d_->docDiag);
    for (double v : d_->fit) w.pod(v);
    w.pod(timeRead);
    w.pod(timeTransfer);
    w.pod(timeMesh);
    // ağaç
    uint32_t nn = (uint32_t)nodes_.size();
    w.pod(nn);
    for (const Node& n : nodes_) {
      w.pod(n.id); w.pod(n.parent); w.pod(n.depth); w.pod(n.instance);
      uint8_t h = n.hiddenInit ? 1 : 0;
      w.pod(h);
      w.str(n.name);
      w.vec(n.children);
    }
    // örnekler
    uint32_t ni = (uint32_t)instances_.size();
    w.pod(ni);
    for (const Instance& in : instances_) {
      w.pod(in.node); w.pod(in.part);
      for (double v : in.m) w.pod(v);
      for (float v : in.color) w.pod(v);
      uint8_t hc = in.hasColor ? 1 : 0;
      w.pod(hc);
    }
    // parçalar
    uint32_t np = (uint32_t)meshes_.size();
    w.pod(np);
    for (uint32_t k = 0; k < np; ++k) {
      const PartMesh& m = meshes_[k];
      const Impl::Part& p = d_->parts[k];
      if (m.renderReleased) return false;  // normaller GPU'ya verilip silinmiş
      w.str(p.name);
      w.vec(m.pos); w.vec(m.nrm); w.vec(m.col); w.vec(m.idx); w.vec(m.triFace);
      w.vec(m.edgePos); w.vec(m.segEdge); w.vec(m.vtxPos); w.vec(m.centers); w.vec(m.centerEdge);
      for (int a = 0; a < 3; ++a) { w.pod(m.bmin[a]); w.pod(m.bmax[a]); }
      uint8_t hc = m.hasColor ? 1 : 0;
      w.pod(hc);
      // B-rep (ölçüm için)
      try {
        BinTools::Write(p.shape, o, Standard_False, Standard_False, BinTools_FormatVersion_CURRENT);
      } catch (const Standard_Failure&) {
        return false;
      }
    }
    // yazılar
    uint32_t nt = (uint32_t)d_->texts.size();
    w.pod(nt);
    for (const auto& t : d_->texts) {
      w.pod(t.x); w.pod(t.y); w.pod(t.h); w.pod(t.rot);
      for (float c : t.col) w.pod(c);
      w.str(t.s);
    }
    o.write(kMagic, 8);  // son işaret: dosya tam yazıldı
    if (!o) return false;
  }
  std::remove(path.c_str());
  return std::rename(tmp.c_str(), path.c_str()) == 0;
}

bool Document::loadCache(const std::string& path) {
  auto t0 = std::chrono::steady_clock::now();
  phase_ = 0;
  progress_ = 0;
  std::ifstream i(path, std::ios::binary);
  if (!i) return false;
  R r{i};
  char mg[8];
  i.read(mg, 8);
  if (!i || memcmp(mg, kMagic, 8) != 0) return false;
  uint8_t is2d = 0;
  r.pod(is2d);
  d_->is2D = is2d != 0;
  r.pod(d_->docDiag);
  for (double& v : d_->fit) r.pod(v);
  double tr = 0, tt = 0, tm = 0;
  r.pod(tr); r.pod(tt); r.pod(tm);
  uint32_t nn = 0;
  r.pod(nn);
  if (!r.ok || nn > 50000000) return false;
  nodes_.resize(nn);
  for (Node& n : nodes_) {
    r.pod(n.id); r.pod(n.parent); r.pod(n.depth); r.pod(n.instance);
    uint8_t h = 0;
    r.pod(h);
    n.hiddenInit = h != 0;
    r.str(n.name);
    r.vec(n.children);
    if (!r.ok) return false;
  }
  uint32_t ni = 0;
  r.pod(ni);
  if (!r.ok || ni > 50000000) return false;
  instances_.resize(ni);
  for (Instance& in : instances_) {
    r.pod(in.node); r.pod(in.part);
    for (double& v : in.m) r.pod(v);
    for (float& v : in.color) r.pod(v);
    uint8_t hc = 0;
    r.pod(hc);
    in.hasColor = hc != 0;
    gp_Trsf t;
    t.SetValues(in.m[0], in.m[4], in.m[8], in.m[12], in.m[1], in.m[5], in.m[9], in.m[13], in.m[2], in.m[6], in.m[10], in.m[14]);
    d_->trsf.push_back(t);
    d_->inv.push_back(t.Inverted());
    if (!r.ok) return false;
  }
  phase_ = 2;
  uint32_t np = 0;
  r.pod(np);
  if (!r.ok || np > 50000000) return false;
  meshes_.assign(np, PartMesh());
  d_->parts.resize(np);
  for (uint32_t k = 0; k < np; ++k) {
    if (cancel_) { error_ = "İptal edildi"; phase_ = -1; return false; }
    PartMesh& m = meshes_[k];
    Impl::Part& p = d_->parts[k];
    r.str(p.name);
    r.vec(m.pos); r.vec(m.nrm); r.vec(m.col); r.vec(m.idx); r.vec(m.triFace);
    r.vec(m.edgePos); r.vec(m.segEdge); r.vec(m.vtxPos); r.vec(m.centers); r.vec(m.centerEdge);
    for (int a = 0; a < 3; ++a) { r.pod(m.bmin[a]); r.pod(m.bmax[a]); }
    uint8_t hc = 0;
    r.pod(hc);
    m.hasColor = hc != 0;
    if (!r.ok) return false;
    try {
      BinTools::Read(p.shape, i);
    } catch (const Standard_Failure&) {
      return false;
    }
    if (!i) return false;
    TopExp::MapShapes(p.shape, TopAbs_FACE, p.faces);
    TopExp::MapShapes(p.shape, TopAbs_EDGE, p.edges);
    TopExp::MapShapes(p.shape, TopAbs_VERTEX, p.verts);
    progress_ = (double)(k + 1) / np;
  }
  uint32_t nt = 0;
  r.pod(nt);
  if (!r.ok || nt > 50000000) return false;
  d_->texts.resize(nt);
  for (auto& t : d_->texts) {
    r.pod(t.x); r.pod(t.y); r.pod(t.h); r.pod(t.rot);
    for (float& c : t.col) r.pod(c);
    r.str(t.s);
  }
  i.read(mg, 8);
  if (!r.ok || !i || memcmp(mg, kMagic, 8) != 0) return false;
  timeRead = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
  timeTransfer = 0;
  timeMesh = 0;
  fromCache = true;
  progress_ = 1;
  phase_ = 3;
  return true;
}

}  // namespace cad
