// CAD Görüntüleyici - çekirdek uygulaması
#include "cadcore/Document.h"

#include <BRepAdaptor_Curve.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeVertex.hxx>
#include <BRepExtrema_DistShapeShape.hxx>
#include <BRepGProp.hxx>
#include <BRepLib_ToolTriangulatedShape.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRepTools.hxx>
#include <BRep_Tool.hxx>
#include <Bnd_Box.hxx>
#include <GCPnts_AbscissaPoint.hxx>
#include <GCPnts_TangentialDeflection.hxx>
#include <GProp_GProps.hxx>
#include <Interface_Static.hxx>
#include <Message.hxx>
#include <Message_Messenger.hxx>
#include <Message_ProgressIndicator.hxx>
#include <Message_ProgressScope.hxx>
#include <NCollection_DataMap.hxx>
#include <OSD_Parallel.hxx>
#include <Poly_Polygon3D.hxx>
#include <Poly_PolygonOnTriangulation.hxx>
#include <Poly_Triangulation.hxx>
#include <Precision.hxx>
#include <Quantity_ColorRGBA.hxx>
#include <STEPCAFControl_Reader.hxx>
#include <TCollection_AsciiString.hxx>
#include <TCollection_ExtendedString.hxx>
#include <TDF_Label.hxx>
#include <TDF_LabelSequence.hxx>
#include <TDF_Tool.hxx>
#include <TDataStd_Name.hxx>
#include <TDocStd_Document.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedDataMapOfShapeListOfShape.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ShapeMapHasher.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Shape.hxx>
#include <UnitsMethods_LengthUnit.hxx>
#include <XCAFApp_Application.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <XCAFPrs.hxx>
#include <XCAFPrs_IndexedDataMapOfShapeStyle.hxx>
#include <XCAFPrs_Style.hxx>
#include <gp_Circ.hxx>
#include <gp_Cone.hxx>
#include <gp_Elips.hxx>
#include <gp_Sphere.hxx>
#include <gp_Torus.hxx>
#include <gp_Cylinder.hxx>
#include <gp_Lin.hxx>
#include <gp_Pln.hxx>
#include <gp_Trsf.hxx>

#include <algorithm>
#include <fstream>
#include <functional>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <map>
#include <mutex>
#include <sstream>
#include <thread>

namespace cad {

namespace {

double nowSec() {
  using namespace std::chrono;
  return duration<double>(steady_clock::now().time_since_epoch()).count();
}

std::string toUtf8(const TCollection_ExtendedString& s) {
  TCollection_AsciiString a(s);  // UTF-8'e dönüştürür
  return std::string(a.ToCString());
}

std::string labelName(const TDF_Label& lab) {
  Handle(TDataStd_Name) n;
  if (lab.FindAttribute(TDataStd_Name::GetID(), n)) return toUtf8(n->Get());
  return std::string();
}

std::string jsonEsc(const std::string& s) {
  std::string o;
  o.reserve(s.size() + 2);
  for (unsigned char c : s) {
    switch (c) {
      case '"': o += "\\\""; break;
      case '\\': o += "\\\\"; break;
      case '\n': o += "\\n"; break;
      case '\r': o += "\\r"; break;
      case '\t': o += "\\t"; break;
      default:
        if (c < 0x20) {
          char b[8];
          snprintf(b, sizeof b, "\\u%04x", c);
          o += b;
        } else {
          o += (char)c;
        }
    }
  }
  return o;
}

std::string num(double v) {
  if (!std::isfinite(v)) return "0";
  char b[64];
  snprintf(b, sizeof b, "%.10g", v);
  return b;
}
std::string vec3(const gp_XYZ& p) { return "[" + num(p.X()) + "," + num(p.Y()) + "," + num(p.Z()) + "]"; }

class ProgressBridge : public Message_ProgressIndicator {
 public:
  ProgressBridge(std::atomic<double>& out, std::atomic<bool>& cancel, double a, double b)
      : out_(out), cancel_(cancel), a_(a), b_(b) {}
  Standard_Boolean UserBreak() override { return cancel_.load(); }
  void Show(const Message_ProgressScope&, const Standard_Boolean) override {
    out_ = a_ + (b_ - a_) * GetPosition();
    if (Document::progressHook) Document::progressHook(1, out_);
  }

 private:
  std::atomic<double>& out_;
  std::atomic<bool>& cancel_;
  double a_, b_;
};

void trsfToMat(const gp_Trsf& t, double m[16]) {
  for (int c = 0; c < 3; ++c)
    for (int r = 0; r < 3; ++r) m[c * 4 + r] = t.Value(r + 1, c + 1);
  m[12] = t.Value(1, 4);
  m[13] = t.Value(2, 4);
  m[14] = t.Value(3, 4);
  m[3] = m[7] = m[11] = 0;
  m[15] = 1;
}

// Işın - üçgen (Möller-Trumbore)
inline bool rayTri(const double o[3], const double d[3], const float* a, const float* b, const float* c, double& t) {
  double e1[3] = {b[0] - a[0], b[1] - a[1], b[2] - a[2]};
  double e2[3] = {c[0] - a[0], c[1] - a[1], c[2] - a[2]};
  double p[3] = {d[1] * e2[2] - d[2] * e2[1], d[2] * e2[0] - d[0] * e2[2], d[0] * e2[1] - d[1] * e2[0]};
  double det = e1[0] * p[0] + e1[1] * p[1] + e1[2] * p[2];
  if (std::fabs(det) < 1e-18) return false;
  double inv = 1.0 / det;
  double s[3] = {o[0] - a[0], o[1] - a[1], o[2] - a[2]};
  double u = (s[0] * p[0] + s[1] * p[1] + s[2] * p[2]) * inv;
  if (u < -1e-9 || u > 1 + 1e-9) return false;
  double q[3] = {s[1] * e1[2] - s[2] * e1[1], s[2] * e1[0] - s[0] * e1[2], s[0] * e1[1] - s[1] * e1[0]};
  double v = (d[0] * q[0] + d[1] * q[1] + d[2] * q[2]) * inv;
  if (v < -1e-9 || u + v > 1 + 1e-9) return false;
  t = (e2[0] * q[0] + e2[1] * q[1] + e2[2] * q[2]) * inv;
  return t > 0;
}

// Işın ile nokta arası: ışın parametresi ve dik mesafe
inline void rayPoint(const double o[3], const double d[3], const double p[3], double& t, double& dist) {
  double v[3] = {p[0] - o[0], p[1] - o[1], p[2] - o[2]};
  t = v[0] * d[0] + v[1] * d[1] + v[2] * d[2];
  double c[3] = {o[0] + d[0] * t - p[0], o[1] + d[1] * t - p[1], o[2] + d[2] * t - p[2]};
  dist = std::sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]);
}

