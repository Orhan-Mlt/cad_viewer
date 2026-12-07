// WebAssembly dışa aktarımları: Android JNI köprüsünün aynısı, düz C arayüzü.
#include <emscripten.h>

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "cadcore/Document.h"

using cad::Document;

static char* dupStr(const std::string& s) {
  char* p = (char*)malloc(s.size() + 1);
  memcpy(p, s.data(), s.size());
  p[s.size()] = 0;
  return p;
}

static cad::Entity ent(const double* v) {
  cad::Entity e;
  e.instance = (int)v[0];
  e.type = (int)v[1];
  e.index = (int)v[2];
  e.p[0] = v[3];
  e.p[1] = v[4];
  e.p[2] = v[5];
  return e;
}

static void hook(int phase, double p) {
  // Yükleme sırasında ana sayfaya ilerleme bildir (worker'da çalışır)
  EM_ASM({ if (typeof postMessage === 'function') postMessage({ type: 'progress', phase: $0, value: $1 }); }, phase, p);
}

extern "C" {

EMSCRIPTEN_KEEPALIVE Document* cc_create() {
  Document::progressHook = hook;
  return new Document();
}
EMSCRIPTEN_KEEPALIVE void cc_destroy(Document* d) { delete d; }
EMSCRIPTEN_KEEPALIVE void cc_set_temp(const char* p) { Document::setTempDir(p); }
EMSCRIPTEN_KEEPALIVE int cc_has_dwg() { return Document::hasDwg() ? 1 : 0; }
EMSCRIPTEN_KEEPALIVE int cc_load(Document* d, const char* path) { return d->load(path) ? 1 : 0; }
EMSCRIPTEN_KEEPALIVE int cc_save_cache(Document* d, const char* path) { return d->saveCache(path) ? 1 : 0; }
EMSCRIPTEN_KEEPALIVE int cc_load_cache(Document* d, const char* path) { return d->loadCache(path) ? 1 : 0; }
EMSCRIPTEN_KEEPALIVE char* cc_error(Document* d) { return dupStr(d->error()); }
EMSCRIPTEN_KEEPALIVE char* cc_tree(Document* d) { return dupStr(d->treeJson()); }
EMSCRIPTEN_KEEPALIVE char* cc_stats(Document* d) { return dupStr(d->statsJson()); }
EMSCRIPTEN_KEEPALIVE char* cc_texts(Document* d) { return dupStr(d->textsJson()); }

// which: 0 konum, 1 normal, 2 renk, 3 indeks, 4 kenar ; outBytes'a bayt sayısı yazılır
EMSCRIPTEN_KEEPALIVE void* cc_part_buf(Document* d, int part, int which, int* outBytes) {
  auto& parts = d->parts();
  *outBytes = 0;
  if (part < 0 || part >= (int)parts.size()) return nullptr;
  cad::PartMesh& m = parts[part];
  switch (which) {
    case 0: *outBytes = (int)(m.pos.size() * 4); return m.pos.data();
    case 1: *outBytes = (int)(m.nrm.size() * 4); return m.nrm.data();
    case 2: *outBytes = (int)m.col.size(); return m.col.data();
    case 3: *outBytes = (int)(m.idx.size() * 4); return m.idx.data();
    case 4: *outBytes = (int)(m.edgePos.size() * 4); return m.edgePos.data();
  }
  return nullptr;
}

// ray[6], params[4] (pikselTol, orthoWpp, perspK, filtre), mask[n] (0/1, null olabilir),
// clip[4] (null olabilir), offsets[3n] (null olabilir), out[6]
EMSCRIPTEN_KEEPALIVE int cc_pick(Document* d, const double* ray, const double* params, const uint8_t* mask, const double* clip,
                                 const float* offsets, double* out) {
  cad::PickParams pp;
  for (int k = 0; k < 3; ++k) {
    pp.origin[k] = ray[k];
    pp.dir[k] = ray[3 + k];
  }
  pp.pixelTol = params[0];
  pp.orthoWpp = params[1];
  pp.perspK = params[2];
  pp.filter = (int)params[3];
  pp.pickable = mask;
  pp.offsets = offsets;
  if (clip) {
    pp.clip = true;
    for (int k = 0; k < 4; ++k) pp.clipPlane[k] = clip[k];
  }
  cad::Entity e;
  if (!d->pick(pp, e)) return 0;
  out[0] = e.instance; out[1] = e.type; out[2] = e.index;
  out[3] = e.p[0]; out[4] = e.p[1]; out[5] = e.p[2];
  return 1;
}

// Varlık geometrisi: malloc'lanmış float dizisi, *count = float sayısı
EMSCRIPTEN_KEEPALIVE float* cc_geom(Document* d, const double* e6, int* count) {
  std::vector<float> g = d->entityGeometry(ent(e6));
  *count = (int)g.size();
  float* p = (float*)malloc(std::max<size_t>(1, g.size()) * 4);
  if (!g.empty()) memcpy(p, g.data(), g.size() * 4);
  return p;
}
EMSCRIPTEN_KEEPALIVE char* cc_info(Document* d, const double* e6) { return dupStr(d->infoJson(ent(e6))); }
EMSCRIPTEN_KEEPALIVE char* cc_measure(Document* d, const double* a6, const double* b6) {
  return dupStr(d->measureJson(ent(a6), ent(b6)));
}
EMSCRIPTEN_KEEPALIVE char* cc_props(Document* d, int inst) { return dupStr(d->instancePropsJson(inst)); }

}  // extern "C"
