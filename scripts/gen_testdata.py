"""Test için bilinen ölçülerde STEP dosyaları üretir (OCP / pythonocc gerekir).

testdata/blok_delikli.step : 40x30x20 kutu (merkez orijinde), Z boyunca Ø10 delik
testdata/montaj_test.step  : alt montajlı, tekrar eden cıvatalı, renkli ve isimli montaj
"""
import os
import sys

from OCP.BRepAlgoAPI import BRepAlgoAPI_Cut
from OCP.BRepPrimAPI import BRepPrimAPI_MakeBox, BRepPrimAPI_MakeCylinder
from OCP.gp import gp_Ax2, gp_Dir, gp_Pnt, gp_Trsf, gp_Vec
from OCP.IFSelect import IFSelect_RetDone
from OCP.Quantity import Quantity_Color, Quantity_TOC_RGB
from OCP.STEPCAFControl import STEPCAFControl_Writer
from OCP.STEPControl import STEPControl_AsIs
from OCP.TCollection import TCollection_ExtendedString
from OCP.TDataStd import TDataStd_Name
from OCP.TDocStd import TDocStd_Document
from OCP.TopLoc import TopLoc_Location
from OCP.XCAFDoc import XCAFDoc_ColorSurf, XCAFDoc_DocumentTool

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "testdata")
os.makedirs(OUT, exist_ok=True)


def blok():
    box = BRepPrimAPI_MakeBox(gp_Pnt(-20, -15, -10), 40, 30, 20).Shape()
    cyl = BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, -15), gp_Dir(0, 0, 1)), 5, 30).Shape()
    return BRepAlgoAPI_Cut(box, cyl).Shape()


def new_doc():
    doc = TDocStd_Document(TCollection_ExtendedString("MDTV-XCAF"))
    st = XCAFDoc_DocumentTool.ShapeTool_s(doc.Main())
    ct = XCAFDoc_DocumentTool.ColorTool_s(doc.Main())
    return doc, st, ct


def name(label, text):
    TDataStd_Name.Set_s(label, TCollection_ExtendedString(text))


def write(doc, path):
    w = STEPCAFControl_Writer()
    w.SetColorMode(True)
    w.SetNameMode(True)
    w.Transfer(doc, STEPControl_AsIs)
    assert w.Write(path) == IFSelect_RetDone, path
    print("yazıldı:", path)


def loc(x, y, z):
    t = gp_Trsf()
    t.SetTranslation(gp_Vec(x, y, z))
    return TopLoc_Location(t)


def rgb(r, g, b):
    return Quantity_Color(r, g, b, Quantity_TOC_RGB)


# 1) Tek parça
doc, st, ct = new_doc()
lab = st.AddShape(blok(), False)
name(lab, "Blok Delikli")
ct.SetColor(lab, rgb(0.55, 0.65, 0.8), XCAFDoc_ColorSurf)
write(doc, os.path.join(OUT, "blok_delikli.step"))

# 2) Montaj
doc, st, ct = new_doc()
plate = st.AddShape(BRepPrimAPI_MakeBox(gp_Pnt(0, 0, 0), 120, 80, 10).Shape(), False)
name(plate, "Taban Plakasi")
ct.SetColor(plate, rgb(0.6, 0.6, 0.62), XCAFDoc_ColorSurf)
bolt = st.AddShape(BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, 0), gp_Dir(0, 0, 1)), 4, 30).Shape(), False)
name(bolt, "M8 Civata")
ct.SetColor(bolt, rgb(0.85, 0.7, 0.2), XCAFDoc_ColorSurf)
bracket = st.AddShape(blok(), False)
name(bracket, "Braket")
ct.SetColor(bracket, rgb(0.2, 0.5, 0.85), XCAFDoc_ColorSurf)

sub = st.NewShape()
name(sub, "Braket Grubu")
st.AddComponent(sub, bracket, loc(0, 0, 10))
st.AddComponent(sub, bolt, loc(-12, -8, 15))
st.AddComponent(sub, bolt, loc(12, 8, 15))

top = st.NewShape()
name(top, "Test Montaji")
st.AddComponent(top, plate, loc(0, 0, 0))
for x, y in [(10, 10), (110, 10), (10, 70), (110, 70)]:
    st.AddComponent(top, bolt, loc(x, y, -5))
st.AddComponent(top, sub, loc(40, 40, 10))
st.AddComponent(top, sub, loc(85, 40, 10))
st.UpdateAssemblies()
write(doc, os.path.join(OUT, "montaj_test.step"))

# 3) Büyük montaj (performans testi): 5 çeşit parça, 20x20 = 400 örnek
from OCP.BRepFilletAPI import BRepFilletAPI_MakeFillet
from OCP.TopExp import TopExp_Explorer
from OCP.TopAbs import TopAbs_EDGE
from OCP.TopoDS import TopoDS

def fileted(dx, dy, dz, r, hole):
    b = BRepPrimAPI_MakeBox(gp_Pnt(0, 0, 0), dx, dy, dz).Shape()
    f = BRepFilletAPI_MakeFillet(b)
    ex = TopExp_Explorer(b, TopAbs_EDGE)
    while ex.More():
        f.Add(r, TopoDS.Edge_s(ex.Current()))
        ex.Next()
    b = f.Shape()
    if hole:
        cyl = BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(dx / 2, dy / 2, -1), gp_Dir(0, 0, 1)), hole, dz + 2).Shape()
        b = BRepAlgoAPI_Cut(b, cyl).Shape()
    return b

doc, st, ct = new_doc()
kinds = []
for i, (dx, dy, dz, r, h, col) in enumerate([(30, 20, 10, 1.5, 4, (0.7, 0.3, 0.3)), (20, 20, 20, 2, 6, (0.3, 0.6, 0.3)),
                                            (40, 10, 8, 1, 2.5, (0.3, 0.4, 0.8)), (15, 15, 30, 1.2, 3, (0.8, 0.7, 0.2)),
                                            (25, 25, 5, 0.8, 8, (0.6, 0.6, 0.65))]):
    lab = st.AddShape(fileted(dx, dy, dz, r, h), False)
    name(lab, f"Parca_{i + 1}")
    ct.SetColor(lab, rgb(*col), XCAFDoc_ColorSurf)
    kinds.append(lab)
top = st.NewShape()
name(top, "Buyuk_Montaj")
for gx in range(20):
    row = st.NewShape()
    name(row, f"Sira_{gx + 1}")
    for gy in range(20):
        st.AddComponent(row, kinds[(gx + gy) % 5], loc(0, gy * 50, 0))
    st.AddComponent(top, row, loc(gx * 50, 0, 0))
st.UpdateAssemblies()
write(doc, os.path.join(OUT, "buyuk_montaj.step"))