// Işın ile doğru parçası arası en yakın noktalar
inline void raySeg(const double o[3], const double d[3], const float* a, const float* b, double& t, double& dist,
                   double q[3]) {
  double u[3] = {b[0] - a[0], b[1] - a[1], b[2] - a[2]};
  double w0[3] = {o[0] - a[0], o[1] - a[1], o[2] - a[2]};
  double A = 1.0;  // d.d
  double B = d[0] * u[0] + d[1] * u[1] + d[2] * u[2];
  double C = u[0] * u[0] + u[1] * u[1] + u[2] * u[2];
  double D = d[0] * w0[0] + d[1] * w0[1] + d[2] * w0[2];
  double E = u[0] * w0[0] + u[1] * w0[1] + u[2] * w0[2];
  double den = A * C - B * B;
  double s;  // parça parametresi [0,1]
  if (C < 1e-24) {
    s = 0;
  } else if (den < 1e-14 * C) {
    s = std::clamp(E / C, 0.0, 1.0);
  } else {
    s = std::clamp((A * E - B * D) / den, 0.0, 1.0);
  }
  q[0] = a[0] + u[0] * s;
  q[1] = a[1] + u[1] * s;
  q[2] = a[2] + u[2] * s;
  rayPoint(o, d, q, t, dist);
}

}  // namespace

}  // namespace cad
#include "DocumentImpl.h"
namespace cad {

static std::string g_tempDir = "/tmp";
void (*Document::progressHook)(int, double) = nullptr;
void Document::setTempDir(const std::string& dir) { g_tempDir = dir; }

#ifdef CADCORE_HAVE_DWG
extern "C" int cad_dwg_to_dxf(const char* in, const char* out, char* err, int errlen);
bool Document::hasDwg() { return true; }
#else
bool Document::hasDwg() { return false; }
#endif

Document::Document() : d_(new Impl) {}
Document::~Document() = default;

std::string Document::partName(int part) const {
  if (part < 0 || part >= (int)d_->parts.size()) return std::string();
  return d_->parts[part].name;
}

bool Document::load(const std::string& path) {
  error_.clear();
  phase_ = 0;
  progress_ = 0;
  double t0 = nowSec();

  // Dosya türünü içeriğinden tanı (yol /proc/self/fd/N olabilir, uzantı yok)
  {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) {
      error_ = "Dosya açılamadı.";
      phase_ = -1;
      return false;
    }
    char head[2048] = {0};
    size_t n = fread(head, 1, sizeof(head) - 1, f);
    fclose(f);
    std::string h(head, n);
    if (h.rfind("AC10", 0) == 0) {
#ifdef CADCORE_HAVE_DWG
      // Girdiyi geçici dosyaya kopyala (fd yolları her zaman stat edilemez), DXF'e çevir, DXF olarak yükle
      std::string tin = g_tempDir + "/cad_in.dwg", tout = g_tempDir + "/cad_out.dxf";
      {
        std::ifstream src(path, std::ios::binary);
        std::ofstream dst(tin, std::ios::binary | std::ios::trunc);
        dst << src.rdbuf();
      }
      char err[256] = {0};
      int rc = cad_dwg_to_dxf(tin.c_str(), tout.c_str(), err, sizeof err);
      std::remove(tin.c_str());
      if (rc != 0) {
        std::remove(tout.c_str());
        error_ = err;
        phase_ = -1;
        return false;
      }
      Message::DefaultMessenger()->RemovePrinters(STANDARD_TYPE(Message_Printer));
      bool ok = loadDxf(tout);
      std::remove(tout.c_str());
      return ok;
#else
      error_ = "DWG dosyası: bu sürümde DWG desteği yok. Dosyayı DXF olarak kaydedip açabilirsiniz.";
      phase_ = -1;
      return false;
#endif
    }
    if (h.find("AutoCAD Binary DXF") != std::string::npos) {
      error_ = "İkili (binary) DXF henüz desteklenmiyor. ASCII DXF olarak kaydedin.";
      phase_ = -1;
      return false;
    }
    if (h.find("ISO-10303") == std::string::npos && h.find("SECTION") != std::string::npos) {
      Message::DefaultMessenger()->RemovePrinters(STANDARD_TYPE(Message_Printer));
      return loadDxf(path);
    }
  }

  // OCCT konsol mesajlarını sustur
  Message::DefaultMessenger()->RemovePrinters(STANDARD_TYPE(Message_Printer));

  Handle(XCAFApp_Application) app = XCAFApp_Application::GetApplication();
  Handle(TDocStd_Document) doc;
  app->NewDocument("MDTV-XCAF", doc);
  XCAFDoc_DocumentTool::SetLengthUnit(doc, 1.0, UnitsMethods_LengthUnit_Millimeter);

  {
    STEPCAFControl_Reader reader;
    reader.SetColorMode(true);
    reader.SetNameMode(true);
    reader.SetLayerMode(false);
    reader.SetPropsMode(false);
    reader.SetGDTMode(false);
    reader.SetMatMode(false);
    reader.SetViewMode(false);
    reader.SetSHUOMode(false);
    IFSelect_ReturnStatus st = reader.ReadFile(path.c_str());
    if (st != IFSelect_RetDone) {
      error_ = "Dosya okunamadı (STEP formatı geçersiz ya da desteklenmiyor).";
      phase_ = -1;
      return false;
    }
    if (cancel_) { error_ = "İptal edildi"; phase_ = -1; return false; }
    double t1 = nowSec();
    timeRead = t1 - t0;
    phase_ = 1;
    if (progressHook) progressHook(1, 0);
    progress_ = 0.0;
    Handle(ProgressBridge) pi = new ProgressBridge(progress_, cancel_, 0.0, 1.0);
    bool ok = reader.Transfer(doc, pi->Start());
    if (!ok || cancel_) {
      error_ = cancel_ ? "İptal edildi" : "Model dönüştürülemedi.";
      phase_ = -1;
      return false;
    }
    timeTransfer = nowSec() - t1;
  }  // okuyucu belleği burada serbest kalır

  d_->shapeTool = XCAFDoc_DocumentTool::ShapeTool(doc->Main());
  d_->colorTool = XCAFDoc_DocumentTool::ColorTool(doc->Main());

  // --- Montaj ağacı ---
  TDF_LabelSequence roots;
  d_->shapeTool->GetFreeShapes(roots);

  std::function<void(const TDF_Label&, int, const TopLoc_Location&, int)> addLabel;
  addLabel = [&](const TDF_Label& lab, int parent, const TopLoc_Location& parentLoc, int depth) {
    TDF_Label ref = lab;
    TopLoc_Location loc = parentLoc;
    std::string name = labelName(lab);
    bool isRef = XCAFDoc_ShapeTool::IsReference(lab);
    if (isRef) {
      XCAFDoc_ShapeTool::GetReferredShape(lab, ref);
      loc = parentLoc * XCAFDoc_ShapeTool::GetLocation(lab);
    }
    std::string refName = labelName(ref);
    if (name.rfind("=>", 0) == 0) name.clear();  // OCCT'nin otomatik bileşen adı
    if (name.empty()) name = refName;
    if (name.empty()) name = "Parça";

    Node n;
    n.id = (int)nodes_.size();
    n.parent = parent;
    n.depth = depth;
    n.name = name;
    nodes_.push_back(n);
    int myId = n.id;
    if (parent >= 0) nodes_[parent].children.push_back(myId);

    if (XCAFDoc_ShapeTool::IsAssembly(ref)) {
      TDF_LabelSequence comps;
      XCAFDoc_ShapeTool::GetComponents(ref, comps);
      for (int i = 1; i <= comps.Length(); ++i) addLabel(comps.Value(i), myId, loc, depth + 1);
      return;
    }
    TopoDS_Shape shape = XCAFDoc_ShapeTool::GetShape(ref);
    if (shape.IsNull()) return;

    TCollection_AsciiString entry;
    TDF_Tool::Entry(ref, entry);
    std::string key(entry.ToCString());
    int partIdx;
    auto it = d_->labelToPart.find(key);
    if (it != d_->labelToPart.end()) {
      partIdx = it->second;
    } else {
      partIdx = (int)d_->parts.size();
      d_->labelToPart[key] = partIdx;
      Impl::Part p;
      p.shape = shape;
      p.name = refName.empty() ? name : refName;
      // Renkler (yüz / gövde / parça seviyesi)
      XCAFPrs_IndexedDataMapOfShapeStyle styles;
      XCAFPrs::CollectStyleSettings(ref, TopLoc_Location(), styles);
      for (int pass = 0; pass < 2; ++pass) {
        for (XCAFPrs_IndexedDataMapOfShapeStyle::Iterator si(styles); si.More(); si.Next()) {
          const TopoDS_Shape& s = si.Key();
          const XCAFPrs_Style& st = si.Value();
          if (!st.IsSetColorSurf()) continue;
          bool isFace = s.ShapeType() == TopAbs_FACE;
          if ((pass == 0) == isFace) continue;
          Quantity_ColorRGBA c = st.GetColorSurfRGBA();
          if (!p.hasColor) {
            p.hasColor = true;
            p.color = c;
          }
          for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) p.faceColors.Bind(ex.Current(), c);
        }
      }
      TopExp::MapShapes(shape, TopAbs_FACE, p.faces);
      TopExp::MapShapes(shape, TopAbs_EDGE, p.edges);
      TopExp::MapShapes(shape, TopAbs_VERTEX, p.verts);
      d_->parts.push_back(std::move(p));
    }

