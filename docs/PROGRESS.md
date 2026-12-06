# İlerleme kaydı

Bu dosya, geliştirme oturumları arasında nerede kaldığımızı tutar. Yeni oturumda önce bunu oku.

## Mimari
- `core/` — C++ çekirdek (OCCT 7.8.1): STEP okuma (XCAF: ağaç, isim, renk), mesh, seçim (ışın), ölçüm (tam geometri).
  - Linux test aracı: `core/tests/cadcore_cli.cpp` (`--expect-test` ile bilinen ölçüleri doğrular).
- `app/` — Android (Kotlin, AndroidX'siz çerçeve bileşenleri), OpenGL ES 3.0 çizici, JNI köprüsü.
- `scripts/build_occt.sh` — OCCT'yi statik derler (CI'da arm64-v8a ve x86_64).
- `scripts/gen_testdata.py` — bilinen ölçülerde test STEP dosyaları üretir (`testdata/`).
- `.github/workflows/build.yml` — OCCT (önbellekli) → APK → emülatör testi (ekran görüntüleri) → Releases.

## Yerel geliştirme (bulut çalışma alanı)
- OCCT başlıkları: `/home/claude/occt-linux/include`, kütüphaneler `pip install cadquery-ocp==7.8.1.1.post1` içinden.
- `cmake -S core -B core/build-linux -DCADCORE_BUILD_CLI=ON -DOCCT_INCLUDE_DIR=... -DOCCT_LIB_DIR=...`
- Kullanıcının örnek dosyaları depoya KONMAZ (`testdata/private/` git'te yok sayılır).

## Durum
- [x] Çekirdek: yükleme, ağaç, renk, mesh, seçim (köşe/kenar/merkez/yüz), ölçüm, parça özellikleri — Linux testleri geçiyor
- [x] Kullanıcı dosyaları çekirdekte açılıyor (EndoSave 0.3 sn, full_assembly 1 sn, triple 62 sn / 1.4 GB tepe bellek - bulutta 2 çekirdek)
- [x] CI: OCCT Android derlemesi (arm64-v8a + x86_64, önbellekli; NDK 30)
- [ ] CI: APK + emülatör testleri yeşil
- [x] DXF: çizgi, yay, daire, LWPOLYLINE/POLYLINE (bulge), elips, spline, blok (döndür/ölçek/ayna/dizi), ölçü blokları, TEXT/MTEXT (cp1254 + UTF-8), katmanlar (kapalı katman gizli başlar) — `--expect-dxf` testleri geçiyor
- [x] DWG: LibreDWG 0.13.3 ile DWG→DXF (yerelde 2000/2007/2018 örnekleri açılıyor); CI'da Android derlemesi `libredwg` işi
- [ ] Büyük dosya performansı: dönüştürme aşaması tek çekirdekte ~40 sn (renk/şekil düzeltme kapatmak hızlandırmadı). Plan: ikinci açılış için önbellek (BRep ikili + mesh).

## Bilinen konular / sonraki adımlar
- Büyük montajda STEP dönüştürme süresi: renk okuma maliyetini ölç, gerekirse iyileştir.
- DXF: kendi ayrıştırıcımız (LINE, ARC, CIRCLE, LWPOLYLINE, POLYLINE, SPLINE, TEXT) + 2D görünüm.
- DWG: LibreDWG (GPLv3, kişisel kullanım) ile DXF'e dönüştürme.
