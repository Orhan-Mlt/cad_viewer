// CAD Görüntüleyici - platformdan bağımsız çekirdek (OCCT tabanlı)
#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace cad {

// Montaj ağacındaki bir düğüm
struct Node {
  int id = 0;
  int parent = -1;
  int depth = 0;
  std::string name;
  std::vector<int> children;
  int instance = -1;  // yaprak ise çizilen örneğin indeksi
  bool hiddenInit = false;  // başlangıçta gizli (ör. kapalı DXF katmanı)
};

// Tekil bir parçanın (prototip) ekran mesh'i - parçanın kendi koordinatlarında
struct PartMesh {
  std::vector<float> pos;        // xyz
  std::vector<float> nrm;        // xyz
  std::vector<uint8_t> col;      // rgba (yüz renkleri)
  std::vector<uint32_t> idx;     // üçgen indeksleri
  std::vector<int32_t> triFace;  // her üçgenin yüz numarası (1..)
  std::vector<float> edgePos;    // kenar çizgileri (GL_LINES), xyz
  std::vector<int32_t> segEdge;  // her segmentin kenar numarası (1..)
  std::vector<float> vtxPos;     // köşe noktaları (1.. -> [i-1])
  std::vector<float> centers;    // dairesel kenar merkezleri: x,y,z
  std::vector<int32_t> centerEdge;
  double bmin[3] = {0, 0, 0}, bmax[3] = {0, 0, 0};
  bool hasColor = false;
  bool renderReleased = false;
};

struct Instance {
  int node = -1;
  int part = -1;
  double m[16];     // sütun-öncelikli 4x4 dünya matrisi
  float color[4];   // geçersiz kılma rengi (hasColor ise)
  bool hasColor = false;
};

enum EntType { ENT_NONE = 0, ENT_VERTEX = 1, ENT_EDGE = 2, ENT_FACE = 3, ENT_CENTER = 4, ENT_POINT = 5 };
enum PickFilter { FILTER_AUTO = 0, FILTER_VERTEX = 1, FILTER_EDGE = 2, FILTER_FACE = 3 };

struct Entity {
  int instance = -1;
  int type = ENT_NONE;
  int index = 0;
  double p[3] = {0, 0, 0};  // seçilen nokta (dünya)
};

struct PickParams {
  double origin[3];
  double dir[3];          // birim vektör
  double pixelTol = 12;   // piksel
  double orthoWpp = 0;    // ortografikte piksel başına dünya birimi (0 ise perspektif)
  double perspK = 0;      // perspektifte piksel başına dünya = perspK * mesafe
  int filter = FILTER_AUTO;
  const uint8_t* pickable = nullptr;  // örnek başına 1/0
  const float* offsets = nullptr;     // patlatılmış görünüm: örnek başına dünya ötelemesi (xyz)
  bool clip = false;
  double clipPlane[4] = {0, 0, 1, 0};  // n.x + d >= 0 tarafı görünür
};

class Document {
 public:
  Document();
  ~Document();

  static void setTempDir(const std::string& dir);  // DWG dönüşümü için geçici klasör
  static void (*progressHook)(int phase, double progress);  // tek iş parçacıklı ortamlar (WebAssembly) için
  static bool hasDwg();

  // Engelleyen çağrı. Arka plan iş parçacığında çağırın.
  bool load(const std::string& path);
  void cancel() { cancel_ = true; }
  double progress() const { return progress_; }
  int phase() const { return phase_; }  // 0 okuma, 1 dönüştürme, 2 mesh, 3 hazır, -1 hata
  const std::string& error() const { return error_; }

  const std::vector<Node>& nodes() const { return nodes_; }
  const std::vector<Instance>& instances() const { return instances_; }
  std::vector<PartMesh>& parts() { return meshes_; }
  std::string partName(int part) const;

  void releaseRenderData(int part);  // normal/renk/kenar dizilerini serbest bırak

  std::string treeJson() const;
  std::string textsJson() const;  // DXF yazıları
  bool is2D() const;
  std::string statsJson() const;

  bool pick(const PickParams& pp, Entity& out) const;
  std::vector<float> entityGeometry(const Entity& e) const;  // dünya koordinatlarında
  std::string infoJson(const Entity& e) const;
  std::string measureJson(const Entity& a, const Entity& b) const;
  std::string instancePropsJson(int instance) const;

  // Önbellek: işlenmiş modeli ikili dosyaya yaz / oradan oku
  bool saveCache(const std::string& path) const;
  bool loadCache(const std::string& path);

  double timeRead = 0, timeTransfer = 0, timeMesh = 0;
  bool fromCache = false;

 private:
  bool buildMeshes();
  bool loadDxf(const std::string& path);
  struct Impl;
  std::unique_ptr<Impl> d_;
  std::vector<Node> nodes_;
  std::vector<Instance> instances_;
  std::vector<PartMesh> meshes_;
  std::atomic<double> progress_{0};
  std::atomic<int> phase_{0};
  std::atomic<bool> cancel_{false};
  std::string error_;
};

}  // namespace cad