    Instance inst;
    inst.node = myId;
    inst.part = partIdx;
    gp_Trsf tr = loc.Transformation();
    trsfToMat(tr, inst.m);
    // bileşen seviyesinde renk
    Quantity_ColorRGBA cc;
    if (isRef && (d_->colorTool->GetColor(lab, XCAFDoc_ColorSurf, cc) || d_->colorTool->GetColor(lab, XCAFDoc_ColorGen, cc))) {
      inst.hasColor = true;
      inst.color[0] = (float)cc.GetRGB().Red();
      inst.color[1] = (float)cc.GetRGB().Green();
      inst.color[2] = (float)cc.GetRGB().Blue();
      inst.color[3] = cc.Alpha();
    } else {
      inst.color[0] = inst.color[1] = inst.color[2] = 0.75f;
      inst.color[3] = 1;
    }
    nodes_[myId].instance = (int)instances_.size();
    instances_.push_back(inst);
    d_->trsf.push_back(tr);
    d_->inv.push_back(tr.Inverted());
  };

  for (int i = 1; i <= roots.Length(); ++i) addLabel(roots.Value(i), -1, TopLoc_Location(), 0);

  if (instances_.empty()) {
    error_ = "Dosyada görüntülenecek geometri bulunamadı.";
    phase_ = -1;
    return false;
  }

  if (!buildMeshes()) return false;

  doc->Close();  // XCAF belgesi artık gerekmiyor; şekiller parçalarda tutuluyor
  d_->shapeTool.Nullify();
  d_->colorTool.Nullify();
  progress_ = 1;
  phase_ = 3;
  return true;
}

