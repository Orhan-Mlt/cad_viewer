// Linux test aracı: dosyayı yükler, istatistik ve zamanları yazar, seçim/ölçüm testleri yapar.
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

#include "cadcore/Document.h"

static long rssPeakKb() {
  std::ifstream f("/proc/self/status");
  std::string line;
  while (std::getline(f, line))
    if (line.rfind("VmHWM:", 0) == 0) return std::stol(line.substr(6));
  return -1;
}

static double now() {
  return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

struct Cam {
  double eye[3], target[3];
};

static bool castRay(cad::Document& doc, const double o[3], const double dir[3], int filter, cad::Entity& e) {
  cad::PickParams pp;
  double n = std::sqrt(dir[0] * dir[0] + dir[1] * dir[1] + dir[2] * dir[2]);
  for (int k = 0; k < 3; ++k) {
    pp.origin[k] = o[k];
    pp.dir[k] = dir[k] / n;
  }
  pp.pixelTol = 14;
  pp.perspK = 2 * std::tan(22.5 * M_PI / 180) / 1600.0;  // 45° fov, 1600 px
  pp.filter = filter;
  return doc.pick(pp, e);
}

int main(int argc, char** argv) {
  if (argc < 2) {
    fprintf(stderr, "kullanım: cadcore_cli dosya.step [--tree] [--expect-test]\n");
    return 2;
  }
  bool showTree = false, expectTest = false, expectDxf = false, cacheTest = false, propsAll = false;
  for (int i = 2; i < argc; ++i) {
    if (!strcmp(argv[i], "--cache")) cacheTest = true;
    if (!strcmp(argv[i], "--props")) propsAll = true;
    if (!strcmp(argv[i], "--expect-dxf")) expectDxf = true;
    if (!strcmp(argv[i], "--tree")) showTree = true;
    if (!strcmp(argv[i], "--expect-test")) expectTest = true;
  }
  cad::Document doc;
  double t0 = now();
  bool ok = doc.load(argv[1]);
  double t1 = now();
  if (!ok) {
    printf("HATA: %s\n", doc.error().c_str());
    return 1;
  }
  printf("Yükleme: %.2fs (okuma %.2f, dönüştürme %.2f, mesh %.2f) peakRSS=%ld MB\n", t1 - t0, doc.timeRead,
         doc.timeTransfer, doc.timeMesh, rssPeakKb() / 1024);
  printf("Stats: %s\n", doc.statsJson().c_str());
  if (cacheTest) {
    double c0 = now();
    bool sv = doc.saveCache("/tmp/cadcore_test.cadc");
    double c1 = now();
    FILE* f = fopen("/tmp/cadcore_test.cadc", "rb");
    long sz = 0;
    if (f) { fseek(f, 0, SEEK_END); sz = ftell(f); fclose(f); }
    printf("Önbellek yaz: %s %.2fs %.1f MB\n", sv ? "tamam" : "HATA", c1 - c0, sz / 1048576.0);
    cad::Document d2;
    double c2 = now();
    bool lc = d2.loadCache("/tmp/cadcore_test.cadc");
    double c3 = now();
    printf("Önbellekten oku: %s %.2fs peakRSS=%ld MB\n", lc ? "tamam" : "HATA", c3 - c2, rssPeakKb() / 1024);
    printf("Stats2: %s\n", d2.statsJson().c_str());
    std::string a = doc.treeJson(), b = d2.treeJson();
    printf("Ağaç aynı: %s\n", a == b ? "EVET" : "HAYIR");
    if (!d2.instances().empty()) {
      std::string p1 = doc.instancePropsJson(0), p2 = d2.instancePropsJson(0);
      printf("Özellik aynı: %s\n", p1 == p2 ? "EVET" : "HAYIR");
    }
    if (!lc || a != b) return 3;
  }
  std::string tj = doc.treeJson();
  printf("treeJson boyutu: %zu bayt\n", tj.size());
  int colored = 0;
  for (auto& m : doc.parts()) colored += m.hasColor;
  printf("Renkli parça: %d / %zu\n", colored, doc.parts().size());
  if (showTree) {
    int shown = 0;
    for (auto& n : doc.nodes()) {
      if (shown++ > 40) break;
      printf("%*s- %s%s\n", n.depth * 2, "", n.name.c_str(), n.instance >= 0 ? "" : " [montaj]");
    }
  }
  // Montaj sınır kutusu
  double mn[3] = {1e300, 1e300, 1e300}, mx[3] = {-1e300, -1e300, -1e300};
  for (auto& in : doc.instances()) {
    auto& m = doc.parts()[in.part];
    for (int c = 0; c < 8; ++c) {
      double p[3] = {(c & 1) ? m.bmax[0] : m.bmin[0], (c & 2) ? m.bmax[1] : m.bmin[1], (c & 4) ? m.bmax[2] : m.bmin[2]};
      for (int r = 0; r < 3; ++r) {
        double w = in.m[r] * p[0] + in.m[4 + r] * p[1] + in.m[8 + r] * p[2] + in.m[12 + r];
        mn[r] = std::min(mn[r], w);
        mx[r] = std::max(mx[r], w);
      }
    }
  }
  double ctr[3] = {(mn[0] + mx[0]) / 2, (mn[1] + mx[1]) / 2, (mn[2] + mx[2]) / 2};
  double diag = std::sqrt((mx[0] - mn[0]) * (mx[0] - mn[0]) + (mx[1] - mn[1]) * (mx[1] - mn[1]) + (mx[2] - mn[2]) * (mx[2] - mn[2]));
  printf("Kutu: [%.2f %.2f %.2f] - [%.2f %.2f %.2f] köşegen %.2f\n", mn[0], mn[1], mn[2], mx[0], mx[1], mx[2], diag);

  // İzometrik bakıştan ızgara ışınları
  double eye[3] = {ctr[0] + diag, ctr[1] - diag, ctr[2] + diag};
  int hits = 0, total = 0, kinds[6] = {0};
  double tp0 = now();
  std::vector<cad::Entity> faces;
  for (int gy = -6; gy <= 6; ++gy)
    for (int gx = -6; gx <= 6; ++gx) {
      double tgt[3] = {ctr[0] + gx * diag / 30, ctr[1] + gx * diag / 30, ctr[2] + gy * diag / 30};
      double dir[3] = {tgt[0] - eye[0], tgt[1] - eye[1], tgt[2] - eye[2]};
      cad::Entity e;
      ++total;
      if (castRay(doc, eye, dir, cad::FILTER_AUTO, e)) {
        ++hits;
        kinds[e.type]++;
      }
      cad::Entity f;
      if (castRay(doc, eye, dir, cad::FILTER_FACE, f) && faces.size() < 400) faces.push_back(f);
    }
  double tp1 = now();
  printf("Seçim: %d/%d isabet, ışın başına %.2f ms (köşe %d, kenar %d, yüz %d, merkez %d)\n", hits, total,
         (tp1 - tp0) * 1000 / (2 * total), kinds[1], kinds[2], kinds[3], kinds[4]);

  // Silindir yüzeylerinin çaplarını ve iki yüzey arası ölçümü göster
  int shownCyl = 0;
  for (auto& f : faces) {
    std::string j = doc.infoJson(f);
    if (j.find("\"cylinder\"") != std::string::npos && shownCyl < 3) {
      printf("Silindir: %s\n", j.c_str());
      ++shownCyl;
    }
  }
  if (faces.size() >= 2) {
    double tm0 = now();
    std::string mj = doc.measureJson(faces.front(), faces.back());
    printf("Ölçüm (%.1f ms): %s\n", (now() - tm0) * 1000, mj.c_str());
  }
  if (!doc.instances().empty()) {
    double tq = now();
    printf("Parça özellikleri (%.1f ms): %s\n", (now() - tq) * 1000, doc.instancePropsJson(0).c_str());
  }

  if (propsAll) {
    for (size_t i = 0; i < doc.instances().size() && i < 60; ++i) printf("%s\n", doc.instancePropsJson((int)i).c_str());
    return 0;
  }
  if (expectDxf) {
    int fails = 0;
    auto field = [](const std::string& j, const char* key) {
      std::string k = std::string("\"") + key + "\":";
      size_t p = j.find(k);
      if (p == std::string::npos) return (double)NAN;
      return std::atof(j.c_str() + p + k.size());
    };
    auto expectNear = [&](const char* what, double got, double want, double tol) {
      bool okk = std::fabs(got - want) <= tol;
      printf("  [%s] %s: %.6f (beklenen %.6f)\n", okk ? "OK" : "HATA", what, got, want);
      if (!okk) ++fails;
    };
    auto at = [&](double x, double y, int filter) {
      cad::Entity e;
      double o[3] = {x, y, 100}, d[3] = {0, 0, -1};
      castRay(doc, o, d, filter, e);
      return e;
    };
    auto c20 = at(60, 50, cad::FILTER_EDGE);
    expectNear("Ø20 daire çapı", field(doc.infoJson(c20), "diameter"), 20, 1e-9);
    auto arc = at(150, 65, cad::FILTER_EDGE);
    std::string aj = doc.infoJson(arc);
    expectNear("R15 yay yarıçapı", field(aj, "radius"), 15, 1e-9);
    expectNear("R15 yay açısı", field(aj, "arc"), 180, 1e-6);
    auto rc = at(108, 50, cad::FILTER_EDGE);
    expectNear("döndürülmüş+2x blok daire çapı", field(doc.infoJson(rc), "diameter"), 16, 1e-9);
    auto rl = at(100, 61, cad::FILTER_EDGE);
    expectNear("döndürülmüş blok çizgi uzunluğu", field(doc.infoJson(rl), "length"), 24, 1e-9);
    auto mc = at(26, 80, cad::FILTER_EDGE);
    expectNear("aynalı blok daire çapı", field(doc.infoJson(mc), "diameter"), 8, 1e-9);
    auto bl = at(200, 100, cad::FILTER_EDGE);
    expectNear("bulge yayı yarıçapı", field(doc.infoJson(bl), "radius"), std::sqrt(200.0), 1e-6);
    auto ln = at(100, -20, cad::FILTER_EDGE);
    expectNear("çizgi uzunluğu", field(doc.infoJson(ln), "length"), 200, 1e-9);
    auto cen = at(50.3, 50.2, cad::FILTER_VERTEX);
    printf("  merkez tipi: %d\n", cen.type);
    if (cen.type != cad::ENT_CENTER) { printf("  [HATA] merkez yakalanmadı\n"); ++fails; }
    std::string mj = doc.measureJson(c20, arc);
    printf("  daire-yay: %s\n", mj.c_str());
    expectNear("merkezler arası", field(mj, "centerDist"), 100, 1e-9);
    expectNear("merkez ΔX", field(mj, "cdx"), 100, 1e-9);
    printf("  yazılar: %s\n", doc.textsJson().c_str());
    if (doc.textsJson().find("Ölçü şğıİ") == std::string::npos) { printf("  [HATA] Türkçe yazı\n"); ++fails; }
    printf("%s: %d hata\n", fails ? "BAŞARISIZ" : "BAŞARILI", fails);
    return fails ? 1 : 0;
  }
  if (expectTest) {
    // testdata/blok_delikli.step: 40x30x20 kutu, merkezde Ø10 delik (Z ekseni boyunca)
    int fails = 0;
    auto expectNear = [&](const char* what, double got, double want, double tol) {
      bool okk = std::fabs(got - want) <= tol;
      printf("  [%s] %s: %.6f (beklenen %.6f)\n", okk ? "OK" : "HATA", what, got, want);
      if (!okk) ++fails;
    };
    auto field = [](const std::string& j, const char* key) {
      std::string k = std::string("\"") + key + "\":";
      size_t p = j.find(k);
      if (p == std::string::npos) return (double)NAN;
      return std::atof(j.c_str() + p + k.size());
    };
    cad::Entity top, bottom, hole, side;
    double o1[3] = {5, 5, 100}, d1[3] = {0, 0, -1};
    castRay(doc, o1, d1, cad::FILTER_FACE, top);
    double o2[3] = {5, 5, -100}, d2[3] = {0, 0, 1};
    castRay(doc, o2, d2, cad::FILTER_FACE, bottom);
    double o3[3] = {0, 0, 0}, d3[3] = {1, 0.0001, 0};  // delik içinden yana: delik yüzeyine çarpar
    castRay(doc, o3, d3, cad::FILTER_FACE, hole);
    double o4[3] = {100, 1, 1}, d4[3] = {-1, 0, 0};
    castRay(doc, o4, d4, cad::FILTER_FACE, side);
    std::string mj = doc.measureJson(top, bottom);
    printf("üst-alt: %s\n", mj.c_str());
    expectNear("üst-alt min", field(mj, "min"), 20, 1e-6);
    expectNear("üst-alt dik", field(mj, "perp"), 20, 1e-6);
    expectNear("üst-alt dz", field(mj, "dz"), 20, 1e-6);
    std::string hj = doc.infoJson(hole);
    printf("delik: %s\n", hj.c_str());
    expectNear("delik çapı", field(hj, "diameter"), 10, 1e-6);
    std::string sj = doc.measureJson(side, hole);
    printf("yan-delik: %s\n", sj.c_str());
    expectNear("yan yüz - delik min", field(sj, "min"), 15, 1e-6);
    std::string tj2 = doc.measureJson(top, side);
    expectNear("üst-yan açı", field(tj2, "angle"), 90, 1e-6);
    // köşe seçimi: üst köşe (20,15,10) civarına ışın
    cad::Entity v;
    double o5[3] = {20.2, 15.1, 100}, d5[3] = {0, 0, -1};
    castRay(doc, o5, d5, cad::FILTER_VERTEX, v);
    std::string vj = doc.infoJson(v);
    printf("köşe: %s\n", vj.c_str());
    if (v.type != cad::ENT_VERTEX) { printf("  [HATA] köşe seçilemedi\n"); ++fails; }
    // merkez seçimi: deliğin üst ağzı merkezi (0,0,10)
    cad::Entity c;
    double o6[3] = {0.3, 0.2, 100};
    castRay(doc, o6, d5, cad::FILTER_VERTEX, c);
    printf("merkez: tip=%d %s\n", c.type, doc.infoJson(c).c_str());
    if (c.type != cad::ENT_CENTER) { printf("  [HATA] merkez seçilemedi\n"); ++fails; }
    std::string cv = doc.measureJson(c, v);
    printf("merkez-köşe: %s\n", cv.c_str());
    expectNear("merkez-köşe dx", field(cv, "dx"), 20, 1e-6);
    expectNear("merkez-köşe dy", field(cv, "dy"), 15, 1e-6);
    expectNear("merkez-köşe dz", field(cv, "dz"), 0, 1e-6);
    expectNear("merkez z (üst)", c.p[2], 10, 1e-6);
    expectNear("köşe z (üst)", v.p[2], 10, 1e-6);
    // kenar seçimi: üst ön kenar (y=-15, z=10)
    cad::Entity e;
    double o7[3] = {3, -15.05, 100};
    castRay(doc, o7, d5, cad::FILTER_EDGE, e);
    std::string ej = doc.infoJson(e);
    printf("kenar: %s\n", ej.c_str());
    expectNear("üst ön kenar uzunluğu", field(ej, "length"), 40, 1e-6);
    expectNear("kenar z (üst)", e.p[2], 10, 1e-6);
    std::string pj = doc.instancePropsJson(0);
    printf("özellikler: %s\n", pj.c_str());
    expectNear("hacim", field(pj, "volume"), 40 * 30 * 20 - M_PI * 25 * 20, 0.05);
    printf("%s: %d hata\n", fails ? "BAŞARISIZ" : "BAŞARILI", fails);
    return fails ? 1 : 0;
  }
  return 0;
}
