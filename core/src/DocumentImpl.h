// Document iç yapısı (Document.cpp ve Dxf.cpp arasında paylaşılır)
#pragma once
#include "cadcore/Document.h"

#include <NCollection_DataMap.hxx>
#include <Quantity_ColorRGBA.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ShapeMapHasher.hxx>
#include <TopoDS_Shape.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <gp_Trsf.hxx>

#include <map>
#include <string>
#include <vector>

namespace cad {

struct Document::Impl {
  struct Part {
    TopoDS_Shape shape;
    std::string name;
    TopTools_IndexedMapOfShape faces, edges, verts;
    NCollection_DataMap<TopoDS_Shape, Quantity_ColorRGBA, TopTools_ShapeMapHasher> faceColors;
    bool hasColor = false;
    Quantity_ColorRGBA color;
  };
  std::vector<Part> parts;
  std::vector<gp_Trsf> trsf, inv;
  std::map<std::string, int> labelToPart;
  Handle(XCAFDoc_ShapeTool) shapeTool;
  Handle(XCAFDoc_ColorTool) colorTool;
  double docDiag = 1;
  bool is2D = false;
  double fit[4] = {0, 0, 0, 0};  // 2D: aykırı noktaları yok sayan sığdırma kutusu
  struct Text { double x, y, h, rot; float col[4]; std::string s; };
  std::vector<Text> texts;
};

}  // namespace cad