bool Document::buildMeshes() {
  // --- Mesh ---
  phase_ = 2;
  if (progressHook) progressHook(2, 0);
  progress_ = 0;
  double tm0 = nowSec();
  const int np = (int)d_->parts.size();
  meshes_.assign(np, PartMesh());

  // Montaj boyutu
  Bnd_Box docBox;
  for (int i = 0; i < (int)instances_.size(); ++i) {
    Bnd_Box b;
    BRepBndLib::Add(d_->parts[instances_[i].part].shape.Moved(TopLoc_Location(d_->trsf[i])), b, false);
    docBox.Add(b);
  }
  double docDiag = docBox.IsVoid() ? 100.0 : std::sqrt(docBox.SquareExtent());
  if (docDiag < 1e-6) docDiag = 1;
  d_->docDiag = docDiag;

  std::atomic<int> done{0};
  auto meshOne = [&](int pi, bool innerParallel) {
    if (cancel_) return;
    Impl::Part& P = d_->parts[pi];
    PartMesh& M = meshes_[pi];
    Bnd_Box pb;
    BRepBndLib::Add(P.shape, pb, false);
    double diag = pb.IsVoid() ? 1.0 : std::sqrt(pb.SquareExtent());
    double lin = std::max(diag * 0.0025, docDiag * 0.0004);
    lin = std::clamp(lin, 0.002, 5.0);
    BRepMesh_IncrementalMesh mesher(P.shape, lin, false, 0.35, innerParallel);
    (void)mesher;

    float defc[4] = {0.72f, 0.74f, 0.78f, 1.f};
    if (P.hasColor) {
      defc[0] = (float)P.color.GetRGB().Red();
      defc[1] = (float)P.color.GetRGB().Green();
      defc[2] = (float)P.color.GetRGB().Blue();
      defc[3] = P.color.Alpha();
      M.hasColor = true;
    }
    double bmin[3] = {1e300, 1e300, 1e300}, bmax[3] = {-1e300, -1e300, -1e300};
    for (int fi = 1; fi <= P.faces.Extent(); ++fi) {
      const TopoDS_Face& F = TopoDS::Face(P.faces(fi));
      TopLoc_Location L;
      Handle(Poly_Triangulation) T = BRep_Tool::Triangulation(F, L);
      if (T.IsNull() || T->NbTriangles() == 0) continue;
      if (!T->HasNormals()) BRepLib_ToolTriangulatedShape::ComputeNormals(F, T);
      const gp_Trsf tr = L.Transformation();
      const bool rev = F.Orientation() == TopAbs_REVERSED;
      float fc[4] = {defc[0], defc[1], defc[2], defc[3]};
      const Quantity_ColorRGBA* found = P.faceColors.Seek(F);
      if (found) {
        fc[0] = (float)found->GetRGB().Red();
        fc[1] = (float)found->GetRGB().Green();
        fc[2] = (float)found->GetRGB().Blue();
        fc[3] = found->Alpha();
        M.hasColor = true;
      }
      uint8_t c8[4];
      for (int k = 0; k < 4; ++k) c8[k] = (uint8_t)std::lround(std::clamp(fc[k], 0.f, 1.f) * 255.f);
      const uint32_t base = (uint32_t)(M.pos.size() / 3);
      for (int n = 1; n <= T->NbNodes(); ++n) {
        gp_Pnt p = T->Node(n).Transformed(tr);
        gp_Dir nd = T->HasNormals() ? T->Normal(n) : gp_Dir(0, 0, 1);
        nd.Transform(tr);
        if (rev) nd.Reverse();
        M.pos.push_back((float)p.X());
        M.pos.push_back((float)p.Y());
        M.pos.push_back((float)p.Z());
        M.nrm.push_back((float)nd.X());
        M.nrm.push_back((float)nd.Y());
        M.nrm.push_back((float)nd.Z());
        M.col.insert(M.col.end(), c8, c8 + 4);
        bmin[0] = std::min(bmin[0], p.X()); bmax[0] = std::max(bmax[0], p.X());
        bmin[1] = std::min(bmin[1], p.Y()); bmax[1] = std::max(bmax[1], p.Y());
        bmin[2] = std::min(bmin[2], p.Z()); bmax[2] = std::max(bmax[2], p.Z());
      }
      for (int t = 1; t <= T->NbTriangles(); ++t) {
        int a, b, c;
        T->Triangle(t).Get(a, b, c);
        if (rev) std::swap(b, c);
        M.idx.push_back(base + a - 1);
        M.idx.push_back(base + b - 1);
        M.idx.push_back(base + c - 1);
        M.triFace.push_back(fi);
      }
    }
    // Kenarlar
    TopTools_IndexedDataMapOfShapeListOfShape edgeFaces;
    TopExp::MapShapesAndAncestors(P.shape, TopAbs_EDGE, TopAbs_FACE, edgeFaces);
    for (int ei = 1; ei <= P.edges.Extent(); ++ei) {
      const TopoDS_Edge& E = TopoDS::Edge(P.edges(ei));
      if (BRep_Tool::Degenerated(E)) continue;
      const TopTools_ListOfShape* fl = edgeFaces.Seek(E);
      bool seam = false;
      if (fl) {
        for (TopTools_ListOfShape::Iterator it(*fl); it.More(); it.Next())
          if (BRep_Tool::IsClosed(E, TopoDS::Face(it.Value()))) seam = true;
      }
      if (seam) continue;
      std::vector<gp_Pnt> pts;
      TopLoc_Location L;
      Handle(Poly_Polygon3D) p3 = BRep_Tool::Polygon3D(E, L);
      if (!p3.IsNull()) {
        gp_Trsf tr = L.Transformation();
        for (int i = 1; i <= p3->NbNodes(); ++i) pts.push_back(p3->Nodes().Value(i).Transformed(tr));
      } else if (fl) {
        for (TopTools_ListOfShape::Iterator it(*fl); it.More() && pts.empty(); it.Next()) {
          TopLoc_Location LF;
          Handle(Poly_Triangulation) T = BRep_Tool::Triangulation(TopoDS::Face(it.Value()), LF);
          if (T.IsNull()) continue;
          TopLoc_Location LE;
          Handle(Poly_PolygonOnTriangulation) pot = BRep_Tool::PolygonOnTriangulation(E, T, LE);
          if (pot.IsNull()) continue;
          gp_Trsf tr = LE.Transformation();
          const TColStd_Array1OfInteger& ids = pot->Nodes();
          for (int i = ids.Lower(); i <= ids.Upper(); ++i) pts.push_back(T->Node(ids(i)).Transformed(tr));
        }
      }
      if (pts.empty()) {
        // yüzü olmayan serbest kenar (ör. DXF): eğriyi doğrudan ayrıklaştır
        try {
          BRepAdaptor_Curve fc(E);
          if (fc.GetType() == GeomAbs_Line) {
            pts.push_back(fc.Value(fc.FirstParameter()));
            pts.push_back(fc.Value(fc.LastParameter()));
          } else {
            GCPnts_TangentialDeflection disc(fc, 0.12, std::max(docDiag * 2e-4, 1e-4), 3);
            for (int i = 1; i <= disc.NbPoints(); ++i) pts.push_back(disc.Value(i));
          }
        } catch (const Standard_Failure&) {
        }
      }
      for (size_t i = 1; i < pts.size(); ++i) {
        const gp_Pnt& a = pts[i - 1];
        const gp_Pnt& b = pts[i];
        M.edgePos.insert(M.edgePos.end(), {(float)a.X(), (float)a.Y(), (float)a.Z(), (float)b.X(), (float)b.Y(), (float)b.Z()});
        M.segEdge.push_back(ei);
      }
      // dairesel kenar merkezi
      BRepAdaptor_Curve crv(E);
      if (crv.GetType() == GeomAbs_Circle) {
        gp_Pnt c = crv.Circle().Location();
        M.centers.insert(M.centers.end(), {(float)c.X(), (float)c.Y(), (float)c.Z()});
        M.centerEdge.push_back(ei);
      }
    }
    for (int vi = 1; vi <= P.verts.Extent(); ++vi) {
      gp_Pnt p = BRep_Tool::Pnt(TopoDS::Vertex(P.verts(vi)));
      M.vtxPos.insert(M.vtxPos.end(), {(float)p.X(), (float)p.Y(), (float)p.Z()});
    }
    auto grow = [&](const std::vector<float>& v) {
      for (size_t k = 0; k + 2 < v.size(); k += 3)
        for (int a = 0; a < 3; ++a) {
          bmin[a] = std::min(bmin[a], (double)v[k + a]);
          bmax[a] = std::max(bmax[a], (double)v[k + a]);
        }
    };
    grow(M.edgePos);
    grow(M.vtxPos);
    if (bmin[0] > bmax[0]) {
      for (int k = 0; k < 3; ++k) bmin[k] = bmax[k] = 0;
    }
    for (int k = 0; k < 3; ++k) {
      M.bmin[k] = bmin[k];
      M.bmax[k] = bmax[k];
    }
    // OCCT'nin kendi mesh kopyasını sil (bellek)
    BRepTools::Clean(P.shape);
    int dn = ++done;
    progress_ = (double)dn / np;
  };

#ifdef __EMSCRIPTEN__
  // WebAssembly: tek iş parçacığı
  for (int i = 0; i < np; ++i) { meshOne(i, false); if (progressHook) progressHook(2, progress_); }
#else
  unsigned hw = std::max(1u, std::thread::hardware_concurrency());
  if (np >= (int)hw) {
    OSD_Parallel::For(0, np, [&](int i) { meshOne(i, false); });
  } else {
    for (int i = 0; i < np; ++i) meshOne(i, true);
  }
#endif
  if (cancel_) {
    error_ = "İptal edildi";
    phase_ = -1;
    return false;
  }
  timeMesh = nowSec() - tm0;

  // 2D çizimlerde: uzaktaki tek tük nesneleri yok sayan sığdırma kutusu (%0.5 - %99.5)
  if (d_->is2D) {
    std::vector<float> xs, ys;
    size_t total = 0;
    for (const auto& m : meshes_) total += m.edgePos.size() / 6;
    size_t step = std::max<size_t>(1, total / 200000);
    size_t c = 0;
    for (const auto& m : meshes_)
      for (size_t k = 0; k + 5 < m.edgePos.size(); k += 6, ++c)
        if (c % step == 0) {
          xs.push_back((m.edgePos[k] + m.edgePos[k + 3]) * 0.5f);
          ys.push_back((m.edgePos[k + 1] + m.edgePos[k + 4]) * 0.5f);
        }
    if (xs.size() >= 4) {
      auto q = [](std::vector<float>& v, double f) {
        size_t i = (size_t)std::clamp(f * (v.size() - 1), 0.0, (double)(v.size() - 1));
        std::nth_element(v.begin(), v.begin() + i, v.end());
        return (double)v[i];
      };
      double x0 = q(xs, 0.005), x1 = q(xs, 0.995), y0 = q(ys, 0.005), y1 = q(ys, 0.995);
      double mx = (x1 - x0) * 0.05 + 1e-6, my = (y1 - y0) * 0.05 + 1e-6;
      d_->fit[0] = x0 - mx; d_->fit[1] = y0 - my; d_->fit[2] = x1 + mx; d_->fit[3] = y1 + my;
    }
  }
  return true;
}

void Document::releaseRenderData(int part) {
  if (part < 0 || part >= (int)meshes_.size()) return;
  PartMesh& M = meshes_[part];
  std::vector<float>().swap(M.nrm);
  std::vector<uint8_t>().swap(M.col);
  M.renderReleased = true;
}

std::string Document::treeJson() const {
  std::ostringstream o;
  o << "{\"nodes\":[";
  for (size_t i = 0; i < nodes_.size(); ++i) {
    const Node& n = nodes_[i];
    if (i) o << ',';
    o << "{\"id\":" << n.id << ",\"p\":" << n.parent << ",\"d\":" << n.depth << ",\"i\":" << n.instance << (n.hiddenInit ? ",\"h\":1" : "") << ",\"n\":\""
      << jsonEsc(n.name) << "\"}";
  }
  o << "],\"instances\":[";
  for (size_t i = 0; i < instances_.size(); ++i) {
    const Instance& in = instances_[i];
    if (i) o << ',';
    o << "{\"node\":" << in.node << ",\"part\":" << in.part << ",\"m\":[";
    for (int k = 0; k < 16; ++k) o << (k ? "," : "") << num(in.m[k]);
    o << "]";
    if (in.hasColor) o << ",\"c\":[" << num(in.color[0]) << ',' << num(in.color[1]) << ',' << num(in.color[2]) << ',' << num(in.color[3]) << "]";
    o << '}';
  }
  o << "],\"parts\":[";
  for (size_t i = 0; i < meshes_.size(); ++i) {
    const PartMesh& m = meshes_[i];
    if (i) o << ',';
    o << "{\"v\":" << m.pos.size() / 3 << ",\"t\":" << m.idx.size() / 3 << ",\"e\":" << m.edgePos.size() / 6
      << ",\"min\":[" << num(m.bmin[0]) << ',' << num(m.bmin[1]) << ',' << num(m.bmin[2]) << "],\"max\":[" << num(m.bmax[0])
      << ',' << num(m.bmax[1]) << ',' << num(m.bmax[2]) << "],\"n\":\"" << jsonEsc(partName((int)i)) << "\"}";
  }
  o << "]}";
  return o.str();
}

