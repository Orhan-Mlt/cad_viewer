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
- [x] CI: APK + emülatör testleri yeşil (v0.1.11 ilk tam başarılı sürüm)
- [x] Ekran görüntüleri her çalıştırmada `ci-ekran` dalına itilir (artifact indirme bu ortamda engelli): `git clone -b ci-ekran ...`
- [x] Önbellek (Cache.cpp): triple_assembly ilk açılış 62 sn -> önbellekten 1.2 sn (116 MB)
- [x] Büyüteç: ölçüm modunda uzun bas -> köşede 3x büyütme + artı, bırakınca seçer
- [x] 2D akıllı sığdırma (%0.5-%99.5 sınırları), sadece geçiş noktalı spline interpolasyonu
- [x] Görüş alanı elemesi (frustum culling): 400 parçalık montajda yakınlaşınca 81/400 parça çiziliyor
- [x] Emülatör testleri (7): montaj hareketleri/ağaç/sekme/saydam, ölçüm (köşe, delik çapı, yüzey açısı), performans + eleme, DXF, DWG, büyüteç, önbellek
- [x] Kesit görünümü ve patlatılmış görünüm (seçim ötelemeyi hesaba katar; ölçüm modunda kapanır)
- [x] Akış (pipe) veren içerik sağlayıcılarda dosya önce geçici kopyaya alınır
- Not: emülatör GPU'su yazılımsal (swiftshader); kare hızı ölçümleri gerçek cihazı yansıtmaz
- Son tam başarılı sürüm: v0.1.17 (7/7 emülatör testi)
- [x] DXF: çizgi, yay, daire, LWPOLYLINE/POLYLINE (bulge), elips, spline, blok (döndür/ölçek/ayna/dizi), ölçü blokları, TEXT/MTEXT (cp1254 + UTF-8), katmanlar (kapalı katman gizli başlar) — `--expect-dxf` testleri geçiyor
- [x] DWG: LibreDWG 0.13.3 ile DWG→DXF (yerelde 2000/2007/2018 örnekleri açılıyor); CI'da Android derlemesi `libredwg` işi
- [ ] Büyük dosya ilk açılış: dönüştürme aşaması tek çekirdekte ~40 sn (renk/şekil düzeltme kapatmak hızlandırmadı). Önbellek ikinci açılışı çözüyor.
- [ ] Gerçek cihaz (A54) geri bildirimi: hareket hızları, büyüteç, büyük montaj performansı, bellek

## Bilinen konular / sonraki adımlar
- Büyük montajda STEP dönüştürme süresi: renk okuma maliyetini ölç, gerekirse iyileştir.
- DXF: kendi ayrıştırıcımız (LINE, ARC, CIRCLE, LWPOLYLINE, POLYLINE, SPLINE, TEXT) + 2D görünüm.
- DWG: LibreDWG (GPLv3, kişisel kullanım) ile DXF'e dönüştürme.

## Kullanıcı geri bildirimi bekleyen fikirler
- Patlatılmış görünümde "Sığdır" patlatılmamış sınırlara göre sığdırıyor
- Dokunma hassasiyeti (piksel toleransı 14dp), döndürme hızı (0.4°/dp)
- Kesit yüzeyinin doldurulması (şu an kesitte iç yüzler kırmızımsı görünür)
- Ölçüm sonuçlarını dışa aktarma (metin/CSV)

## Web sürümü (2026-12-08)
- `web/`: WebGL2 arayüz (Android'in birebir karşılığı), `web/native/bindings.cpp` + Emscripten 3.1.74 ile çekirdek WebAssembly'ye derleniyor.
- `.github/workflows/web.yml`: OCCT/LibreDWG wasm (önbellekli) → derleme → Playwright testleri (`web/tests/run.mjs`, iPhone boyutu, dokunma olayları) → `ci-web` dalı → Cloudflare Pages (`cad-goruntuleyici.pages.dev`).
- Önemli: OCCT wasm `-fwasm-exceptions -UOCC_CONVERT_SIGNALS` ile derlenmeli (LLVM setjmp+EH hatası "br_table label arity"); bağlama `-sSUPPORT_LONGJMP=wasm -sWASM_BIGINT=1`.
- Önbellek ve son açılanlar IndexedDB'de; Android'de ana ekrana eklenince paylaşım hedefi (share_target).
