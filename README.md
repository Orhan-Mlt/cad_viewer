# CAD Görüntüleyici (Android)

Telefonda **STEP** (parça ve montaj) ve **DXF** dosyalarını açıp inceleyen, ölçü alan kişisel uygulama.

## Kurulum
1. Telefondan **[Releases](../../releases/latest)** sayfasını açın.
2. `CadGoruntuleyici.apk` dosyasını indirip açın.
3. Android "bilinmeyen kaynaklardan yükleme" izni isterse, tarayıcınıza bu izni bir kez verin.
4. Yeni sürüm çıktığında aynı şekilde indirip kurmanız yeterli; eski sürümün üzerine kurulur, ayarlar korunur.

## Dosya açma
- Uygulamada **📂** düğmesi, ya da
- WhatsApp, e-posta veya dosya yöneticisinde STEP/DXF dosyasına dokunup **CAD Görüntüleyici**'yi seçin.
- Son açılan dosyalar başlangıç ekranında listelenir.

## Ekran kontrolü
| Hareket | 3D model (STEP) | 2D çizim (DXF) |
|---|---|---|
| Tek parmak sürükle | Döndür (parmağın altındaki noktanın etrafında) | Kaydır |
| İki parmak sürükle | Kaydır (dönmez) | Kaydır |
| İki parmak sıkıştır/aç | Parmakların ortasına doğru yakınlaştır | Aynı |
| Çift dokunma | Parçaya odaklan / boşlukta tümünü sığdır | Yakınlaştır |
| Dokunma | Parçayı seç | Çizgi/daire bilgisi |
| Uzun basma | Parça menüsü | Katman menüsü |

## Özellikler
- **Montaj ağacı (☰):** parçaları gizle/göster (● / ◌), ara, uzun basınca menü.
- **Yeni sekmede aç:** parça veya alt montajı ayrı sekmede, tek başına inceleyin.
- **Saydam mod (◐):** seçtiğiniz parçalar net, diğerleri saydam görünür. Dokunarak net/saydam arasında değiştirin.
- **Ölç (📏):**
  - Tek seçim: çap, yarıçap, kenar uzunluğu, yay açısı, yüzey alanı, nokta koordinatı
  - İki seçim: en kısa mesafe ve **ΔX / ΔY / ΔZ**, paralel yüzeyler arası dik mesafe, açı, merkezler arası mesafe
  - Filtre: Otomatik / Nokta / Kenar / Yüzey. Nokta filtresi daire merkezlerini de yakalar.
  - 📌 ile tek ölçüyü ekrana sabitleyebilir, 📋 ile listeyi görebilirsiniz.
  - Ölçüler gerçek CAD geometrisinden hesaplanır, ekran mesh'inden tahmin edilmez.
- **Kesit (✂):** X/Y/Z düzlemiyle kesip içini görün, kaydırıcıyla konumu değiştirin.
- **Görünüm (◧):** Ön, arka, üst, alt, sağ, sol, izometrik ve ortografik izdüşüm.
- **Özellikler:** dış ölçüler (montaj ve parça ekseninde), hacim, alan, ağırlık merkezi, malzemeye göre ağırlık.
- **Parça listesi (ⓘ → Parça listesi):** hangi parçadan kaç adet olduğunu gösterir.
- **Ekran görüntüsü (⋮):** ölçü etiketleriyle birlikte galeriye kaydeder ve paylaşır.
- **Ayarlar (⋮):** döndürme modu (döner tabla / serbest), yukarı eksen (Y / Z), kenar çizgileri, iki parmakla çevirme, ondalık basamak, mm / inç.

## Bilinen sınırlamalar
- DWG henüz desteklenmiyor (DXF olarak kaydedip açabilirsiniz).
- Çok büyük montajlarda (100+ MB STEP) ilk açılış bir dakikayı geçebilir.

## Teknik
- Çekirdek: C++ ve [Open CASCADE Technology 7.8.1](https://dev.opencascade.org) (LGPL 2.1)
- Arayüz: Kotlin, OpenGL ES 3.0
- Her değişiklikte GitHub Actions APK'yı derler, Android emülatöründe otomatik testleri çalıştırır ve yeni sürümü yayınlar.