bool Document::is2D() const { return d_->is2D; }

std::string Document::textsJson() const {
  std::ostringstream o;
  o << "[";
  for (size_t i = 0; i < d_->texts.size(); ++i) {
    const auto& t = d_->texts[i];
    if (i) o << ',';
    o << "[" << num(t.x) << ',' << num(t.y) << ',' << num(t.h) << ',' << num(t.rot) << ",\"" << jsonEsc(t.s) << "\","
      << (int)(t.col[0] * 255) << ',' << (int)(t.col[1] * 255) << ',' << (int)(t.col[2] * 255) << "]";
  }
  o << "]";
  return o.str();
}

std::string Document::statsJson() const {
  size_t tris = 0, verts = 0, segs = 0;
  for (size_t i = 0; i < instances_.size(); ++i) {
    const PartMesh& m = meshes_[instances_[i].part];
    tris += m.idx.size() / 3;
    verts += m.pos.size() / 3;
    segs += m.edgePos.size() / 6;
  }
  std::ostringstream o;
  o << "{\"nodes\":" << nodes_.size() << ",\"instances\":" << instances_.size() << ",\"parts\":" << meshes_.size()
    << ",\"triangles\":" << tris << ",\"vertices\":" << verts << ",\"segments\":" << segs << ",\"tRead\":" << num(timeRead)
    << ",\"tTransfer\":" << num(timeTransfer) << ",\"tMesh\":" << num(timeMesh)
    << ",\"is2D\":" << (d_->is2D ? "true" : "false") << ",\"fromCache\":" << (fromCache ? "true" : "false")
    << ",\"fit\":[" << num(d_->fit[0]) << ',' << num(d_->fit[1]) << ',' << num(d_->fit[2]) << ',' << num(d_->fit[3]) << "]" << ",\"texts\":" << d_->texts.size() << "}";
  return o.str();
}

// ---------------- Seçim ----------------

bool Document::pick(const PickParams& pp, Entity& out) const {
  out = Entity();
  const int ni = (int)instances_.size();
  auto tolAt = [&](double t) {
    double wpp = pp.orthoWpp > 0 ? pp.orthoWpp : pp.perspK * std::max(t, 1e-9);
    return pp.pixelTol * wpp;
  };
  auto clipped = [&](const gp_Pnt& w) {
    if (!pp.clip) return false;
    return pp.clipPlane[0] * w.X() + pp.clipPlane[1] * w.Y() + pp.clipPlane[2] * w.Z() + pp.clipPlane[3] < 0;
  };

  // 1) en yakın yüzey
  double bestT = 1e300;
  int bestInst = -1, bestFace = 0;
  double maxTol = tolAt(d_->docDiag * 10);
  for (int i = 0; i < ni; ++i) {
    if (pp.pickable && !pp.pickable[i]) continue;
    const PartMesh& M = meshes_[instances_[i].part];
    if (M.idx.empty() && M.edgePos.empty()) continue;
    const double ox = pp.offsets ? pp.offsets[3 * i] : 0, oy = pp.offsets ? pp.offsets[3 * i + 1] : 0, oz = pp.offsets ? pp.offsets[3 * i + 2] : 0;
    gp_Pnt lo = gp_Pnt(pp.origin[0] - ox, pp.origin[1] - oy, pp.origin[2] - oz).Transformed(d_->inv[i]);
    gp_Dir ld = gp_Dir(pp.dir[0], pp.dir[1], pp.dir[2]).Transformed(d_->inv[i]);
    double o[3] = {lo.X(), lo.Y(), lo.Z()}, d[3] = {ld.X(), ld.Y(), ld.Z()};
    // AABB testi (tolerans payıyla)
    double tmin = 0, tmax = 1e300;
    bool hit = true;
    for (int k = 0; k < 3 && hit; ++k) {
      double mn = M.bmin[k] - maxTol, mx = M.bmax[k] + maxTol;
      if (std::fabs(d[k]) < 1e-15) {
        if (o[k] < mn || o[k] > mx) hit = false;
      } else {
        double t1 = (mn - o[k]) / d[k], t2 = (mx - o[k]) / d[k];
        if (t1 > t2) std::swap(t1, t2);
        tmin = std::max(tmin, t1);
        tmax = std::min(tmax, t2);
        if (tmin > tmax) hit = false;
      }
    }
    if (!hit) continue;
    const float* P = M.pos.data();
    for (size_t t = 0; t + 2 < M.idx.size(); t += 3) {
      double tt;
      if (rayTri(o, d, P + 3 * M.idx[t], P + 3 * M.idx[t + 1], P + 3 * M.idx[t + 2], tt) && tt < bestT) {
        if (pp.clip) {
          gp_Pnt w(pp.origin[0] + pp.dir[0] * tt, pp.origin[1] + pp.dir[1] * tt, pp.origin[2] + pp.dir[2] * tt);
          if (clipped(w)) continue;
        }
        bestT = tt;
        bestInst = i;
        bestFace = M.triFace[t / 3];
      }
    }
  }

  const bool wantV = pp.filter == FILTER_AUTO || pp.filter == FILTER_VERTEX;
  const bool wantE = pp.filter == FILTER_AUTO || pp.filter == FILTER_EDGE;
  const double tolMul = pp.filter == FILTER_AUTO ? 1.0 : 1.6;

  // 2) köşe/merkez ve kenar adayları (görünür olanlar)
  double bestVScore = 1e300, bestEScore = 1e300, bestVT = 1e300, bestET = 1e300;
  Entity vCand, eCand;
  // Ekranda neredeyse aynı yakınlıktaki adaylardan kameraya yakın olan seçilir
  auto better = [](double score, double t, double bestScore, double bestT2) {
    if (bestScore > 1e200) return true;
    if (std::fabs(score - bestScore) < 0.3) return t < bestT2 - 1e-9;
    return score < bestScore;
  };
  if (wantV || wantE) {
    for (int i = 0; i < ni; ++i) {
      if (pp.pickable && !pp.pickable[i]) continue;
      const PartMesh& M = meshes_[instances_[i].part];
      const double ox = pp.offsets ? pp.offsets[3 * i] : 0, oy = pp.offsets ? pp.offsets[3 * i + 1] : 0, oz = pp.offsets ? pp.offsets[3 * i + 2] : 0;
      gp_Pnt lo = gp_Pnt(pp.origin[0] - ox, pp.origin[1] - oy, pp.origin[2] - oz).Transformed(d_->inv[i]);
      gp_Dir ld = gp_Dir(pp.dir[0], pp.dir[1], pp.dir[2]).Transformed(d_->inv[i]);
      double o[3] = {lo.X(), lo.Y(), lo.Z()}, d[3] = {ld.X(), ld.Y(), ld.Z()};
      // hızlı AABB eleme
      bool hit = true;
      double tmin = 0, tmax = 1e300;
      for (int k = 0; k < 3 && hit; ++k) {
        double mn = M.bmin[k] - maxTol, mx = M.bmax[k] + maxTol;
        if (std::fabs(d[k]) < 1e-15) {
          if (o[k] < mn || o[k] > mx) hit = false;
        } else {
          double t1 = (mn - o[k]) / d[k], t2 = (mx - o[k]) / d[k];
          if (t1 > t2) std::swap(t1, t2);
          tmin = std::max(tmin, t1);
          tmax = std::min(tmax, t2);
          if (tmin > tmax) hit = false;
        }
      }
      if (!hit) continue;
      auto visible = [&](double t, double tol, const double lp[3]) {
        if (t <= 0) return false;
        if (t > bestT + tol * 1.5 + d_->docDiag * 1e-5) return false;
        if (pp.clip) {
          gp_Pnt w = gp_Pnt(lp[0], lp[1], lp[2]).Transformed(d_->trsf[i]);
          if (clipped(w)) return false;
        }
        return true;
      };
      if (wantV) {
        auto testPts = [&](const std::vector<float>& pts, int type, const std::vector<int32_t>* idxMap) {
          for (size_t k = 0; k + 2 < pts.size(); k += 3) {
            double p[3] = {pts[k], pts[k + 1], pts[k + 2]};
            double t, dist;
            rayPoint(o, d, p, t, dist);
            double tol = tolAt(t) * tolMul;
            if (dist > tol || !visible(t, tol, p)) continue;
            double score = dist / tol;
            if (better(score, t, bestVScore, bestVT)) {
              bestVScore = score;
              bestVT = t;
              vCand.instance = i;
              vCand.type = type;
              vCand.index = idxMap ? (*idxMap)[k / 3] : (int)(k / 3) + 1;
              gp_Pnt w = gp_Pnt(p[0], p[1], p[2]).Transformed(d_->trsf[i]);
              vCand.p[0] = w.X() + ox; vCand.p[1] = w.Y() + oy; vCand.p[2] = w.Z() + oz;
            }
          }
        };
        testPts(M.vtxPos, ENT_VERTEX, nullptr);
        testPts(M.centers, ENT_CENTER, &M.centerEdge);
      }
      if (wantE) {
        const float* E = M.edgePos.data();
        for (size_t s = 0; s < M.segEdge.size(); ++s) {
          double t, dist, q[3];
          raySeg(o, d, E + 6 * s, E + 6 * s + 3, t, dist, q);
          double tol = tolAt(t) * tolMul;
          if (dist > tol || !visible(t, tol, q)) continue;
          double score = dist / tol;
          if (better(score, t, bestEScore, bestET)) {
            bestEScore = score;
            bestET = t;
            eCand.instance = i;
            eCand.type = ENT_EDGE;
            eCand.index = M.segEdge[s];
            gp_Pnt w = gp_Pnt(q[0], q[1], q[2]).Transformed(d_->trsf[i]);
            eCand.p[0] = w.X() + ox; eCand.p[1] = w.Y() + oy; eCand.p[2] = w.Z() + oz;
          }
        }
      }
    }
  }

  if (wantV && vCand.instance >= 0 && (pp.filter == FILTER_VERTEX || bestVScore < 0.85)) {
    out = vCand;
    return true;
  }
  if (wantE && eCand.instance >= 0) {
    out = eCand;
    return true;
  }
  if (pp.filter == FILTER_VERTEX && vCand.instance >= 0) {
    out = vCand;
    return true;
  }
  if ((pp.filter == FILTER_AUTO || pp.filter == FILTER_FACE) && bestInst >= 0) {
    out.instance = bestInst;
    out.type = ENT_FACE;
    out.index = bestFace;
    out.p[0] = pp.origin[0] + pp.dir[0] * bestT;
    out.p[1] = pp.origin[1] + pp.dir[1] * bestT;
    out.p[2] = pp.origin[2] + pp.dir[2] * bestT;
    return true;
  }
  return false;
}

