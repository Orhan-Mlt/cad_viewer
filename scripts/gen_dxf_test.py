"""Bilinen ölçülerde test DXF dosyası üretir (ezdxf gerekir)."""
import os, sys
import ezdxf
out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "testdata", "cizim_test.dxf")
doc = ezdxf.new("R2010", setup=True)
doc.header["$INSUNITS"] = 4
msp = doc.modelspace()
doc.layers.add("KONTUR", color=7)
doc.layers.add("DELIK", color=1)
doc.layers.add("OLCU", color=3)
gizli = doc.layers.add("GIZLI", color=5); gizli.off()
# 200 x 100 dikdörtgen (köşeleri yuvarlatılmamış), sağ üst köşede yay (bulge)
msp.add_lwpolyline([(0, 0, 0), (200, 0, 0), (200, 80, 1.0), (180, 100, 0), (0, 100, 0)], format="xyb", close=True, dxfattribs={"layer": "KONTUR"})
msp.add_circle((50, 50), 10, dxfattribs={"layer": "DELIK"})          # Ø20
msp.add_arc((150, 50), 15, 0, 180, dxfattribs={"layer": "DELIK"})    # R15 yarım yay
msp.add_line((0, -20), (200, -20), dxfattribs={"layer": "OLCU"})
msp.add_text("Ölçü şğıİ Ø20", dxfattribs={"layer": "OLCU", "height": 5, "insert": (10, 110)})
msp.add_mtext("Çok satırlı\\Pmetin", dxfattribs={"layer": "OLCU", "char_height": 4, "insert": (100, 130)})
msp.add_line((0, 200), (50, 250), dxfattribs={"layer": "GIZLI"})
# blok: Ø8 delik + çizgi; 90° döndürülmüş ve 2 kat ölçekli ekleme
blk = doc.blocks.new("DELIK8", base_point=(0, 0))
blk.add_circle((0, 0), 4, dxfattribs={"layer": "0"})
blk.add_line((-6, 0), (6, 0), dxfattribs={"layer": "0"})
msp.add_blockref("DELIK8", (100, 50), dxfattribs={"layer": "DELIK", "rotation": 90, "xscale": 2, "yscale": 2})
msp.add_blockref("DELIK8", (30, 80), dxfattribs={"layer": "DELIK", "xscale": -1})
msp.add_ellipse((100, -60), major_axis=(30, 0), ratio=0.5, dxfattribs={"layer": "KONTUR"})
msp.add_spline([(0, -100), (40, -80), (80, -110), (120, -90)], dxfattribs={"layer": "KONTUR"})
dim = msp.add_linear_dim(base=(0, 120), p1=(0, 100), p2=(200, 100), dxfattribs={"layer": "OLCU"})
dim.render()
doc.saveas(out)
print("yazıldı", out)