std::vector<float> Document::entityGeometry(const Entity& e) const {
  std::vector<float> out;
  if (e.instance < 0 || e.instance >= (int)instances_.size()) return out;
  const PartMesh& M = meshes_[instances_[e.instance].part];
  const gp_Trsf& tr = d_->trsf[e.instance];
  auto push = [&](const float* p) {
    gp_Pnt w = gp_Pnt(p[0], p[1], p[2]).Transformed(tr);
    out.push_back((float)w.X());
    out.push_back((float)w.Y());
    out.push_back((float)w.Z());
  };
  if (e.type == ENT_FACE) {
    for (size_t t = 0; t < M.triFace.size(); ++t) {
      if (M.triFace[t] != e.index) continue;
      for (int k = 0; k < 3; ++k) push(M.pos.data() + 3 * M.idx[3 * t + k]);
    }
  } else if (e.type == ENT_EDGE) {
    for (size_t s = 0; s < M.segEdge.size(); ++s) {
      if (M.segEdge[s] != e.index) continue;
      push(M.edgePos.data() + 6 * s);
      push(M.edgePos.data() + 6 * s + 3);
    }
  } else {
    out = {(float)e.p[0], (float)e.p[1], (float)e.p[2]};
  }
  return out;
}

// ---------------- Ölçüm ----------------

namespace {

struct Geo {
  enum Kind { NONE, POINT, LINE, PLANE, AXIS } kind = NONE;  // AXIS: daire/silindir ekseni
  gp_Pnt p;    // nokta / doğru noktası / düzlem noktası / merkez
  gp_Dir dir;  // doğru yönü / düzlem normali / eksen yönü
  bool hasCenter = false;  // dairenin gerçek merkezi
  double radius = 0;
};

}  // namespace

std::string Document::infoJson(const Entity& e) const {
  if (e.instance < 0 || e.instance >= (int)instances_.size()) return "{}";
  const Impl::Part& P = d_->parts[instances_[e.instance].part];
  TopLoc_Location L(d_->trsf[e.instance]);
  std::ostringstream o;
  o << "{\"part\":\"" << jsonEsc(P.name) << "\",\"node\":\"" << jsonEsc(nodes_[instances_[e.instance].node].name) << "\"";
  o << ",\"pick\":" << vec3(gp_XYZ(e.p[0], e.p[1], e.p[2]));
  try {
    if (e.type == ENT_VERTEX && e.index >= 1 && e.index <= P.verts.Extent()) {
      gp_Pnt p = BRep_Tool::Pnt(TopoDS::Vertex(P.verts(e.index).Moved(L)));
      o << ",\"kind\":\"vertex\",\"point\":" << vec3(p.XYZ());
    } else if ((e.type == ENT_EDGE || e.type == ENT_CENTER) && e.index >= 1 && e.index <= P.edges.Extent()) {
      TopoDS_Edge E = TopoDS::Edge(P.edges(e.index).Moved(L));
      BRepAdaptor_Curve c(E);
      double len = GCPnts_AbscissaPoint::Length(c);
      if (e.type == ENT_CENTER) o << ",\"kind\":\"center\"";
      else o << ",\"kind\":\"edge\",\"length\":" << num(len);
      switch (c.GetType()) {
        case GeomAbs_Line: {
          gp_Lin l = c.Line();
          o << ",\"curve\":\"line\",\"dir\":" << vec3(l.Direction().XYZ());
          gp_Pnt a = c.Value(c.FirstParameter()), b = c.Value(c.LastParameter());
          o << ",\"p1\":" << vec3(a.XYZ()) << ",\"p2\":" << vec3(b.XYZ());
          o << ",\"dx\":" << num(std::fabs(b.X() - a.X())) << ",\"dy\":" << num(std::fabs(b.Y() - a.Y())) << ",\"dz\":" << num(std::fabs(b.Z() - a.Z()));
          break;
        }
        case GeomAbs_Circle: {
          gp_Circ ci = c.Circle();
          double ang = (c.LastParameter() - c.FirstParameter()) * 180.0 / M_PI;
          o << ",\"curve\":\"circle\",\"radius\":" << num(ci.Radius()) << ",\"diameter\":" << num(2 * ci.Radius())
            << ",\"center\":" << vec3(ci.Location().XYZ()) << ",\"axis\":" << vec3(ci.Axis().Direction().XYZ())
            << ",\"arc\":" << num(ang);
          break;
        }
        case GeomAbs_Ellipse: {
          gp_Elips el = c.Ellipse();
          o << ",\"curve\":\"ellipse\",\"major\":" << num(el.MajorRadius()) << ",\"minor\":" << num(el.MinorRadius())
            << ",\"center\":" << vec3(el.Location().XYZ());
          break;
        }
        default:
          o << ",\"curve\":\"other\"";
      }
    } else if (e.type == ENT_FACE && e.index >= 1 && e.index <= P.faces.Extent()) {
      TopoDS_Face F = TopoDS::Face(P.faces(e.index).Moved(L));
      BRepAdaptor_Surface s(F);
      GProp_GProps gp;
      BRepGProp::SurfaceProperties(F, gp);
      o << ",\"kind\":\"face\",\"area\":" << num(gp.Mass());
      switch (s.GetType()) {
        case GeomAbs_Plane: {
          gp_Dir n = s.Plane().Axis().Direction();
          if (F.Orientation() == TopAbs_REVERSED) n.Reverse();
          o << ",\"surface\":\"plane\",\"normal\":" << vec3(n.XYZ());
          break;
        }
        case GeomAbs_Cylinder: {
          gp_Cylinder cy = s.Cylinder();
          o << ",\"surface\":\"cylinder\",\"radius\":" << num(cy.Radius()) << ",\"diameter\":" << num(2 * cy.Radius())
            << ",\"axis\":" << vec3(cy.Axis().Direction().XYZ()) << ",\"origin\":" << vec3(cy.Location().XYZ());
          break;
        }
        case GeomAbs_Cone: {
          gp_Cone co = s.Cone();
          o << ",\"surface\":\"cone\",\"halfAngle\":" << num(co.SemiAngle() * 180 / M_PI) << ",\"refRadius\":" << num(co.RefRadius())
            << ",\"axis\":" << vec3(co.Axis().Direction().XYZ());
          break;
        }
        case GeomAbs_Sphere:
          o << ",\"surface\":\"sphere\",\"radius\":" << num(s.Sphere().Radius()) << ",\"diameter\":" << num(2 * s.Sphere().Radius())
            << ",\"center\":" << vec3(s.Sphere().Location().XYZ());
          break;
        case GeomAbs_Torus:
          o << ",\"surface\":\"torus\",\"major\":" << num(s.Torus().MajorRadius()) << ",\"minor\":" << num(s.Torus().MinorRadius());
          break;
        default:
          o << ",\"surface\":\"other\"";
      }
    } else {
      o << ",\"kind\":\"point\",\"point\":" << vec3(gp_XYZ(e.p[0], e.p[1], e.p[2]));
    }
  } catch (const Standard_Failure&) {
    o << ",\"error\":\"hesaplanamadı\"";
  }
  o << "}";
  return o.str();
}

std::string Document::measureJson(const Entity& a, const Entity& b) const {
  auto shapeFor = [&](const Entity& e, Geo& g) -> TopoDS_Shape {
    if (e.instance < 0 || e.instance >= (int)instances_.size()) return TopoDS_Shape();
    const Impl::Part& P = d_->parts[instances_[e.instance].part];
    TopLoc_Location L(d_->trsf[e.instance]);
    try {
      if (e.type == ENT_VERTEX && e.index >= 1 && e.index <= P.verts.Extent()) {
        TopoDS_Shape s = P.verts(e.index).Moved(L);
        g.kind = Geo::POINT;
        g.p = BRep_Tool::Pnt(TopoDS::Vertex(s));
        return s;
      }
      if (e.type == ENT_CENTER && e.index >= 1 && e.index <= P.edges.Extent()) {
        BRepAdaptor_Curve c(TopoDS::Edge(P.edges(e.index).Moved(L)));
        if (c.GetType() == GeomAbs_Circle) {
          g.kind = Geo::AXIS;
          g.p = c.Circle().Location();
          g.dir = c.Circle().Axis().Direction();
          g.hasCenter = true;
          g.radius = c.Circle().Radius();
          return BRepBuilderAPI_MakeVertex(g.p).Vertex();
        }
      }
      if (e.type == ENT_EDGE && e.index >= 1 && e.index <= P.edges.Extent()) {
        TopoDS_Shape s = P.edges(e.index).Moved(L);
        BRepAdaptor_Curve c(TopoDS::Edge(s));
        if (c.GetType() == GeomAbs_Line) {
          g.kind = Geo::LINE;
          g.p = c.Line().Location();
          g.dir = c.Line().Direction();
        } else if (c.GetType() == GeomAbs_Circle) {
          g.kind = Geo::AXIS;
          g.p = c.Circle().Location();
          g.dir = c.Circle().Axis().Direction();
          g.hasCenter = true;
          g.radius = c.Circle().Radius();
        }
        return s;
      }
      if (e.type == ENT_FACE && e.index >= 1 && e.index <= P.faces.Extent()) {
        TopoDS_Shape s = P.faces(e.index).Moved(L);
        BRepAdaptor_Surface su(TopoDS::Face(s));
        if (su.GetType() == GeomAbs_Plane) {
          g.kind = Geo::PLANE;
          g.p = su.Plane().Location();
          g.dir = su.Plane().Axis().Direction();
        } else if (su.GetType() == GeomAbs_Cylinder) {
          g.kind = Geo::AXIS;
          g.p = su.Cylinder().Location();
          g.dir = su.Cylinder().Axis().Direction();
          g.radius = su.Cylinder().Radius();
        } else if (su.GetType() == GeomAbs_Cone) {
          g.kind = Geo::AXIS;
          g.p = su.Cone().Location();
          g.dir = su.Cone().Axis().Direction();
        } else if (su.GetType() == GeomAbs_Torus) {
          g.kind = Geo::AXIS;
          g.p = su.Torus().Location();
          g.dir = su.Torus().Axis().Direction();
        }
        return s;
      }
    } catch (const Standard_Failure&) {
    }
    g.kind = Geo::POINT;
    g.p = gp_Pnt(e.p[0], e.p[1], e.p[2]);
    return BRepBuilderAPI_MakeVertex(g.p).Vertex();
  };

  Geo ga, gb;
  TopoDS_Shape sa = shapeFor(a, ga), sb = shapeFor(b, gb);
  std::ostringstream o;
  o << "{";
  if (sa.IsNull() || sb.IsNull()) return "{\"error\":\"geçersiz seçim\"}";
  gp_Pnt mp1 = ga.p, mp2 = gb.p;
  bool hasMin = false;
  (void)hasMin;
  // doğru/eksen üzerine izdüşüm
  auto onLine = [](const Geo& g, const gp_Pnt& s) {
    gp_Vec d(g.dir);
    return gp_Pnt(g.p.XYZ() + d.XYZ() * gp_Vec(g.p, s).Dot(d));
  };
  // ölçü çizgisi uç noktaları (a tarafı, b tarafı) ve bileşenleri
  auto pairOut = [&](const char* key, const gp_Pnt& q1, const gp_Pnt& q2) {
    o << ",\"" << key << "\":[" << vec3(q1.XYZ()) << ',' << vec3(q2.XYZ()) << "]";
  };
  try {
    BRepExtrema_DistShapeShape ext(sa, sb);
    if (ext.IsDone() && ext.NbSolution() > 0) {
      gp_Pnt p1 = ext.PointOnShape1(1), p2 = ext.PointOnShape2(1);
      mp1 = p1; mp2 = p2; hasMin = true;
      o << "\"min\":" << num(ext.Value()) << ",\"p1\":" << vec3(p1.XYZ()) << ",\"p2\":" << vec3(p2.XYZ())
        << ",\"dx\":" << num(std::fabs(p2.X() - p1.X())) << ",\"dy\":" << num(std::fabs(p2.Y() - p1.Y()))
        << ",\"dz\":" << num(std::fabs(p2.Z() - p1.Z()));
    } else {
      o << "\"min\":-1";
    }
  } catch (const Standard_Failure&) {
    o << "\"min\":-1";
  }

  // Açı ve paralel/dik mesafe
  auto dirOf = [](const Geo& g) { return g.dir; };
  const double angTol = 1e-4;  // radyan
  auto isDir = [](const Geo& g) { return g.kind == Geo::LINE || g.kind == Geo::PLANE || g.kind == Geo::AXIS; };
  if (isDir(ga) && isDir(gb)) {
    gp_Dir da = dirOf(ga), db = dirOf(gb);
    double ang = da.Angle(db);  // 0..pi
    if (ang > M_PI / 2) ang = M_PI - ang;
    // doğru-düzlem / eksen-düzlem: açı = 90 - (yön, normal)
    bool mixed = (ga.kind == Geo::PLANE) != (gb.kind == Geo::PLANE);
    double shown = mixed ? (M_PI / 2 - ang) : ang;
    o << ",\"angle\":" << num(shown * 180.0 / M_PI);
    bool parallel = mixed ? (std::fabs(M_PI / 2 - ang) < angTol) : (ang < angTol);
    if (parallel && !(ga.kind == Geo::AXIS && gb.kind == Geo::AXIS)) {
      o << ",\"parallel\":true";
      double perp = -1;
      gp_Pnt q1, q2;  // a ve b tarafındaki dik ölçü uçları
      if (ga.kind == Geo::PLANE || gb.kind == Geo::PLANE) {
        const bool aIsPlane = ga.kind == Geo::PLANE;
        const Geo& pl = aIsPlane ? ga : gb;
        const Geo& ot = aIsPlane ? gb : ga;
        perp = std::fabs(gp_Vec(pl.p, ot.p).Dot(gp_Vec(pl.dir)));
        // diğer geometri üzerindeki başlangıç: en kısa mesafe noktası, eksen/doğru ise üzerine izdüşürülmüş
        gp_Pnt s = aIsPlane ? mp2 : mp1;
        if (ot.kind == Geo::AXIS || ot.kind == Geo::LINE) s = onLine(ot, s);
        gp_Vec n(pl.dir);
        gp_Pnt f(s.XYZ() - n.XYZ() * gp_Vec(pl.p, s).Dot(n));
        if (aIsPlane) { q1 = f; q2 = s; } else { q1 = s; q2 = f; }
      } else {
        gp_Lin la(ga.p, ga.dir);
        perp = la.Distance(gb.p);
        q2 = onLine(gb, mp2);
        q1 = onLine(ga, q2);
      }
      o << ",\"perp\":" << num(perp);
      pairOut("perpPts", q1, q2);
    }
  }
  // Merkez - merkez: daire merkezi, yoksa yüzey/kenarın ağırlık merkezi
  // (dönel yüzeylerde - silindir, koni, küre - bu nokta eksen üzerindedir)
  auto centerOf = [](const TopoDS_Shape& s, const Geo& g, gp_Pnt& c) {
    if (g.kind == Geo::POINT || (g.kind == Geo::AXIS && g.hasCenter)) {
      c = g.p;
      return true;
    }
    try {
      GProp_GProps gp;
      if (s.ShapeType() == TopAbs_FACE) BRepGProp::SurfaceProperties(s, gp);
      else if (s.ShapeType() == TopAbs_EDGE) BRepGProp::LinearProperties(s, gp);
      else return false;
      if (gp.Mass() <= 0) return false;
      c = gp.CentreOfMass();
      return true;
    } catch (const Standard_Failure&) {
      return false;
    }
  };
  gp_Pnt ca, cb;
  const bool hca = centerOf(sa, ga, ca), hcb = centerOf(sb, gb, cb);
  if (hca && hcb && !(ga.kind == Geo::POINT && gb.kind == Geo::POINT)) {
    o << ",\"centerDist\":" << num(ca.Distance(cb)) << ",\"cdx\":" << num(std::fabs(cb.X() - ca.X()))
      << ",\"cdy\":" << num(std::fabs(cb.Y() - ca.Y())) << ",\"cdz\":" << num(std::fabs(cb.Z() - ca.Z()))
      << ",\"c1\":" << vec3(ca.XYZ()) << ",\"c2\":" << vec3(cb.XYZ());
  }
  // Merkezden düzleme dik mesafe (diğer geometri düzlemse)
  {
    const Geo* pl = nullptr;
    gp_Pnt c;
    bool aToB = true;
    if (gb.kind == Geo::PLANE && hca && ga.kind != Geo::PLANE) { pl = &gb; c = ca; aToB = true; }
    else if (ga.kind == Geo::PLANE && hcb && gb.kind != Geo::PLANE) { pl = &ga; c = cb; aToB = false; }
    else if (ga.kind == Geo::PLANE && gb.kind == Geo::PLANE && hca) { pl = &gb; c = ca; aToB = true; }
    if (pl) {
      gp_Vec n(pl->dir);
      double sd = gp_Vec(pl->p, c).Dot(n);
      gp_Pnt f(c.XYZ() - n.XYZ() * sd);
      o << ",\"cperp\":" << num(std::fabs(sd));
      if (aToB) pairOut("cperpPts", c, f);
      else pairOut("cperpPts", f, c);
    }
  }
  if (ga.kind == Geo::AXIS && gb.kind == Geo::AXIS) {
    double ang = ga.dir.Angle(gb.dir);
    if (ang > M_PI / 2) ang = M_PI - ang;
    if (ang < angTol) {
      o << ",\"axisDist\":" << num(gp_Lin(ga.p, ga.dir).Distance(gb.p));
      gp_Pnt s2 = onLine(gb, mp2);
      pairOut("axisPts", onLine(ga, s2), s2);
    }
  }
  o << "}";
  return o.str();
}

std::string Document::instancePropsJson(int instance) const {
  if (instance < 0 || instance >= (int)instances_.size()) return "{}";
  const Impl::Part& P = d_->parts[instances_[instance].part];
  TopoDS_Shape s = P.shape.Moved(TopLoc_Location(d_->trsf[instance]));
  std::ostringstream o;
  o << "{\"part\":\"" << jsonEsc(P.name) << "\",\"node\":\"" << jsonEsc(nodes_[instances_[instance].node].name) << "\"";
  try {
    GProp_GProps vp, sp;
    BRepGProp::VolumeProperties(s, vp);
    BRepGProp::SurfaceProperties(s, sp);
    o << ",\"volume\":" << num(std::fabs(vp.Mass())) << ",\"area\":" << num(sp.Mass())
      << ",\"cog\":" << vec3(vp.CentreOfMass().XYZ());
    Bnd_Box wb, lb;
    BRepBndLib::AddOptimal(s, wb, false, false);
    BRepBndLib::AddOptimal(P.shape, lb, false, false);
    if (!wb.IsVoid()) {
      double x0, y0, z0, x1, y1, z1;
      wb.Get(x0, y0, z0, x1, y1, z1);
      o << ",\"bbox\":[" << num(x1 - x0) << ',' << num(y1 - y0) << ',' << num(z1 - z0) << "],\"bmin\":"
        << vec3(gp_XYZ(x0, y0, z0)) << ",\"bmax\":" << vec3(gp_XYZ(x1, y1, z1));
    }
    if (!lb.IsVoid()) {
      double x0, y0, z0, x1, y1, z1;
      lb.Get(x0, y0, z0, x1, y1, z1);
      o << ",\"bboxLocal\":[" << num(x1 - x0) << ',' << num(y1 - y0) << ',' << num(z1 - z0) << "]";
    }
    o << ",\"faces\":" << P.faces.Extent() << ",\"edges\":" << P.edges.Extent();
  } catch (const Standard_Failure&) {
    o << ",\"error\":\"hesaplanamadı\"";
  }
  o << "}";
  return o.str();
}

}  // namespace cad
