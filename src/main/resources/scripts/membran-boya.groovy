/**
 * Membran Boya (HER2) - Tek Tıkla HER2 / Membran İHK Skorlaması
 * ---------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 * Atölye için "hızlı deneme" betiği. Seçilen anotasyon içinde HER2 (veya
 * E-kadherin, β-katenin gibi başka bir membran İHK boyamasını) betimsel
 * olarak ölçer; klinik tanısal kategori üretmez.
 *
 * BİRİNCİL METRİK — PİKSEL BAZLI H-SCORE + MEMBRAN BAĞLANTILILIĞI (Python gerekmez):
 *   • Piksel bazlı H-score (0–300): DAB OD üzerinden alan ağırlıklı özet.
 *     Eşikler: 0.10 / 0.30 / 0.60 OD (atölye varsayılanı), 0.05 H OD maskesi.
 *   • Membran bağlantılılık indeksi (0–1, Brügmann 2012 esinli): DAB > m1
 *     maskesinin Zhang-Suen iskeleti ve bağlı segment uzunluğu AUC değeri.
 *
 * İKİNCİL METRİK — HÜCRE BAZLI 24 SEKTÖRLÜ AÇISAL MEMBRAN PROFİLİ:
 *   Dedektör sırası (Otomatik):
 *     1. InstanSeg (brightfield_nuclei) → Voronoi sınırlı hücre genişletme
 *     2. Cellpose (cpsam: doğal RGB; cyto3/cyto2: sabit OD ölçekli, çift genişletme yok)
 *     3. WatershedCellMembraneDetection (limitExpansionByNucleusSize=true)
 *   Her hücrede 24 açısal sektör (15°) üzerinden:
 *     • Membrane: Completeness (%)
 *     • Membrane: Max Contiguous Arc (deg)
 *     • Membrane: Stained-Arc DAB OD (boyanan arkta; sıfır seyreltmesiz)
 *     • Membrane: Normalized Membrane Ratio (NMR = Mem / (Mem + Cyto))
 *     • Membrane: Composite Index (0-20, Tuominen 2012 esinli)
 *   Betimsel sınıflar: Unstained / Incomplete / Faint / Complete-Mod / Complete-Strong.
 *
 * KULLANIM:
 *   1. HER2 İHK lamını açın
 *   2. Image type → "Brightfield (H-DAB)" olduğundan emin olun
 *   3. [R] tuşu → TÜMÖR (epitel) içeren ~1×1 mm dikdörtgen anotasyon çizin
 *      ve SEÇİN (kenarı sarı görünür)
 *   4. Bu betiği çalıştırın → açılan TEK pencerede "Çalıştır"
 *   5. Pencere açık kalır: eşikleri veya tamlık eşiğini (%) değiştirip
 *      "Eşikleri yeniden uygula (hızlı)" ile hücre tespitini tekrarlamadan güncelleyebilirsiniz
 *
 * KAYNAKLAR:
 *   • Piksel H-score betiği (Sara McArdle): github.com/saramcardle/Image-Analysis-Scripts
 *   • Yöntem makalesi: Ram et al., PLoS One 2021 — doi.org/10.1371/journal.pone.0245638
 *   • Membran bağlantılılığı: Brügmann et al., Breast Cancer Res Treat 2012 — doi.org/10.1007/s10549-011-1514-2
 *   • Tamlık + yoğunluk ayrımı: Tuominen et al., Histopathology 2012 — doi.org/10.1111/j.1365-2559.2011.04142.x
 *   • Sürekli kantifikasyon (QCS): Kapil et al., Sci Rep 2024 — doi.org/10.1038/s41598-024-61957-9
 *   • Normalize Membran Oranı (NMR): Nature Medicine 2026 — doi.org/10.1038/s41591-026-04716-9
 *   • Membran bütünlüğü uyumu: Sode et al., Histopathology 2023 — doi.org/10.1111/his.14877
 *   • Hücre oranı eşikli membranöz örnek (FRα, over HGSC): Grillini et al., Histopathology 2026 — doi.org/10.1111/his.70326
 */

import qupath.fx.dialogs.Dialogs
import qupath.lib.scripting.QP
import qupath.lib.objects.PathAnnotationObject
import qupath.lib.objects.classes.PathClass
import qupath.lib.regions.ImageRegion
import qupath.opencv.ml.pixel.PixelClassifierTools
import qupath.opencv.ml.pixel.PixelClassifiers
import qupath.opencv.ops.ImageOp
import qupath.opencv.ops.ImageOps
import qupath.opencv.tools.OpenCVTools
import org.bytedeco.opencv.global.opencv_core
import org.bytedeco.opencv.opencv_core.Mat
import groovy.transform.CompileStatic

def isHeadless = qupath.lib.gui.QuPathGUI.getInstance() == null
// Hücreleri değiştirme sorusu: varsayılan seçim "dokunma"dır — Enter/Tamam hiçbir şeyi değiştirmez.
// (Evet/Hayır penceresinde Enter "Evet" anlamına gelir; bu yüzden seçim penceresi kullanılır.)
def confirmReplaceCells = { String title, String body ->
    String keepOpt = workshopText('script.665d4074c4fe', 'Mevcut hücrelere dokunma — tespiti çalıştırma (varsayılan)')
    String replaceOpt = workshopText('script.6b4af35c53fe', 'Mevcut hücreleri değiştir — tespiti çalıştır')
    def ask = { -> qupath.fx.dialogs.Dialogs.showChoiceDialog(title, body, [keepOpt, replaceOpt], keepOpt) }
    if (javafx.application.Platform.isFxApplicationThread()) return ask() == replaceOpt
    def picked = new java.util.concurrent.atomic.AtomicReference(null)
    def latch = new java.util.concurrent.CountDownLatch(1)
    javafx.application.Platform.runLater {
        try { picked.set(ask()) } finally { latch.countDown() }
    }
    latch.await()
    return picked.get() == replaceOpt
}

// --- Atölye ayarları: eklenti yüklüyse oku, yoksa atölye varsayılanı kullanılır ---
def __wpClass = { -> try { Class.forName('io.github.sbalci.qupath.workshop.WorkshopPrefs') } catch (Throwable t) { null } }
def __wpCall  = { String m, Class[] sig, Object[] args, Object dflt ->
    def c = __wpClass(); if (c == null) return dflt
    try { c.getMethod(m, sig).invoke(null, args) } catch (Throwable t) { dflt }
}
def atolyeD = { String k, double  d -> (double)  __wpCall('dbl',  [String.class, double.class]  as Class[], [k, d] as Object[], d) }
def atolyeS = { String k, String  d -> (String)  __wpCall('str',  [String.class, String.class]  as Class[], [k, d] as Object[], d) }
def atolyeI = { String k, int     d -> (int)     __wpCall('intg', [String.class, int.class]     as Class[], [k, d] as Object[], d) }
def atolyeB = { String k, boolean d -> (boolean) __wpCall('bool', [String.class, boolean.class] as Class[], [k, d] as Object[], d) }

// ──────────────────────────────────────────────────────────────
// 1) Ön kontroller
// ──────────────────────────────────────────────────────────────
def imageData = QP.getCurrentImageData()
if (imageData == null) {
    Dialogs.showErrorMessage(
        workshopText('script.b4c901dc184b', "Görüntü açık değil"),
        workshopText('script.435f3efdc52c', "Önce bir HER2 İHK lamı açın, sonra bu betiği tekrar çalıştırın.")
    )
    return
}

// Image type kontrolü (Brightfield (H-DAB) zorunlu — DAB ayrımı için).
// Modal pencere yerine: pencere her zaman açılır; tip yanlışsa kullanıcı
// pencere içinde tek tıkla "Brightfield (H-DAB)" olarak ayarlayabilir.
def imageTypeOk = { ->
    def curImg = QP.getCurrentImageData() ?: imageData
    def n = (curImg.getImageType()?.toString() ?: "")
        .toUpperCase(java.util.Locale.ROOT).replaceAll('[^A-Z0-9]+', '_')
    n.contains('H_DAB')
}
def imageTypeGuidance = { ->
    def curImg = QP.getCurrentImageData() ?: imageData
    workshopText('script.415a5e83cd58', 'Bu lam \'Brightfield (H-DAB)\' olarak ayarlı değil.\n') +
    String.format(java.util.Locale.US, workshopText('script.a53dc88cdb8c', 'Şu anki tip: %s\n\n'), curImg.getImageType()?.toString() ?: '') +
    workshopText('script.c92b22ac3c2b', 'Çözüm:\n') +
    workshopText('script.dd4d6557261d', '  • Penceredeki "Görüntü tipini \'Brightfield (H-DAB)\' olarak ayarla" düğmesine tıklayın, VEYA\n') +
    workshopText('script.e3cf68f1032b', '  1. Image panelini açın (sol-üst)\n') +
    workshopText('script.a1477e685c9d', '  2. \'Image type\' → \'Brightfield (H-DAB)\' seçin (DAB ayrımı için gerekli)\n') +
    workshopText('script.1b9856c27353', '  3. Yukarıdaki \'Çalıştır\' düğmesine tekrar basın')
}

// "Hematoxylin OD" kanalı yalnızca H-DAB boya vektörleri ayarlanmışsa görünür.
// Evet/Hayır sorusu — betik FX iş parçacığında da, betik iş parçacığında da çalışabilir.
def askYesNo = { String title, String body ->
    if (javafx.application.Platform.isFxApplicationThread()) return Dialogs.showConfirmDialog(title, body)
    def answer = new java.util.concurrent.atomic.AtomicBoolean(false)
    def latch = new java.util.concurrent.CountDownLatch(1)
    javafx.application.Platform.runLater {
        try { answer.set(Dialogs.showConfirmDialog(title, body)) } finally { latch.countDown() }
    }
    latch.await()
    return answer.get()
}
// Başsız kipte soru sorulamaz: açık bağımsız değişken gerekir (ör. -a boya=varsayilan).
def headlessArg = { String key ->
    def list = []
    try { if (binding.hasVariable('args')) { def a = binding.getVariable('args'); if (a != null) list = (a as List) } } catch (Throwable ignore) {}
    def found = null
    list.each { a -> def s = a?.toString() ?: ''; int i = s.indexOf('='); if (i > 0 && s.substring(0, i).trim() == key) found = s.substring(i + 1).trim().toLowerCase(java.util.Locale.ROOT) }
    return found
}

// Varsayılan H-DAB vektörlerini uygulamak lamın MEVCUT boya vektörlerini değiştirir: SORULUR, sessizce yapılmaz.
if (imageTypeOk()) {
    def stains = imageData.getColorDeconvolutionStains()
    def hasHematoxylin = false
    if (stains != null) {
        for (int i = 1; i <= 3; i++) {
            def name = stains.getStain(i)?.getName()?.toLowerCase(java.util.Locale.ROOT)
            if (name != null && name.contains("hematoxylin")) { hasHematoxylin = true; break }
        }
    }
    if (!hasHematoxylin) {
        def stainNames = []
        if (stains != null) { for (int i = 1; i <= 3; i++) { def nm = stains.getStain(i)?.getName(); if (nm) stainNames << nm } }
        String stainList = stainNames.isEmpty() ? workshopText('script.edd17dfa3e74', '(tanımlı boya yok)') : stainNames.join(', ')
        if (isHeadless) {
            if (headlessArg('boya') != 'varsayilan') {
                println String.format(java.util.Locale.US, workshopText('script.e7502113ef47', 'DURDU: görüntü tipi H-DAB ama "Hematoxylin" adlı boya yok (tanımlı boyalar: %s). Hiçbir şey değiştirilmedi. Varsayılan H-DAB boya vektörlerinin uygulanmasını (mevcut vektörlerin değişmesini) kabul ediyorsanız -a boya=varsayilan ile yeniden çalıştırın.'), stainList)
                return
            }
        } else if (!askYesNo(workshopText('script.9d995633289c', 'Boya vektörleri değişecek'), String.format(java.util.Locale.US, workshopText('script.fcd4e17529fd', 'Bu lamın görüntü tipi Brightfield (H-DAB), ancak "Hematoxylin" adlı bir boya tanımlı değil.\nTanımlı boyalar: %s\n\nBu araç Hematoxylin ve DAB kanallarına ihtiyaç duyar. Devam etmek için QuPath\'in varsayılan H-DAB boya vektörleri uygulanmalıdır. Bu işlem lamın MEVCUT boya vektörlerini DEĞİŞTİRİR; kendiniz tahmin ettiğiniz vektörler varsa kaybolur.\n\nVarsayılan H-DAB boya vektörleri uygulansın mı?\n\n"Hayır" derseniz hiçbir şey değiştirilmez ve araç açılmaz.'), stainList))) {
            Dialogs.showMessageDialog(workshopText('script.9d995633289c', 'Boya vektörleri değişecek'), workshopText('script.e9d070cff4f1', 'Hiçbir şey değiştirilmedi. Aracı kullanmak için boya vektörlerini kendiniz ayarlayın: Extensions → Atölye → Yardımcılar → Boya ve renk → Boya vektörleri sihirbazı. Boyalardan birinin adı "Hematoxylin" olmalıdır. Sonra bu aracı yeniden çalıştırın.'))
            return
        }
        println "⚠ H-DAB boya vektörleri: kullanıcı onayıyla BRIGHTFIELD_H_DAB varsayılanı uygulanıyor."
        QP.setImageType('BRIGHTFIELD_H_DAB')
    }
}

// ──────────────────────────────────────────────────────────────
// Boya vektörü önerisi + tek tıklamalı tahmin (tüm DAB-OD modüllerinde aynı blok).
//   • Aktif vektörler QuPath VARSAYILANI ise uyarır: kantitatif ölçümden önce bu
//     lamdan tahmin etmeyi önerir (eşikler mutlak DAB OD; yanlış vektör skoru kaydırır).
//   • "Tamam" → SEÇİLİ alan anotasyonundan tahmin edip uygular (Boya vektörleri
//     sihirbazı ile aynı yöntem). "İptal" → yine de devam. Kalibre görünüyorsa sessiz geçer.
// ──────────────────────────────────────────────────────────────
double SV_TOL = 0.02d
double[] SV_DEF_HEMA = [0.651d, 0.701d, 0.290d] as double[]
double[] SV_DEF_DAB  = [0.269d, 0.568d, 0.776d] as double[]
try {
    def svEnum = Class.forName('qupath.lib.color.ColorDeconvolutionStains$DefaultColorDeconvolutionStains')
    def svDab = Class.forName('qupath.lib.color.ColorDeconvolutionStains')
                     .getMethod('makeDefaultColorDeconvolutionStains', svEnum)
                     .invoke(null, Enum.valueOf(svEnum, 'H_DAB'))
    SV_DEF_HEMA = [svDab.getStain(1).getRed(), svDab.getStain(1).getGreen(), svDab.getStain(1).getBlue()] as double[]
    SV_DEF_DAB  = [svDab.getStain(2).getRed(), svDab.getStain(2).getGreen(), svDab.getStain(2).getBlue()] as double[]
} catch (Throwable svIgnore) { /* tablo değerleri kullanılır */ }
def svVecOf = { s -> [s.getRed() as double, s.getGreen() as double, s.getBlue() as double] as double[] }
def svClose = { double[] a, double[] b ->
    Math.abs(a[0] - b[0]) <= SV_TOL && Math.abs(a[1] - b[1]) <= SV_TOL && Math.abs(a[2] - b[2]) <= SV_TOL
}
// ImageRegion can round a negative fractional origin to zero. Reject invalid
// samples before conversion, since clipping would change the measured area.
def checkedImageRegion = { imageServer, sampleROI ->
    double x = sampleROI.getBoundsX()
    double y = sampleROI.getBoundsY()
    double w = sampleROI.getBoundsWidth()
    double h = sampleROI.getBoundsHeight()
    int z = sampleROI.getZ()
    int t = sampleROI.getT()
    if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(w) || !Double.isFinite(h) ||
            x < 0 || y < 0 || w <= 0 || h <= 0 ||
            x + w > imageServer.getWidth() || y + h > imageServer.getHeight() ||
            z < 0 || z >= imageServer.nZSlices() || t < 0 || t >= imageServer.nTimepoints())
        return null
    return qupath.lib.regions.ImageRegion.createInstance(sampleROI)
}
def suggestStainVectors = { ->
    def svId = QP.getCurrentImageData()
    if (svId == null) return
    def svStains = svId.getColorDeconvolutionStains()
    if (svStains == null) return
    def svS2 = (svStains.getStain(2)?.getName() ?: '').toLowerCase(java.util.Locale.ROOT)
    if (!svS2.contains('dab')) return
    boolean svDefault = svClose(svVecOf(svStains.getStain(1)), SV_DEF_HEMA) &&
                        svClose(svVecOf(svStains.getStain(2)), SV_DEF_DAB)
    if (!svDefault) { println '✓ Boya vektörleri bu lamdan tahmin/kalibre edilmiş görünüyor.'; return }
    def svMsg =
        workshopText('script.f3f75b6ee2d7', '⚠ Boya vektörleri QuPath VARSAYILANI görünüyor — bu lamdan tahmin EDİLMEMİŞ.\n\n') +
        workshopText('script.0236cb297d65', 'Eşikler mutlak DAB OD üzerinden çalışır; doğru vektör olmadan skorlar kayar.\n') +
        workshopText('script.06d512ead76b', 'Tarayıcı/boyama partisi başına bir kez tahmin yeterlidir.\n\n') +
        workshopText('script.41b8026c8dbe', 'Şimdi SEÇİLİ alandan tahmin edilsin mi?\n') +
        workshopText('script.61c29a66c32b', '(İki boya + biraz arka plan içeren temsilî bir alan anotasyonu seçili olmalı.)\n\n') +
        workshopText('script.e6ac9add601c', '[Tamam] = tahmin et ve uygula      [İptal] = yine de devam et')
    if (isHeadless) { println svMsg; return }
    if (!qupath.fx.dialogs.Dialogs.showConfirmDialog(workshopText('script.cb5b26abe800', 'Boya vektörleri — öneri'), svMsg)) return
    def svSel = QP.getSelectedObjects().findAll { it.hasROI() && it.getROI().isArea() }
    if (svSel.isEmpty()) {
        qupath.fx.dialogs.Dialogs.showWarningNotification(workshopText('script.c1cc09de3ac8', 'Boya vektörleri'),
            workshopText('script.525b4898d046', 'Önce iki boya + biraz arka plan içeren temsilî bir alan anotasyonu çizip SEÇİN, sonra tekrar deneyin.'))
        return
    }
    try {
        def svRoi = svSel[0].getROI()
        def svServer = svId.getServer()
        def svRegion = checkedImageRegion(svServer, svRoi)
        if (svRegion == null)
            throw new IllegalArgumentException(workshopText('script.f14ef1da87e7', 'Görüntü düzlemi içinde geçerli bir alan seçin. Piksel okunmadı.'))
        double svPix = (svRoi.getBoundsWidth() as double) * (svRoi.getBoundsHeight() as double)
        double svDown = Math.max(1.0d, Math.sqrt(svPix / 16_000_000d))
        def svImg = svServer.readRegion(
            qupath.lib.regions.RegionRequest.createInstance(svServer.getPath(), svDown, svRegion))
        def svOld = svId.getColorDeconvolutionStains()
        def svNew = qupath.lib.analysis.algorithms.EstimateStainVectors.estimateStains(
            svImg, svOld, 0.05d, 1.0d, 1.0d, true)
        svId.setColorDeconvolutionStains(svNew.changeName('Bölgeden tahmin (Atölye)'))
        javafx.application.Platform.runLater {
            try { qupath.lib.gui.QuPathGUI.getInstance()?.getViewer()?.repaintEntireImage() } catch (Throwable svR) { }
        }
        qupath.fx.dialogs.Dialogs.showMessageDialog(workshopText('script.c1cc09de3ac8', 'Boya vektörleri'),
            workshopText('script.4e0fe0741a03', 'Vektörler seçili bölgeden tahmin edilip uygulandı. Modülü şimdi çalıştırabilirsiniz.'))
    } catch (Throwable svErr) {
        qupath.fx.dialogs.Dialogs.showMessageDialog(workshopText('script.c1cc09de3ac8', 'Boya vektörleri'),
            workshopText('script.c0b06389df5e', 'Tahmin yapılamadı: ') + (svErr.getMessage() ?: svErr.getClass().getSimpleName()))
    }
}
if (QP.getSelectedObject() instanceof PathAnnotationObject && QP.getSelectedObject().getROI()?.isArea()) {
    suggestStainVectors()
}

// ──────────────────────────────────────────────────────────────
// Dedektör algılama (InstanSeg + BIOP Cellpose)
// ──────────────────────────────────────────────────────────────
def cellposeHere = false
try {
    Class.forName('qupath.ext.biop.cellpose.Cellpose2D', false, this.class.classLoader)
    cellposeHere = true
} catch (Throwable ignored) { /* not installed */ }

def instansegHere = false
try {
    Class.forName('qupath.ext.instanseg.core.InstanSeg', false, this.class.classLoader)
    instansegHere = true
} catch (Throwable ignored) { /* not installed */ }

def instansegPrefs = java.util.prefs.Preferences.userRoot().node('/qupath/atolye/instanseg')
def isValidInstanSegDir = { String dir ->
    if (dir == null || dir.trim().isEmpty()) return false
    try {
        return qupath.ext.instanseg.core.InstanSegModel.isValidModel(java.nio.file.Paths.get(dir.trim()))
    } catch (Throwable ignored) {
        def d = new java.io.File(dir.trim())
        return d.isDirectory() && new java.io.File(d, 'instanseg.pt').exists() && new java.io.File(d, 'rdf.yaml').exists()
    }
}

// GUI kontrollerinden runDetection içine güvenli aktarım (imza geriye dönük korunur).
def completenessCutoffRef = new java.util.concurrent.atomic.AtomicReference<Double>(
    Double.valueOf(atolyeD('atolye.membraneCompletenessPct', 75.0))
)
def detectorModeRef = new java.util.concurrent.atomic.AtomicReference<String>('auto')

// ──────────────────────────────────────────────────────────────
// 2) Tespit + sonuç toplama tek yerde — pencere kapanmadan tekrar
//    (eşikleri değiştirip) çağrılabilir.
//    Parametreler:
//      m1/m2/m3   — membran sektör/hücre DAB OD eşikleri (1+/2+/3+)
//      pd1/pd2/pd3 — piksel DAB OD eşikleri (1+/2+/3+)
//      ph          — piksel Hematoxylin maskesi OD eşiği
//    Dönüş: [ok:true, text:<sonuç dizisi>] | [ok:false, error:<mesaj>]
// ──────────────────────────────────────────────────────────────
def runDetection = { double m1, double m2, double m3, double pd1, double pd2, double pd3, double ph, boolean reuseCells = false ->
    if (!(m1 < m2 && m2 < m3) || !(pd1 < pd2 && pd2 < pd3))
        return [ok:false, error:workshopText('script.80e3c67757b9', 'Eşik sırası hatalı: 1+ < 2+ < 3+ olmalıdır.')]
    if (!imageTypeOk())
        return [ok:false, error: imageTypeGuidance(), imageTypeIssue:true]

    def selected = QP.getSelectedObject()
    if (selected == null || !(selected instanceof PathAnnotationObject))
        return [ok:false, error:workshopText('script.750d3c68cdb1', 'Önce bir TÜMÖR (epitel) bölgesini anotasyonla çevreleyip SEÇİN (kenarı sarı görünür).')]

    def targetAnnotation = selected

    def existingDetections = targetAnnotation.getChildObjects().findAll { it.isDetection() }
    if (reuseCells) {
        if (existingDetections.isEmpty())
            return [ok:false, error:workshopText('script.27bd1bf32d02', 'Bu anotasyonda hücre tespiti yok. Önce "Çalıştır" ile tespit yapın, sonra "Eşikleri yeniden uygula (hızlı)" kullanın.')]
    } else if (!existingDetections.isEmpty()) {
        // RE-RUN SAFETY: mevcut child detections temizle (birikim önlenir)
        QP.removeObjects(existingDetections, false)
    }

    // ── 4a) Piksel bazlı H-score — BİRİNCİL, her zaman çalışır ──
    //        (Ram et al. PLoS One 2021 / Sara McArdle)
    //        Hücre tespitinden tamamen bağımsız. Annotation içindeki her pikseli
    //        DAB OD'ye göre 0/1+/2+/3+ olarak sınıflar; bir Hematoxylin maskesi ile
    //        boyasız boş alanlar dışlanır. Sonuç: alan ağırlıklı H-score (0–300).
    println "─────────────────────────────────────"
    println "Membran Boya (HER2) - HER2 / Membran İHK"
    println "─────────────────────────────────────"
    println "Piksel bazlı H-score hesaplanıyor (birincil)..."

    def pixT0 = System.currentTimeMillis()
    def pixDABthresholds = [pd1, pd2, pd3] as double[]   // 1+, 2+, 3+ DAB OD
    double pixHthreshold = ph

    def imgData  = QP.getCurrentImageData()
    if (imgData == null)
        return [ok:false, error:workshopText('script.9afad86282e0', 'Açık görüntü bulunamadı.')]
    def cal      = imgData.getServer().getPixelCalibration()
    def pixStains = imgData.getColorDeconvolutionStains()
    if (pixStains == null)
        return [ok:false, error: imageTypeGuidance(), imageTypeIssue:true]
    double pixScale = atolyeD('atolye.pixScale', 1.0)

    def op = ImageOps.buildImageDataOp().appendOps(
        ImageOps.Channels.deconvolve(pixStains),
        ImageOps.Channels.extract(0, 1),   // H=0, DAB=1
        new HScoreThresholdOp()
            .lowThreshold((double) pixDABthresholds[0])
            .mediumThreshold((double) pixDABthresholds[1])
            .highThreshold((double) pixDABthresholds[2])
            .minStainThreshold(pixHthreshold)
    )

    def pixClassMap = [
        255: PathClass.getInstance("Ignore*"),
          0: PathClass.getInstance("Pixel-Negative"),
          1: PathClass.getInstance("Pixel-1+"),
          2: PathClass.getInstance("Pixel-2+"),
          3: PathClass.getInstance("Pixel-3+")
    ]

    def pixClassifier = PixelClassifiers.createClassifier(op, cal.createScaledInstance(pixScale, pixScale), pixClassMap)
    def pixServer     = PixelClassifierTools.createPixelClassificationServer(imgData, pixClassifier)
    def pixManager    = PixelClassifierTools.createMeasurementManager(pixServer)
    def pixPrefix     = "H-score-px"

    // Pre-fetch tiles (parallel) to speed up large annotations
    def roi    = targetAnnotation.getROI()
    def region = ImageRegion.createInstance(roi)
    def tiles  = pixServer.getTileRequestManager().getAllTileRequests()
        .findAll { t -> t.getRegionRequest().intersects(region) }
    tiles.parallelStream().forEach { t -> pixServer.readRegion(t.getRegionRequest()) }

    PixelClassifierTools.addMeasurements([targetAnnotation], pixManager, pixPrefix)
    // Piksel sınıflandırma sunucusunu kapat (tekrar çalıştırmalarda tile önbelleği sızmasın).
    try { pixServer.close() } catch (Throwable ignored) {}

    boolean pixCalibrated = cal.hasPixelSizeMicrons()
    def pxRead = { String clsName ->
        def v = targetAnnotation.measurements["${pixPrefix}: ${clsName} area µm^2"]
        if (v == null) v = targetAnnotation.measurements["${pixPrefix}: ${clsName} area px^2"]
        return (v ?: 0.0) as double
    }
    def pxArea1   = pxRead("Pixel-1+")
    def pxArea2   = pxRead("Pixel-2+")
    def pxArea3   = pxRead("Pixel-3+")
    def pxAreaNeg = pxRead("Pixel-Negative")
    def pxAreaDenom = pxArea1 + pxArea2 + pxArea3 + pxAreaNeg
    def pxPct1    = pxAreaDenom > 0 ? 100.0 * pxArea1   / pxAreaDenom : 0.0
    def pxPct2    = pxAreaDenom > 0 ? 100.0 * pxArea2   / pxAreaDenom : 0.0
    def pxPct3    = pxAreaDenom > 0 ? 100.0 * pxArea3   / pxAreaDenom : 0.0
    def pxPctNeg  = pxAreaDenom > 0 ? 100.0 * pxAreaNeg / pxAreaDenom : 0.0
    def pixelHScore = pxPct1 * 1 + pxPct2 * 2 + pxPct3 * 3
    targetAnnotation.measurements['Pixelwise H-score'] = pixelHScore

    def pixElapsed = (System.currentTimeMillis() - pixT0) / 1000.0

    // ROI alanı ve büyük-ROI uyarısı
    // Piksel boyutu yoksa alan NaN olur — birincil piksel H-score'u kalibrasyon
    // gerektirmez ("area px^2" okunur), bu yüzden betiği durdurmayız; yalnızca
    // alanı "kalibre değil" gösterir ve büyük-ROI uyarısını atlarız.
    double areaMm2 = pixCalibrated
        ? targetAnnotation.getROI().getScaledArea(cal.getPixelWidthMicrons(), cal.getPixelHeightMicrons()) / 1e6
        : Double.NaN
    double LARGE_ROI_MM2 = 25.0  // sezgisel; kalibre değil
    def roiWarnStr = (pixCalibrated && areaMm2 > LARGE_ROI_MM2)
        ? String.format(java.util.Locale.US, workshopText('script.a76b466ece5a', '\n⚠ Büyük ROI uyarısı: seçili alan %s mm²'), String.format(java.util.Locale.US, '%.1f', areaMm2)) +
          String.format(java.util.Locale.US, workshopText('script.a215fa0d97cc', ' (eşik %s mm²).\n'), String.format(java.util.Locale.US, '%.0f', LARGE_ROI_MM2)) +
          workshopText('script.d861211dd85d', '  Stroma içeren büyük alanlar piksel H-score\'u seyreltebilir.\n') +
          workshopText('script.537b7b7f4b99', '  Daha güvenilir sonuç için yalnızca tümör (epitel) bölgesini seçin.\n')
        : ""

    println "  Piksel H-score: ${String.format(java.util.Locale.US, '%.0f', pixelHScore)} / 300  (süre: ${String.format(java.util.Locale.US, '%.1f', pixElapsed)} sn)"

    // ── 4a-ek) Tek-okumalık dekonvole DAB OD tamponu + iskelet bağlantılılığı ──
    float[] dabBuf = null
    boolean[] roiMask = null
    int bufW = 0, bufH = 0
    double bufOriginX = 0.0d, bufOriginY = 0.0d, bufDs = 1.0d
    double bufUmPerPx = pixCalibrated ? cal.getAveragedPixelSizeMicrons() : 0.5d
    double connIndex = Double.NaN
    double skelDensityMmPerMm2 = Double.NaN
    boolean dabTileOk = false
    double completenessCutoff = completenessCutoffRef.get() != null
        ? completenessCutoffRef.get().doubleValue()
        : atolyeD('atolye.membraneCompletenessPct', 75.0)
    String requestedDetector = detectorModeRef.get() ?: 'auto'

    def dabServer = null
    try {
        dabServer = new qupath.lib.images.servers.TransformedServerBuilder(imgData.getServer())
            .deconvolveStains(pixStains, 2)
            .build()
        def safeRegion = checkedImageRegion(dabServer, roi)
        if (safeRegion != null) {
            double targetDs = pixCalibrated ? Math.max(1.0d, 0.5d / cal.getAveragedPixelSizeMicrons()) : 1.0d
            double maxDs = Math.max(1.0d, Math.sqrt(((double) safeRegion.getWidth() * (double) safeRegion.getHeight()) / 16_000_000.0d))
            bufDs = Math.max(targetDs, maxDs)
            bufUmPerPx = (pixCalibrated ? cal.getAveragedPixelSizeMicrons() : 0.5d) * bufDs
            bufOriginX = safeRegion.getX() as double
            bufOriginY = safeRegion.getY() as double
            def dabReq = qupath.lib.regions.RegionRequest.createInstance(dabServer.getPath(), bufDs, safeRegion)
            def dabImg = dabServer.readRegion(dabReq)
            if (dabImg != null) {
                bufW = dabImg.getWidth()
                bufH = dabImg.getHeight()
                dabBuf = new float[bufW * bufH]
                def raster = dabImg.getRaster()
                for (int yy = 0; yy < bufH; yy++) {
                    int rowOff = yy * bufW
                    for (int xx = 0; xx < bufW; xx++) {
                        float v = raster.getSampleFloat(xx, yy, 0)
                        dabBuf[rowOff + xx] = Float.isFinite(v) ? v : 0.0f
                    }
                }
                // ROI poligon maskesi (yalnız seçili anotasyon içindeki pikseller iskelete girer)
                roiMask = new boolean[bufW * bufH]
                def geom = roi.getGeometry()
                if (geom != null && !geom.isEmpty()) {
                    def prepGeom = org.locationtech.jts.geom.prep.PreparedGeometryFactory.prepare(geom)
                    def gf = new org.locationtech.jts.geom.GeometryFactory()
                    // Rasterize polygon onto boolean mask using Java2D Shape when possible (much faster than per-px JTS)
                    try {
                        def maskImg = new java.awt.image.BufferedImage(bufW, bufH, java.awt.image.BufferedImage.TYPE_BYTE_BINARY)
                        def g2 = maskImg.createGraphics()
                        g2.setColor(java.awt.Color.WHITE)
                        g2.translate(-bufOriginX / bufDs, -bufOriginY / bufDs)
                        g2.scale(1.0d / bufDs, 1.0d / bufDs)
                        g2.fill(roi.getShape())
                        g2.dispose()
                        def mr = maskImg.getRaster()
                        for (int yy = 0; yy < bufH; yy++) {
                            int rowOff = yy * bufW
                            for (int xx = 0; xx < bufW; xx++) {
                                roiMask[rowOff + xx] = (mr.getSample(xx, yy, 0) != 0)
                            }
                        }
                    } catch (Throwable maskFallback) {
                        for (int yy = 0; yy < bufH; yy++) {
                            double wy = bufOriginY + (yy + 0.5d) * bufDs
                            int rowOff = yy * bufW
                            for (int xx = 0; xx < bufW; xx++) {
                                double wx = bufOriginX + (xx + 0.5d) * bufDs
                                roiMask[rowOff + xx] = prepGeom.contains(gf.createPoint(new org.locationtech.jts.geom.Coordinate(wx, wy)))
                            }
                        }
                    }
                } else {
                    java.util.Arrays.fill(roiMask, true)
                }
                dabTileOk = true
                def connRes = MembraneConnectivityAnalyzer.compute(dabBuf, roiMask, bufW, bufH, bufUmPerPx, m1, pixCalibrated ? areaMm2 : Double.NaN)
                connIndex = (connRes.connectivity as Number).doubleValue()
                skelDensityMmPerMm2 = (connRes.skeletonDensityMmPerMm2 as Number).doubleValue()
                targetAnnotation.measurements['Membrane: Connectivity Index'] = connIndex
                if (Double.isFinite(skelDensityMmPerMm2)) {
                    targetAnnotation.measurements['Membrane: Skeleton Density (mm/mm^2)'] = skelDensityMmPerMm2
                }
            }
        }
    } catch (Throwable dabErr) {
        println "⚠ DAB bölgesi / bağlantılılık hesaplanamadı: ${dabErr.getMessage() ?: dabErr.getClass().getSimpleName()}"
    } finally {
        if (dabServer != null) {
            try { dabServer.close() } catch (Throwable ignored) {}
        }
    }

    // ── 4b) Hücre bazlı 24 sektörlü açısal membran profili — İKİNCİL, non-blocking ──
    boolean cellBasedOk = true
    String detector = "—"
    int totalCells = 0, nUnstained = 0, nIncomplete = 0, nCompleteMod = 0, nCompleteStrong = 0
    int nCytoEnriched = 0, nStainedWithNmr = 0
    double medianCompleteness = Double.NaN
    double medianMaxArc = Double.NaN
    double medianStainedArcOD = Double.NaN
    double medianNMR = Double.NaN
    double medianComposite = Double.NaN
    double cellElapsed = 0.0
    boolean usedCellposeWholeCell = false

    // Atölye parametreleri (hücre bazlı)
    def cellposeFamily     = atolyeS('atolye.cellposeFamily',       'cyto3')
    def cellposeModel      = atolyeS('atolye.cellposeModel',        'cyto3')
    def cellposeDiameter   = atolyeI('atolye.cellposeDiameter',     25)
    def pixelSize          = atolyeD('atolye.pixelSize',            0.5)
    def cellExpansion      = atolyeD('atolye.cellExpansionNuclear', 5.0)
    def backgroundRadius   = atolyeD('atolye.backgroundRadius',     8.0)
    def sigma              = atolyeD('atolye.sigma',                1.5)
    def detectionThreshold = atolyeD('atolye.detectionThreshold',   0.1)
    def minArea            = atolyeD('atolye.minArea',              10.0)
    def warnCount          = atolyeI('atolye.warnGenericCount',     200)

    try {
        def t0 = System.currentTimeMillis()
        if (reuseCells) {
            detector = workshopText('script.1b1b94bb4406', 'Mevcut hücreler (yeniden sınıflandırıldı)')
        } else {
            QP.selectObjects(targetAnnotation)

            def runWatershedFallback = {
                QP.runPlugin(
                    'qupath.imagej.detect.cells.WatershedCellMembraneDetection',
                    '{' +
                        '"detectionImageBrightfield":"Hematoxylin OD",' +
                        "\"requestedPixelSizeMicrons\":${pixelSize}," +
                        "\"backgroundRadiusMicrons\":${backgroundRadius}," +
                        '"medianRadiusMicrons":0.0,' +
                        "\"sigmaMicrons\":${sigma}," +
                        "\"minAreaMicrons\":${minArea}," +
                        '"maxAreaMicrons":1000.0,' +
                        "\"threshold\":${detectionThreshold}," +
                        '"maxBackground":2.0,' +
                        '"watershedPostProcess":true,' +
                        '"excludeDAB":true,' +
                        "\"cellExpansionMicrons\":${cellExpansion}," +
                        '"limitExpansionByNucleusSize":true,' +
                        '"includeNuclei":true,' +
                        '"smoothBoundaries":false,' +
                        '"makeMeasurements":true' +
                    '}'
                )
            }

            def clearPartialDetections = {
                def partial = targetAnnotation.getChildObjects().findAll { it.isDetection() }
                if (!partial.isEmpty()) {
                    QP.removeObjects(partial, true)
                }
            }

            boolean detected = false
            String instModelDir = (instansegPrefs.get('modelDir', '') ?: '').trim()
            String instDevice = (instansegPrefs.get('device', 'cpu') ?: 'cpu').trim()
            boolean tryInstanSeg = (requestedDetector == 'auto' || requestedDetector == 'instanseg') &&
                instansegHere && isValidInstanSegDir(instModelDir)
            boolean tryCellpose = (requestedDetector == 'auto' || requestedDetector == 'cellpose') && cellposeHere

            // 1) InstanSeg (brightfield_nuclei) → Voronoi-constrained cell expansion (Python gerekmez)
            if (!detected && tryInstanSeg) {
                try {
                    detector = workshopText('script.3bd4f8236802', 'InstanSeg (brightfield_nuclei + Voronoi)')
                    println "Hücre bazlı tespit başlatılıyor: ${detector}"
                    int nThreads = Math.max(1, Runtime.getRuntime().availableProcessors() - 1)
                    def instBuilder = qupath.ext.instanseg.core.InstanSeg.builder()
                        .modelPath(instModelDir)
                        .device(instDevice)
                        .nThreads(nThreads)
                        .outputDetections()
                        .makeMeasurements(false)
                    try { instBuilder = instBuilder.allInputChannels() } catch (Throwable ignored) {}
                    instBuilder.build().detectObjects(imgData, [targetAnnotation])
                    def nucs = targetAnnotation.getChildObjects().findAll { it.isDetection() }
                    if (!nucs.isEmpty()) {
                        double umPx = pixCalibrated ? cal.getAveragedPixelSizeMicrons() : 0.5d
                        double expPx = cellExpansion / Math.max(umPx, 1e-6d)
                        def expandedCells = qupath.lib.objects.CellTools.detectionsToCells(nucs, expPx, 1.5d)
                        targetAnnotation.removePathObjects(nucs)
                        targetAnnotation.addChildObjects(expandedCells)
                        try {
                            qupath.lib.analysis.features.ObjectMeasurements.addShapeMeasurements(
                                expandedCells, cal,
                                qupath.lib.analysis.features.ObjectMeasurements.ShapeFeatures.values()
                            )
                        } catch (Throwable shapeIgnored) {}
                        detected = true
                    } else {
                        println workshopText('script.91ac886bf295', '⚠ InstanSeg çalıştırılamadı; yedek dedektöre düşülüyor.')
                    }
                } catch (Throwable instErr) {
                    def reason = instErr.getMessage() ?: instErr.getClass().getSimpleName()
                    println workshopText('script.91ac886bf295', '⚠ InstanSeg çalıştırılamadı; yedek dedektöre düşülüyor.') + " (${reason})"
                    clearPartialDetections()
                }
            }

            // 2) Cellpose (düzeltilmiş: cpsam doğal RGB; cyto3/cyto2 sabit OD ölçeği; tam hücrede çift genişletme yok)
            if (!detected && tryCellpose) {
                boolean isCpsam = (cellposeFamily == 'cpsam')
                boolean isNuclearModel = (!isCpsam && cellposeModel == 'nuclei')
                String modelToUse = isCpsam ? 'cpsam' : cellposeModel
                String expansionLine = isNuclearModel ? ".cellExpansion(${cellExpansion})" : "// whole-cell mask: no double cellExpansion"
                String envLine = isCpsam ? ".useCellposeSAM()" : ""
                String preprocBlock
                if (isCpsam) {
                    // Cellpose-SAM: doğal RGB giriş, global percentile stretching yok (HER2-0 gürültüsü şişirilmez).
                    preprocBlock = ""
                } else {
                    // cyto3/cyto2: deconvolve + DAB(1), H(0) + sabit fiziksel OD ölçeği [0, 1.5] → [0, 1].
                    preprocBlock = """
                        .preprocess(
                            ImageOps.Channels.deconvolve(stainVectors),
                            ImageOps.Channels.extract(1, 0),
                            ImageOps.Core.clip(0.0, 1.5),
                            ImageOps.Core.divide(1.5)
                        )
                        .cellposeChannels(1, 2)"""
                }
                detector = isCpsam
                    ? workshopText('script.31ea0833a815', 'Cellpose-SAM (cpsam, doğal RGB)')
                    : (isNuclearModel
                        ? workshopText('script.1e6995e8f3a0', 'Cellpose (nuclei + sınırlı genişletme)')
                        : workshopText('script.33e7b3cf966d', 'Cellpose (sabit OD ölçeği)'))
                usedCellposeWholeCell = !isNuclearModel
                println "Hücre bazlı tespit başlatılıyor: ${detector}"

                def innerScript = """
                    import qupath.ext.biop.cellpose.Cellpose2D
                    import qupath.lib.scripting.QP
                    import qupath.opencv.ops.ImageOps

                    def stainVectors = QP.getCurrentImageData().getColorDeconvolutionStains()

                    def cellpose = Cellpose2D.builder("${modelToUse}")
                        ${envLine}
                        .pixelSize(${pixelSize})
                        ${preprocBlock}
                        .diameter(${cellposeDiameter})
                        ${expansionLine}
                        .measureShape()
                        .measureIntensity()
                        .build()

                    cellpose.detectObjects(QP.getCurrentImageData(), QP.getSelectedObjects())
                """
                try {
                    new groovy.lang.GroovyShell(this.class.classLoader).evaluate(innerScript)
                    detected = true
                } catch (Throwable cellposeError) {
                    def reason = cellposeError.getMessage() ?: cellposeError.getClass().getSimpleName()
                    println "⚠ Cellpose çalıştırılamadı: ${reason}"
                    println "→ WatershedCellMembraneDetection yedeğine düşülüyor."
                    if (!isHeadless) {
                        def cpMsg = String.format(java.util.Locale.US, workshopText('script.14ae5da27c97', 'Cellpose çalıştırılamadı; hücre bazlı tespit Watershed yöntemiyle sürdürüldü (sonuç metninde dedektör adı yazar), piksel tabanlı H-score etkilenmedi. Cellpose\'u kullanmak için ortamı denetleyin: Extensions → Atölye → Yardımcılar → Hücre ve çekirdek tespiti → Cellpose hücre/çekirdek tespiti sihirbazı.\nTeknik ayrıntı: %s'), String.valueOf(reason))
                        javafx.application.Platform.runLater { qupath.fx.dialogs.Dialogs.showWarningNotification(workshopText('script.a8c1a833bf41', 'Cellpose çalıştırılamadı'), cpMsg) }
                    }
                    usedCellposeWholeCell = false
                    clearPartialDetections()
                    QP.selectObjects(targetAnnotation)
                }
            }

            // 3) İyileştirilmiş WatershedCellMembraneDetection (limitExpansionByNucleusSize=true)
            if (!detected) {
                detector = workshopText('script.f6ff749514c6', 'WatershedCellMembraneDetection (limitExpansionByNucleusSize=true)')
                println "Hücre bazlı tespit başlatılıyor: ${detector}"
                runWatershedFallback()
                detected = true
            }
        }

        // Hücre nesnelerinde 24 sektörlü açısal profil + NMR + betimsel sınıflandırma
        def cells = targetAnnotation.getChildObjects().findAll { it.isDetection() }
        if (cells.isEmpty()) {
            throw new IllegalStateException("Seçili anotasyonda hücre tespiti bulunamadı.")
        }
        if (!dabTileOk || dabBuf == null) {
            throw new IllegalStateException("Açısal membran profili için dekonvole DAB bölgesi okunamadı.")
        }

        def clsUnstained      = PathClass.getInstance('Unstained',          qupath.lib.common.ColorTools.makeRGB(100, 116, 139))
        def clsIncomplete     = PathClass.getInstance('Incomplete / Faint', qupath.lib.common.ColorTools.makeRGB(230, 159, 0))
        def clsCompleteMod    = PathClass.getInstance('Complete-Mod',       qupath.lib.common.ColorTools.makeRGB(213, 94, 0))
        def clsCompleteStrong = PathClass.getInstance('Complete-Strong',    qupath.lib.common.ColorTools.makeRGB(185, 28, 28))
        def classMap = [
            'Unstained'          : clsUnstained,
            'Incomplete / Faint' : clsIncomplete,
            'Complete-Mod'       : clsCompleteMod,
            'Complete-Strong'    : clsCompleteStrong
        ]

        def complList = new java.util.ArrayList<Double>(cells.size())
        def arcList   = new java.util.ArrayList<Double>(cells.size())
        def odList    = new java.util.ArrayList<Double>(cells.size())
        def nmrList   = new java.util.ArrayList<Double>(cells.size())
        def compList  = new java.util.ArrayList<Double>(cells.size())

        cells.each { c ->
            def prof = MembraneRadialAnalyzer.analyzeCell(
                c, dabBuf, bufW, bufH, bufOriginX, bufOriginY, bufDs, bufUmPerPx,
                m1, m2, m3, completenessCutoff
            )
            double cPct    = (prof.completenessPct as Number).doubleValue()
            double mArc    = (prof.maxArcDeg as Number).doubleValue()
            double sOd     = (prof.stainedArcOD as Number).doubleValue()
            double meanMem = (prof.meanMemOD as Number).doubleValue()
            double nmr     = (prof.nmr as Number).doubleValue()
            double compIdx = (prof.compositeIndex as Number).doubleValue()
            String label   = prof.label as String

            c.measurements['Membrane: Completeness (%)'] = cPct
            c.measurements['Membrane: Max Contiguous Arc (deg)'] = mArc
            c.measurements['Membrane: Stained-Arc DAB OD'] = sOd
            c.measurements['Membrane: Composite Index (0-20)'] = compIdx
            if (Double.isFinite(nmr)) {
                c.measurements['Membrane: Normalized Membrane Ratio (NMR)'] = nmr
            }
            if (c.measurements['Membrane: DAB OD mean'] == null || !Double.isFinite((c.measurements['Membrane: DAB OD mean'] as Number).doubleValue())) {
                c.measurements['Membrane: DAB OD mean'] = meanMem
            }
            c.setPathClass(classMap[label] ?: clsUnstained)

            complList.add(cPct)
            arcList.add(mArc)
            compList.add(compIdx)
            if (label == 'Unstained') nUnstained++
            else if (label == 'Incomplete / Faint') nIncomplete++
            else if (label == 'Complete-Mod') nCompleteMod++
            else if (label == 'Complete-Strong') nCompleteStrong++

            if (label != 'Unstained') {
                odList.add(sOd)
                if (Double.isFinite(nmr)) {
                    nmrList.add(nmr)
                    nStainedWithNmr++
                    if (nmr < 0.55d) nCytoEnriched++
                }
            }
        }
        QP.fireHierarchyUpdate()

        totalCells = cells.size()
        medianCompleteness = MembraneRadialAnalyzer.median(complList)
        medianMaxArc       = MembraneRadialAnalyzer.median(arcList)
        medianStainedArcOD = MembraneRadialAnalyzer.median(odList)
        medianNMR          = MembraneRadialAnalyzer.median(nmrList)
        medianComposite    = MembraneRadialAnalyzer.median(compList)

        targetAnnotation.measurements['Membrane: Median Completeness (%)'] = medianCompleteness
        targetAnnotation.measurements['Membrane: Median Max Arc (deg)'] = medianMaxArc
        targetAnnotation.measurements['Membrane: Median Stained-Arc OD'] = medianStainedArcOD
        targetAnnotation.measurements['Membrane: Median Composite Index (0-20)'] = medianComposite
        if (Double.isFinite(medianNMR)) {
            targetAnnotation.measurements['Membrane: Median NMR'] = medianNMR
        }
        targetAnnotation.measurements['Membrane: Unstained (%)'] = totalCells > 0 ? 100.0d * nUnstained / totalCells : 0.0d
        targetAnnotation.measurements['Membrane: Incomplete/Faint (%)'] = totalCells > 0 ? 100.0d * nIncomplete / totalCells : 0.0d
        targetAnnotation.measurements['Membrane: Complete-Mod (%)'] = totalCells > 0 ? 100.0d * nCompleteMod / totalCells : 0.0d
        targetAnnotation.measurements['Membrane: Complete-Strong (%)'] = totalCells > 0 ? 100.0d * nCompleteStrong / totalCells : 0.0d
        if (nStainedWithNmr > 0) {
            targetAnnotation.measurements['Membrane: Cytoplasmic-Enriched (%)'] = 100.0d * nCytoEnriched / nStainedWithNmr
        }

        cellElapsed = (System.currentTimeMillis() - t0) / 1000.0

        println "  24 sektörlü açısal profil tamamlandı (${totalCells} hücre, ${String.format(java.util.Locale.US, '%.1f', cellElapsed)} sn)"
        println "    Ortanca tamlık: ${String.format(java.util.Locale.US, '%.1f', medianCompleteness)}% | en uzun ark: ${String.format(java.util.Locale.US, '%.0f', medianMaxArc)}° | boyanan ark OD: ${String.format(java.util.Locale.US, '%.2f', Double.isFinite(medianStainedArcOD) ? medianStainedArcOD : 0.0d)}"

    } catch (Throwable cellErr) {
        cellBasedOk = false
        def reason = cellErr.getMessage() ?: cellErr.getClass().getSimpleName()
        println "⚠ Hücre bazlı açısal profil atlandı: ${reason}"
        println "  Birincil piksel H-score sonucu etkilenmedi."
        if (!isHeadless) {
            def cbMsg = String.format(java.util.Locale.US, workshopText('script.540c7a7a0d5c', 'Hücre bazlı tespit atlandı; piksel tabanlı H-score yine de hesaplandı ve geçerlidir. Hücre bazlı karşılaştırma gerekiyorsa ortamı denetleyin (Extensions → Atölye → Ortam kontrolü…) ve aracı yeniden çalıştırın.\nTeknik ayrıntı: %s'), String.valueOf(reason))
            javafx.application.Platform.runLater { qupath.fx.dialogs.Dialogs.showWarningNotification(workshopText('script.0cbb791f2c5b', 'Hücre bazlı tespit atlandı'), cbMsg) }
        }
    }

    // ── 5) Sonuç dizesi ──
    def pctOf = { int cnt -> totalCells > 0 ? 100.0d * cnt / totalCells : 0.0d }
    def fmtNum = { double v, String fmt -> Double.isFinite(v) ? String.format(java.util.Locale.US, fmt, v) : '—' }

    def connLine = Double.isFinite(connIndex)
        ? String.format(java.util.Locale.US, workshopText('script.623ea337e448', '  Bağlantılılık  : %s (0–1 · iskelet AUC)\n'), fmtNum(connIndex, '%.2f')) +
          (Double.isFinite(skelDensityMmPerMm2)
              ? String.format(java.util.Locale.US, workshopText('script.06e071ff50e4', '  İskelet yoğ.     : %s mm/mm²\n'), fmtNum(skelDensityMmPerMm2, '%.1f'))
              : workshopText('script.7488ba2cd47d', '  İskelet yoğ.     : kalibre değil\n'))
        : workshopText('script.d9c2d53fdcb1', '  ⚠ Açısal profil için DAB bölgesi okunamadı; bağlantılılık hesaplanamadı.\n')

    // Piksel bazlı + bağlantılılık bloğu (her zaman)
    def pixBlock =
        workshopText('script.ee874f14704c', 'HER2 / Membran İHK skorlaması bitti.\n\n') +
        "═══════════════════════════════════════════════════════════\n" +
        workshopText('script.28cb55b4a16c', '  PİKSEL-BAZLI H-SCORE  (birincil · segmentasyon-bağımsız)\n') +
        "═══════════════════════════════════════════════════════════\n" +
        "  H-score          : ${String.format(java.util.Locale.US, '%.0f', pixelHScore)} / 300\n" +
        "  Negatif          : %${String.format(java.util.Locale.US, '%.1f', pxPctNeg)}\n" +
        String.format(java.util.Locale.US, workshopText('script.f5d9547793d2', '  1+ (zayıf)       : %%%s\n'), String.format(java.util.Locale.US, '%.1f', pxPct1)) +
        "  2+ (orta)        : %${String.format(java.util.Locale.US, '%.1f', pxPct2)}\n" +
        String.format(java.util.Locale.US, workshopText('script.22f669af1cf0', '  3+ (güçlü)       : %%%s\n'), String.format(java.util.Locale.US, '%.1f', pxPct3)) +
        String.format(java.util.Locale.US, workshopText('script.43677599f30b', '  Toplam pozitif   : %%%s\n\n'), String.format(java.util.Locale.US, '%.1f', (pxPct1 + pxPct2 + pxPct3))) +
        connLine +
        String.format(java.util.Locale.US, workshopText('script.aa5a4cb20e8a', '  Eşikler: DAB [%s / '), String.format(java.util.Locale.US, '%.2f', pixDABthresholds[0])) +
                        "${String.format(java.util.Locale.US, '%.2f', pixDABthresholds[1])} / " +
                        "${String.format(java.util.Locale.US, '%.2f', pixDABthresholds[2])}] OD," +
                  "  H mask ${String.format(java.util.Locale.US, '%.2f', pixHthreshold)} OD\n" +
        (pixCalibrated
            ? String.format(java.util.Locale.US, workshopText('script.7bb486751399', '  Alan (boyalı)    : %s µm²\n'), String.format(java.util.Locale.US, '%,.0f', pxAreaDenom))
            : String.format(java.util.Locale.US, workshopText('script.7bb486751399', '  Alan (boyalı)    : %s µm²\n'), String.format(java.util.Locale.US, '%,.0f', pxAreaDenom)).replace('µm²', 'px²')) +
        workshopText('script.0ab1c9e7a7c9', '  Bölge            : seçili ROI · ') + (pixCalibrated ? "${String.format(java.util.Locale.US, '%.2f', areaMm2)} mm²" : workshopText('script.cbb528582308', 'kalibre değil')) +
                            String.format(java.util.Locale.US, workshopText('script.74b8a02c36f7', '  (süre: %s sn)\n\n'), String.format(java.util.Locale.US, '%.1f', pixElapsed))

    // Hücre bazlı açısal profil bloğu (koşullu)
    def cellBlock
    if (cellBasedOk) {
        def uyari = totalCells < warnCount
            ? String.format(java.util.Locale.US, workshopText('script.5f6e404b4f57', '\n  Not: %s hücre < %s'), String.format(java.util.Locale.US, '%,d', totalCells), String.format(java.util.Locale.US, '%,d', warnCount)) +
              workshopText('script.11becc090344', ' — küçük örneklem; istatistiksel güvenilirlik sınırlı.')
            : ""
        def nmrWarn = (nStainedWithNmr > 0 && (100.0d * nCytoEnriched / nStainedWithNmr) > 25.0d)
            ? String.format(java.util.Locale.US, workshopText('script.378fee38155f', '  ⚠ Boyalı hücrelerin %%%s kadarında NMR < 0.55 (sitoplazmik/Golgi boyanma şüphesi).\n'), String.format(java.util.Locale.US, '%.1f', 100.0d * nCytoEnriched / nStainedWithNmr))
            : ""
        def reuseLine = reuseCells
            ? workshopText('script.c6aac7048237', '  ⓘ Bağlantılılık ve açısal profil mevcut hücreler üzerinde yeniden hesaplandı.\n\n')
            : "\n"
        cellBlock =
            "═══════════════════════════════════════════════════════════\n" +
            String.format(java.util.Locale.US, workshopText('script.3cacb3d3c3bd', '  HÜCRE BAZLI AÇISAL PROFİL (24 sektör · betimsel) — %s\n'), detector) +
            "═══════════════════════════════════════════════════════════\n" +
            String.format(java.util.Locale.US, workshopText('script.6adfbf38aec8', '  Toplam hücre     : %s\n'), String.format(java.util.Locale.US, '%,d', totalCells)) +
            String.format(java.util.Locale.US, workshopText('script.e6f084fc8ea4', '  Tamlık eşiği     : %%%s · boyanan sektör eşiği: %s OD\n'), String.format(java.util.Locale.US, '%.0f', completenessCutoff), String.format(java.util.Locale.US, '%.2f', m1)) +
            String.format(java.util.Locale.US, workshopText('script.b6105c72a632', '  Boyanmamış       : %s  (%%%s)\n'), String.format(java.util.Locale.US, '%,d', nUnstained), String.format(java.util.Locale.US, '%.1f', pctOf(nUnstained))) +
            String.format(java.util.Locale.US, workshopText('script.91c9a8ac9ccc', '  Kısmi / Soluk    : %s  (%%%s)\n'), String.format(java.util.Locale.US, '%,d', nIncomplete), String.format(java.util.Locale.US, '%.1f', pctOf(nIncomplete))) +
            String.format(java.util.Locale.US, workshopText('script.dff9c235fbb9', '  Tam - Orta       : %s  (%%%s)\n'), String.format(java.util.Locale.US, '%,d', nCompleteMod), String.format(java.util.Locale.US, '%.1f', pctOf(nCompleteMod))) +
            String.format(java.util.Locale.US, workshopText('script.9bace1aa53a6', '  Tam - Güçlü      : %s  (%%%s)\n'), String.format(java.util.Locale.US, '%,d', nCompleteStrong), String.format(java.util.Locale.US, '%.1f', pctOf(nCompleteStrong))) +
            String.format(java.util.Locale.US, workshopText('script.b2afa8a94290', '  Ortanca tamlık   : %%%s  (en uzun ark: %s°)\n'), fmtNum(medianCompleteness, '%.1f'), fmtNum(medianMaxArc, '%.0f')) +
            String.format(java.util.Locale.US, workshopText('script.9f7989b4210e', '  Boyanan ark OD   : %s  (sıfır seyreltmesiz ortanca)\n'), fmtNum(medianStainedArcOD, '%.2f')) +
            String.format(java.util.Locale.US, workshopText('script.d6ba7426734f', '  Ortanca NMR      : %s  (Mem / [Mem + Sito], boyalı hücreler)\n'), fmtNum(medianNMR, '%.2f')) +
            String.format(java.util.Locale.US, workshopText('script.120be2fea118', '  Bileşik indeks   : %s / 20  (tamlık + şiddet ortancası)\n'), fmtNum(medianComposite, '%.1f')) +
            String.format(java.util.Locale.US, workshopText('script.f8a1024f6cd7', '  Süre             : %s sn%s\n'), String.format(java.util.Locale.US, '%.1f', cellElapsed), uyari) +
            nmrWarn + reuseLine
    } else {
        cellBlock = workshopText('script.46f13e57364c', 'Hücre bazlı açısal profil atlandı (dedektör bulunamadı veya hata oluştu).\n\n')
    }

    // Bütünlük / tanısal olmayan sınır notu (her zaman)
    def completenessNote =
        "───────────────────────────────────────────────────────────\n" +
        workshopText('script.b0c4e229984f', 'Not: Tamlık (%), en uzun ark (°), NMR ve bağlantılılık (0–1) yalnızca\n') +
        workshopText('script.44c93abe50d1', 'betimsel geometrik ölçümlerdir; klinik HER2 0/1+/2+/3+ kategorisi veya\n') +
        workshopText('script.85c6a9623874', 'tedavi uygunluğu ÜRETMEZ. DCIS ayrımı ve 40× görsel kontrol gerekir.\n\n')

    // Büyük ROI uyarısı (koşullu — boş string ise eklenmez)
    def roiWarn = roiWarnStr.isEmpty() ? "" : roiWarnStr + "\n"

    // Son uyarı satırı
    def finalDisclaimer = workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')

    def fullText = pixBlock + cellBlock + completenessNote + roiWarn + finalDisclaimer

    println "─────────────────────────────────────"
    println "Tamamlandı:"
    println "  Piksel H-score: ${String.format(java.util.Locale.US, '%.0f', pixelHScore)} / 300 | Bağlantılılık: ${fmtNum(connIndex, '%.2f')}"
    println "    Neg:${String.format(java.util.Locale.US, '%.1f', pxPctNeg)}% | 1+:${String.format(java.util.Locale.US, '%.1f', pxPct1)}% | 2+:${String.format(java.util.Locale.US, '%.1f', pxPct2)}% | 3+:${String.format(java.util.Locale.US, '%.1f', pxPct3)}%"
    if (cellBasedOk) {
        println "  Hücre (n=${totalCells}) | Ortanca tamlık: ${fmtNum(medianCompleteness, '%.1f')}% | NMR: ${fmtNum(medianNMR, '%.2f')} | Bileşik: ${fmtNum(medianComposite, '%.1f')}/20"
        println "  Unstained:${nUnstained} (${String.format(java.util.Locale.US, '%.1f', pctOf(nUnstained))}%) | Incomplete/Faint:${nIncomplete} (${String.format(java.util.Locale.US, '%.1f', pctOf(nIncomplete))}%) | Complete-Mod:${nCompleteMod} (${String.format(java.util.Locale.US, '%.1f', pctOf(nCompleteMod))}%) | Complete-Strong:${nCompleteStrong} (${String.format(java.util.Locale.US, '%.1f', pctOf(nCompleteStrong))}%)"
    } else {
        println "  Hücre bazlı: atlandı"
    }
    println "─────────────────────────────────────"

    return [ok:true, text:fullText]
}

// Headless: tek sefer atölye varsayılanlarıyla çalıştır + yazdır.
if (isHeadless) {
    // Tespit hedef anotasyondaki mevcut hücrelerin YERİNİ alır; başsız kipte soru sorulamaz → açık mevcut=degistir gerekir.
    String mevcut = headlessArg('mevcut')
    if (mevcut != null && mevcut != 'degistir') {
        println String.format(java.util.Locale.US, workshopText('script.5383f68a2a7d', 'HATA: mevcut yalnız \'degistir\' olabilir (verilen: %s). Hiçbir şey yazılmadı.'), mevcut)
        return
    }
    int redetectPrev = ((QP.getSelectedObject() instanceof PathAnnotationObject) ? QP.getSelectedObject().getChildObjects().findAll { it.isDetection() }.size() : 0)
    if (redetectPrev > 0 && mevcut != 'degistir') {
        println String.format(java.util.Locale.US, workshopText('script.60b4a54b41fb', 'Seçili anotasyonda zaten %,d hücre tespiti var. Hiçbir şey yazılmadı. Bu hücreleri değiştirmek için -a mevcut=degistir ile yeniden çalıştırın.'), redetectPrev)
        return
    }
    def r = runDetection(
        atolyeD('atolye.membrane1', 0.15),
        atolyeD('atolye.membrane2', 0.40),
        atolyeD('atolye.membrane3', 0.70),
        atolyeD('atolye.pixDab1',   0.10),
        atolyeD('atolye.pixDab2',   0.30),
        atolyeD('atolye.pixDab3',   0.60),
        atolyeD('atolye.pixHmask',  0.05)
    )
    println r.ok ? r.text : ("Hata: " + r.error)
    if (redetectPrev > 0 && r.ok) println String.format(java.util.Locale.US, workshopText('script.784fe373ea77', 'Önceki %,d hücre değiştirildi.'), redetectPrev)
    return
}

// ──────────────────────────────────────────────────────────────
// 3) Tek pencere: ayarla → Çalıştır → sonuç → (gerekirse) tekrar
// ──────────────────────────────────────────────────────────────
javafx.application.Platform.runLater {
    try {
        def hasDetections = new java.util.concurrent.atomic.AtomicBoolean(false)
        def initSel = QP.getSelectedObject()
        if (initSel instanceof PathAnnotationObject && !initSel.getChildObjects().findAll { it.isDetection() }.isEmpty()) {
            hasDetections.set(true)
        }

        def stage = new javafx.stage.Stage()
        stage.initModality(javafx.stage.Modality.NONE)
        stage.setTitle(workshopText('script.150742c315b3', 'Membran Boya (HER2) - HER2 / Membran İHK skorlaması'))
        stage.setAlwaysOnTop(true)

        def title = new javafx.scene.control.Label(workshopText('script.864559a60196', 'HER2 / Membran İHK skorlaması'))
        title.setStyle('-fx-font-size: 14px; -fx-font-weight: bold;')
        def info = new javafx.scene.control.Label(
            workshopText('script.ab78ef80b42c', 'Bir TÜMÖR (epitel) anotasyonu çizip SEÇİN (kenarı sarı), sonra "Çalıştır".\nBirincil metrik: piksel bazlı H-score + iskelet bağlantılılık indeksi (0–1).\nİkincil metrik: InstanSeg → Cellpose → Watershed sırasıyla 24 sektörlü açısal\nmembran profili, NMR ve betimsel sınıflar (Unstained / Incomplete / Complete).\nEşikleri değiştirince "Eşikleri yeniden uygula (hızlı)" hücre tespitini tekrarlamaz.'))
        info.setWrapText(true)

        def commitSpinner = { javafx.scene.control.Spinner sp ->
            try {
                def vf = sp.getValueFactory()
                def conv = vf?.getConverter()
                def txt = sp.getEditor()?.getText()?.trim()?.replace(',', '.')
                if (vf != null && conv != null && txt != null && !txt.isEmpty()) {
                    vf.setValue(conv.fromString(txt))
                }
            } catch (Throwable ignore) {
                if (sp.getValueFactory() != null && sp.getEditor() != null)
                    sp.getEditor().setText(String.valueOf(sp.getValueFactory().getValue()))
            }
        }
        // 8 spinner + dedektör seçici
        def spM1   = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.membrane1', 0.15), 0.01)
        def spM2   = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.membrane2', 0.40), 0.01)
        def spM3   = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.membrane3', 0.70), 0.01)
        def spComp = new javafx.scene.control.Spinner(10.0, 100.0, atolyeD('atolye.membraneCompletenessPct', 75.0), 5.0)
        def spPD1  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixDab1',   0.10), 0.01)
        def spPD2  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixDab2',   0.30), 0.01)
        def spPD3  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixDab3',   0.60), 0.01)
        def spPH   = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixHmask',  0.05), 0.01)
        [spM1, spM2, spM3, spComp, spPD1, spPD2, spPD3, spPH].each { sp ->
            sp.setEditable(true); sp.setPrefWidth(110)
            sp.focusedProperty().addListener({ obs, was, now -> if (!now) commitSpinner(sp) } as javafx.beans.value.ChangeListener)
        }
        def detLabels = [
            workshopText('script.14d05336d8e5', 'Otomatik (InstanSeg → Cellpose → Watershed)'),
            workshopText('script.7cdd7a850d9a', 'InstanSeg (brightfield_nuclei)'),
            workshopText('script.e27159de84f9', 'Cellpose (cpsam / cyto3)'),
            workshopText('script.7c39318ea364', 'Watershed (yerleşik)')
        ]
        def detKeys = ['auto', 'instanseg', 'cellpose', 'watershed']
        def cbDetector = new javafx.scene.control.ComboBox(javafx.collections.FXCollections.observableArrayList(detLabels))
        cbDetector.getSelectionModel().select(0)
        cbDetector.setPrefWidth(260)

        def grid = new javafx.scene.layout.GridPane()
        grid.setHgap(8); grid.setVgap(6); grid.setPadding(new javafx.geometry.Insets(6))
        grid.addRow(0, new javafx.scene.control.Label('Membran 1+ (DAB OD mean)'), spM1)
        grid.addRow(1, new javafx.scene.control.Label('Membran 2+ (DAB OD mean)'), spM2)
        grid.addRow(2, new javafx.scene.control.Label('Membran 3+ (DAB OD mean)'), spM3)
        grid.addRow(3, new javafx.scene.control.Label(workshopText('script.b4bec6fadbb1', 'Tamlık eşiği (%)')), spComp)
        grid.addRow(4, new javafx.scene.control.Label(workshopText('script.96626893993c', 'Dedektör')), cbDetector)
        grid.addRow(5, new javafx.scene.control.Label(workshopText('script.64320414ea09', 'Piksel 1+ (DAB OD)')),        spPD1)
        grid.addRow(6, new javafx.scene.control.Label(workshopText('script.db7110521ee3', 'Piksel 2+ (DAB OD)')),        spPD2)
        grid.addRow(7, new javafx.scene.control.Label(workshopText('script.0e2a812ea5da', 'Piksel 3+ (DAB OD)')),        spPD3)
        grid.addRow(8, new javafx.scene.control.Label(workshopText('script.0ef97383e4bf', 'Piksel H maskesi (OD)')),     spPH)
        def adv = new javafx.scene.control.TitledPane(workshopText('script.5513c5a84c60', '⚙ Gelişmiş ayarlar — eşikler ve dedektör'), grid)
        adv.setExpanded(false); adv.setAnimated(false)

        def status = new javafx.scene.control.Label(workshopText('script.86bb45e59294', 'Hazır.'))
        def progress = new javafx.scene.control.ProgressBar()
        progress.setMaxWidth(Double.MAX_VALUE); progress.setVisible(false); progress.setManaged(false)
        def resultArea = new javafx.scene.control.TextArea()
        resultArea.setEditable(false); resultArea.setWrapText(false); resultArea.setPrefRowCount(10)
        resultArea.setPromptText(workshopText('script.4adde9b85aed', 'Sonuçlar burada görünecek…'))
        resultArea.setStyle("-fx-font-family: 'Consolas','Menlo','Courier New',monospace; -fx-font-size: 12px;")

        def runBtn = new javafx.scene.control.Button(workshopText('script.79ef801ff99f', 'Çalıştır')); runBtn.setDefaultButton(true)
        def recountBtn = new javafx.scene.control.Button(workshopText('script.07f679e445be', 'Eşikleri yeniden uygula (hızlı)')); recountBtn.setDisable(!hasDetections.get())
        def fixTypeBtn = new javafx.scene.control.Button(workshopText('script.8a62116b4df8', "Görüntü tipini 'Brightfield (H-DAB)' olarak ayarla"))
        fixTypeBtn.setVisible(false); fixTypeBtn.setManaged(false)
        fixTypeBtn.setOnAction({
            (QP.getCurrentImageData() ?: imageData).setImageType(qupath.lib.images.ImageData.ImageType.BRIGHTFIELD_H_DAB)
            QP.setImageType('BRIGHTFIELD_H_DAB')
            fixTypeBtn.setVisible(false); fixTypeBtn.setManaged(false)
            status.setStyle(''); status.setText(workshopText('script.1a0b412fdbec', "✓ Görüntü tipi 'Brightfield (H-DAB)' olarak ayarlandı. Şimdi bir alan anotasyonu seçip 'Çalıştır'a basın."))
            resultArea.setText('')
        })

        if (!imageTypeOk()) {
            status.setStyle('-fx-text-fill: -qp-script-error-color;')
            status.setText(workshopText('script.d6e9c7dd78f5', "⚠ Görüntü tipi 'Brightfield (H-DAB)' değil — tek tıkla düzeltebilirsiniz."))
            resultArea.setText(imageTypeGuidance())
            fixTypeBtn.setVisible(true); fixTypeBtn.setManaged(true)
        }

        def handleResult = { res ->
            progress.setVisible(false); progress.setManaged(false)
            runBtn.setDisable(false)
            recountBtn.setDisable(!hasDetections.get())
            if (res.ok) {
                fixTypeBtn.setVisible(false); fixTypeBtn.setManaged(false)
                hasDetections.set(true); recountBtn.setDisable(false)
                status.setStyle(''); status.setText(workshopText('script.a1345695564d', 'Tamamlandı ✅ — eşikleri değiştirip "Eşikleri yeniden uygula (hızlı)" deneyin.'))
                resultArea.setText(res.text)
            } else if (res.imageTypeIssue) {
                status.setStyle('-fx-text-fill: #c0392b;')
                status.setText(workshopText('script.d6e9c7dd78f5', "⚠ Görüntü tipi 'Brightfield (H-DAB)' değil — tek tıkla düzeltebilirsiniz."))
                resultArea.setText(res.error)
                fixTypeBtn.setVisible(true); fixTypeBtn.setManaged(true)
            } else {
                status.setStyle('-fx-text-fill: #c0392b;'); status.setText('⚠ ' + res.error)
            }
        }

        runBtn.setOnAction({
            [spM1, spM2, spM3, spComp, spPD1, spPD2, spPD3, spPH].each { commitSpinner(it) }
            def selNow = QP.getSelectedObject()
            if (selNow instanceof PathAnnotationObject) {
                int nPrev = selNow.getChildObjects().findAll { it.isDetection() }.size()
                if (nPrev > 0) {
                    boolean ok = confirmReplaceCells(workshopText('script.c8cded1ce05d', 'Önceki hücre tespitleri değiştirilecek'),
                        String.format(java.util.Locale.US,
                            workshopText('script.6bdf43ba0bd6', 'Seçili anotasyonda zaten %,d hücre tespiti bulunuyor.\n' +
                            'Yalnız DAB eşiklerini değiştirmek istiyorsanız "İptal" deyip "Eşikleri yeniden uygula" düğmesini kullanın.\n\n' +
                            'Hücre tespitini baştan çalıştırıp mevcut tespitleri değiştirmek istiyor musunuz?'), nPrev))
                    if (!ok) {
                        status.setStyle(''); status.setText(workshopText('script.5c7534a1c682', 'İptal edildi — mevcut hücre tespitleri korundu.'))
                        return
                    }
                }
            }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.37ba402113f1', '… hesaplanıyor (piksel + isteğe bağlı hücre)…'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            double m1  = spM1.getValue()  as double
            double m2  = spM2.getValue()  as double
            double m3  = spM3.getValue()  as double
            double cCut = spComp.getValue() as double
            int detIdx = Math.max(0, Math.min(detKeys.size() - 1, cbDetector.getSelectionModel().getSelectedIndex()))
            completenessCutoffRef.set(Double.valueOf(cCut))
            detectorModeRef.set(detKeys[detIdx])
            double pd1 = spPD1.getValue() as double
            double pd2 = spPD2.getValue() as double
            double pd3 = spPD3.getValue() as double
            double ph  = spPH.getValue()  as double
            def worker = new Thread({
                def res
                try {
                    res = runDetection(m1, m2, m3, pd1, pd2, pd3, ph, false)
                } catch (Throwable t) {
                    res = [ok: false, error: t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: '')]
                }
                javafx.application.Platform.runLater { handleResult(res) }
            }, 'Modul4Detect')
            worker.setDaemon(true); worker.start()
        })

        recountBtn.setOnAction({
            [spM1, spM2, spM3, spComp, spPD1, spPD2, spPD3, spPH].each { commitSpinner(it) }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.c6392ec5569a', 'Eşikler yeniden uygulanıyor… (hücre tespiti tekrarlanmaz)'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            double m1  = spM1.getValue()  as double
            double m2  = spM2.getValue()  as double
            double m3  = spM3.getValue()  as double
            completenessCutoffRef.set(Double.valueOf(spComp.getValue() as double))
            double pd1 = spPD1.getValue() as double
            double pd2 = spPD2.getValue() as double
            double pd3 = spPD3.getValue() as double
            double ph  = spPH.getValue()  as double
            def worker = new Thread({
                def res
                try {
                    res = runDetection(m1, m2, m3, pd1, pd2, pd3, ph, true)
                } catch (Throwable t) {
                    res = [ok: false, error: t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: '')]
                }
                javafx.application.Platform.runLater { handleResult(res) }
            }, 'Modul4Recount')
            worker.setDaemon(true); worker.start()
        })

        def alwaysTop = new javafx.scene.control.CheckBox(workshopText('script.70ca64c0c43a', 'Üstte tut')); alwaysTop.setSelected(true)
        alwaysTop.selectedProperty().addListener(
            { obs, o, n -> stage.setAlwaysOnTop(n) } as javafx.beans.value.ChangeListener)
        def copyBtn = new javafx.scene.control.Button(workshopText('script.a8bcca42d9ce', 'Kopyala'))
        copyBtn.setOnAction({
            def cb = javafx.scene.input.Clipboard.getSystemClipboard()
            def c = new javafx.scene.input.ClipboardContent(); c.putString(resultArea.getText()); cb.setContent(c)
        })
        def closeBtn = new javafx.scene.control.Button(workshopText('script.7b31a9fc4816', 'Kapat')); closeBtn.setOnAction({ stage.close() })

        def footer = new javafx.scene.control.Label(workshopText('script.be46103cef99', 'QuPath Atölye Betikleri · araştırma/eğitim amaçlı'))
        footer.setMaxWidth(Double.MAX_VALUE)
        footer.setStyle('-fx-text-fill: -fx-text-base-color; -fx-opacity: 0.55; -fx-font-style: italic; -fx-padding: 2 4 2 4; -fx-font-size: 11px;')

        def spacer = new javafx.scene.layout.Region()
        javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS)
        def btnRow = new javafx.scene.layout.HBox(8, alwaysTop, spacer, copyBtn, recountBtn, runBtn, closeBtn)
        btnRow.setAlignment(javafx.geometry.Pos.CENTER_RIGHT)

        def content = new javafx.scene.layout.VBox(10, title, info, adv, status, fixTypeBtn, progress, resultArea)
        content.setPadding(new javafx.geometry.Insets(14))
        javafx.scene.layout.VBox.setVgrow(resultArea, javafx.scene.layout.Priority.ALWAYS)
        def bottom = new javafx.scene.layout.VBox(8, footer, btnRow)
        bottom.setPadding(new javafx.geometry.Insets(10))
        def root = new javafx.scene.layout.BorderPane()
        root.setCenter(content); root.setBottom(bottom)
        stage.setScene(new javafx.scene.Scene(root, 600, 600))
        stage.show()
    } catch (Throwable t) {
        Dialogs.showErrorMessage(workshopText('script.705adb978f49', 'Membran Boya (HER2) açılamadı'), t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: ''))
    }
}

// ──────────────────────────────────────────────────────────────
// Piksel H-score için custom ImageOp (Sara McArdle uyarlaması)
// ──────────────────────────────────────────────────────────────
class HScoreThresholdOp implements ImageOp {

    double minThreshold = Double.NEGATIVE_INFINITY
    double t1 = 0.1
    double t2 = 0.2
    double t3 = 0.3

    HScoreThresholdOp minStainThreshold(double minThreshold) {
        this.minThreshold = minThreshold
        return this
    }

    HScoreThresholdOp lowThreshold(double t1) {
        this.t1 = t1
        return this
    }

    HScoreThresholdOp mediumThreshold(double t2) {
        this.t2 = t2
        return this
    }

    HScoreThresholdOp highThreshold(double t3) {
        this.t3 = t3
        return this
    }

    Mat apply(Mat input) {
        def split = OpenCVTools.splitChannels(input)
        def matDAB = split[1]
        OpenCVTools.apply(matDAB, this.&applyDABThresholds)
        def matH = split[0]
        OpenCVTools.apply(matH, this.&applyHematoxylinThreshold)
        // Hem H (< minThreshold) hem DAB (< t1) eşik altıysa boş cam/lümen olarak "Ignore*" (255) işaretle;
        // saf DAB+ membran pikselleri çekirdek dışında da bulunsa (matH == 0, matDAB >= 1) doku paydasında korunur.
        def matMask = opencv_core.equals(
            opencv_core.max(matH, matDAB).asMat(),
            0.0
        ).asMat()
        matDAB.setTo(OpenCVTools.scalarMat(255.0, matDAB.type()), matMask)
        return matDAB
    }

    @CompileStatic
    double applyHematoxylinThreshold(double value) {
        return value < minThreshold ? 0 : 1
    }

    @CompileStatic
    double applyDABThresholds(double value) {
        if (value < t1) return 0
        if (value < t2) return 1
        if (value < t3) return 2
        return 3
    }
}

// ──────────────────────────────────────────────────────────────
// 24 sektörlü açısal membran profili, NMR ve betimsel sınıflama
// (Tuominen 2012 tamlık+yoğunluk; Kapil 2024 QCS; NMR 2026 esinli)
// ──────────────────────────────────────────────────────────────
@CompileStatic
class MembraneRadialAnalyzer {
    static final int SECTORS = 24
    static final double SECTOR_DEG = 360.0d / SECTORS
    static final double BAND_IN_UM = 1.0d
    static final double BAND_OUT_UM = 0.5d
    static final double CYTO_INNER_PAD_UM = 0.25d

    static double sampleBilinear(float[] buf, int w, int h, double x, double y) {
        if (x < 0.0d || y < 0.0d || x > w - 1.0d || y > h - 1.0d) return 0.0d
        int x0 = (int) Math.floor(x)
        int y0 = (int) Math.floor(y)
        int x1 = Math.min(w - 1, x0 + 1)
        int y1 = Math.min(h - 1, y0 + 1)
        double fx = x - x0
        double fy = y - y0
        double v00 = buf[y0 * w + x0]
        double v10 = buf[y0 * w + x1]
        double v01 = buf[y1 * w + x0]
        double v11 = buf[y1 * w + x1]
        double top = v00 + (v10 - v00) * fx
        double bot = v01 + (v11 - v01) * fx
        return top + (bot - top) * fy
    }

    static double rayPolyRadius(double[] xs, double[] ys, int n, double cx, double cy, double dx, double dy) {
        if (n < 3) return 0.0d
        double bestT = Double.POSITIVE_INFINITY
        double sumDist = 0.0d
        for (int i = 0; i < n; i++) {
            double x1 = xs[i]
            double y1 = ys[i]
            sumDist += Math.hypot(x1 - cx, y1 - cy)
            int j = (i + 1) % n
            double sx = xs[j] - x1
            double sy = ys[j] - y1
            double denom = dx * sy - dy * sx
            if (Math.abs(denom) < 1e-12d) continue
            double qpx = x1 - cx
            double qpy = y1 - cy
            double t = (qpx * sy - qpy * sx) / denom
            double u = (qpx * dy - qpy * dx) / denom
            if (t > 0.0d && u >= -1e-9d && u <= 1.0d + 1e-9d && t < bestT) {
                bestT = t
            }
        }
        return Double.isFinite(bestT) ? bestT : (sumDist / n)
    }

    static String classifyCell(double completenessPct, double stainedArcOD, double m1, double m2, double m3, double completenessCutoff) {
        if (completenessPct < 10.0d || stainedArcOD < m1) return 'Unstained'
        if (stainedArcOD >= m3 && completenessPct >= completenessCutoff) return 'Complete-Strong'
        if (stainedArcOD >= m2 && completenessPct >= completenessCutoff) return 'Complete-Mod'
        return 'Incomplete / Faint'
    }

    static double median(java.util.List<Double> values) {
        if (values == null || values.isEmpty()) return Double.NaN
        double[] arr = new double[values.size()]
        for (int i = 0; i < values.size(); i++) arr[i] = values.get(i).doubleValue()
        java.util.Arrays.sort(arr)
        int mid = arr.length >> 1
        return (arr.length & 1) == 1 ? arr[mid] : 0.5d * (arr[mid - 1] + arr[mid])
    }

    static Map<String, Object> analyzeCell(
            qupath.lib.objects.PathObject cell,
            float[] buf, int w, int h,
            double originX, double originY, double ds, double umPerPx,
            double m1, double m2, double m3, double completenessCutoff) {
        def cellRoi = cell.getROI()
        def nucRoi = (cell instanceof qupath.lib.objects.PathCellObject) ? ((qupath.lib.objects.PathCellObject) cell).getNucleusROI() : null
        double cx = (nucRoi != null) ? nucRoi.getCentroidX() : cellRoi.getCentroidX()
        double cy = (nucRoi != null) ? nucRoi.getCentroidY() : cellRoi.getCentroidY()

        def cellPts = ringCoords(cellRoi)
        def nucPts = (nucRoi != null) ? ringCoords(nucRoi) : null
        double[] cxs = cellPts[0]
        double[] cys = cellPts[1]
        int cn = cxs.length
        double[] nxs = (nucPts != null) ? nucPts[0] : null
        double[] nys = (nucPts != null) ? nucPts[1] : null
        int nn = (nxs != null) ? nxs.length : 0

        double stepPx = Math.max(0.25d, 0.5d)
        double bInPx = (BAND_IN_UM / Math.max(umPerPx, 1e-6d)) * ds
        double bOutPx = (BAND_OUT_UM / Math.max(umPerPx, 1e-6d)) * ds
        double cytoPadPx = (CYTO_INNER_PAD_UM / Math.max(umPerPx, 1e-6d)) * ds
        double stepWorld = stepPx * ds

        double[] memMax = new double[SECTORS]
        double cytoSum = 0.0d
        int cytoCnt = 0
        int posSectors = 0
        double stainedSum = 0.0d
        double memSum = 0.0d

        for (int k = 0; k < SECTORS; k++) {
            double theta = (2.0d * Math.PI * k) / SECTORS
            double dx = Math.cos(theta)
            double dy = Math.sin(theta)
            double rCell = rayPolyRadius(cxs, cys, cn, cx, cy, dx, dy)
            double rNuc = (nn >= 3) ? rayPolyRadius(nxs, nys, nn, cx, cy, dx, dy) : (0.45d * rCell)
            if (rNuc > 0.85d * rCell) rNuc = 0.85d * rCell

            double mStart = Math.max(rNuc, rCell - bInPx)
            double mEnd = rCell + bOutPx
            double peak = 0.0d
            int mSamples = 0
            for (double r = mStart; r <= mEnd + 1e-6d; r += stepWorld) {
                double bx = ((cx + r * dx) - originX) / ds
                double by = ((cy + r * dy) - originY) / ds
                double v = sampleBilinear(buf, w, h, bx, by)
                if (v > peak) peak = v
                mSamples++
            }
            if (mSamples == 0) {
                double bx = ((cx + rCell * dx) - originX) / ds
                double by = ((cy + rCell * dy) - originY) / ds
                peak = sampleBilinear(buf, w, h, bx, by)
            }
            memMax[k] = peak
            memSum += peak
            if (peak >= m1) {
                posSectors++
                stainedSum += peak
            }

            double cStart = rNuc + cytoPadPx
            double cEnd = rCell - bInPx
            if (cEnd >= cStart) {
                for (double r = cStart; r <= cEnd + 1e-6d; r += stepWorld) {
                    double bx = ((cx + r * dx) - originX) / ds
                    double by = ((cy + r * dy) - originY) / ds
                    cytoSum += sampleBilinear(buf, w, h, bx, by)
                    cytoCnt++
                }
            } else if (rCell > rNuc + cytoPadPx) {
                double rMid = 0.5d * (rNuc + Math.max(rNuc, rCell - 0.5d * bInPx))
                double bx = ((cx + rMid * dx) - originX) / ds
                double by = ((cy + rMid * dy) - originY) / ds
                cytoSum += sampleBilinear(buf, w, h, bx, by)
                cytoCnt++
            }
        }

        double completenessPct = (100.0d * posSectors) / SECTORS
        int maxRun = 0
        int curRun = 0
        for (int i = 0; i < 2 * SECTORS; i++) {
            if (memMax[i % SECTORS] >= m1) {
                curRun++
                if (curRun > maxRun) maxRun = curRun
            } else {
                curRun = 0
            }
        }
        if (maxRun > SECTORS) maxRun = SECTORS
        double maxArcDeg = maxRun * SECTOR_DEG
        double stainedArcOD = (posSectors > 0) ? (stainedSum / posSectors) : 0.0d
        double meanMemOD = memSum / SECTORS
        double meanCytoOD = (cytoCnt > 0) ? (cytoSum / cytoCnt) : 0.0d
        double nmr = (meanMemOD < 0.02d && meanCytoOD < 0.02d) ? Double.NaN : (meanMemOD / (meanMemOD + meanCytoOD + 1e-6d))
        double compositeIndex = 10.0d * (completenessPct / 100.0d) + 10.0d * Math.min(1.0d, stainedArcOD / Math.max(m3, 1e-6d))
        String label = classifyCell(completenessPct, stainedArcOD, m1, m2, m3, completenessCutoff)

        return [
            completenessPct: Double.valueOf(completenessPct),
            maxArcDeg      : Double.valueOf(maxArcDeg),
            stainedArcOD   : Double.valueOf(stainedArcOD),
            meanMemOD      : Double.valueOf(meanMemOD),
            meanCytoOD     : Double.valueOf(meanCytoOD),
            nmr            : Double.valueOf(nmr),
            compositeIndex : Double.valueOf(compositeIndex),
            label          : label
        ] as Map<String, Object>
    }

    private static double[][] ringCoords(qupath.lib.roi.interfaces.ROI roi) {
        def geom = roi.getGeometry()
        org.locationtech.jts.geom.Polygon poly = null
        if (geom instanceof org.locationtech.jts.geom.Polygon) {
            poly = (org.locationtech.jts.geom.Polygon) geom
        } else if (geom instanceof org.locationtech.jts.geom.MultiPolygon && geom.getNumGeometries() > 0) {
            double bestArea = -1.0d
            for (int i = 0; i < geom.getNumGeometries(); i++) {
                def g = geom.getGeometryN(i)
                if (g instanceof org.locationtech.jts.geom.Polygon && g.getArea() > bestArea) {
                    bestArea = g.getArea()
                    poly = (org.locationtech.jts.geom.Polygon) g
                }
            }
        }
        if (poly != null) {
            def coords = poly.getExteriorRing().getCoordinates()
            int n = coords.length > 1 ? coords.length - 1 : coords.length
            double[] xs = new double[n]
            double[] ys = new double[n]
            for (int i = 0; i < n; i++) {
                xs[i] = coords[i].x
                ys[i] = coords[i].y
            }
            return [xs, ys] as double[][]
        }
        def pts = roi.getAllPoints()
        int n = pts.size()
        double[] xs = new double[n]
        double[] ys = new double[n]
        for (int i = 0; i < n; i++) {
            xs[i] = pts.get(i).getX()
            ys[i] = pts.get(i).getY()
        }
        return [xs, ys] as double[][]
    }
}

// ──────────────────────────────────────────────────────────────
// Segmentasyonsuz iskelet membran bağlantılılık indeksi (0–1)
// (Brügmann et al., Breast Cancer Res Treat 2012 esinli)
// ──────────────────────────────────────────────────────────────
@CompileStatic
class MembraneConnectivityAnalyzer {
    static final double MIN_COMPONENT_UM = 2.0d
    static final double REF_LENGTH_UM = 100.0d
    static final int MAX_THIN_ITERS = 64

    static Map<String, Object> compute(
            float[] dabBuf, boolean[] roiMask, int w, int h,
            double umPerPx, double threshold, double roiAreaMm2) {
        if (dabBuf == null || w < 3 || h < 3 || dabBuf.length < w * h) {
            return [connectivity: Double.valueOf(0.0d), skeletonDensityMmPerMm2: Double.valueOf(Double.NaN), totalSkeletonUm: Double.valueOf(0.0d)] as Map<String, Object>
        }
        int total = w * h
        byte[] bin = new byte[total]
        for (int i = 0; i < total; i++) {
            boolean inRoi = (roiMask == null) || roiMask[i]
            bin[i] = (inRoi && dabBuf[i] >= (float) threshold) ? (byte) 1 : (byte) 0
        }

        // 3×3 morfolojik kapama (1-px mikro boşlukları köprüler)
        byte[] dil = new byte[total]
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - 1)
            int y1 = Math.min(h - 1, y + 1)
            for (int x = 0; x < w; x++) {
                if (roiMask != null && !roiMask[y * w + x]) continue
                int x0 = Math.max(0, x - 1)
                int x1 = Math.min(w - 1, x + 1)
                byte found = 0
                outerD:
                for (int ny = y0; ny <= y1; ny++) {
                    int ro = ny * w
                    for (int nx = x0; nx <= x1; nx++) {
                        if (bin[ro + nx] != 0) { found = 1; break outerD }
                    }
                }
                dil[y * w + x] = found
            }
        }
        byte[] img = new byte[total]
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - 1)
            int y1 = Math.min(h - 1, y + 1)
            for (int x = 0; x < w; x++) {
                if (dil[y * w + x] == 0) continue
                int x0 = Math.max(0, x - 1)
                int x1 = Math.min(w - 1, x + 1)
                byte keep = 1
                outerE:
                for (int ny = y0; ny <= y1; ny++) {
                    int ro = ny * w
                    for (int nx = x0; nx <= x1; nx++) {
                        if (dil[ro + nx] == 0) { keep = 0; break outerE }
                    }
                }
                img[y * w + x] = keep
            }
        }

        // Zhang-Suen iskeletleştirme (1-px çizgi ağı)
        int[] toClear = new int[total]
        for (int iter = 0; iter < MAX_THIN_ITERS; iter++) {
            boolean changed = false
            for (int pass = 0; pass < 2; pass++) {
                int clearCount = 0
                for (int y = 1; y < h - 1; y++) {
                    int ro = y * w
                    for (int x = 1; x < w - 1; x++) {
                        int idx = ro + x
                        if (img[idx] == 0) continue
                        int p2 = img[idx - w]
                        int p3 = img[idx - w + 1]
                        int p4 = img[idx + 1]
                        int p5 = img[idx + w + 1]
                        int p6 = img[idx + w]
                        int p7 = img[idx + w - 1]
                        int p8 = img[idx - 1]
                        int p9 = img[idx - w - 1]
                        int b = p2 + p3 + p4 + p5 + p6 + p7 + p8 + p9
                        if (b < 2 || b > 6) continue
                        int a = 0
                        if (p2 == 0 && p3 == 1) a++
                        if (p3 == 0 && p4 == 1) a++
                        if (p4 == 0 && p5 == 1) a++
                        if (p5 == 0 && p6 == 1) a++
                        if (p6 == 0 && p7 == 1) a++
                        if (p7 == 0 && p8 == 1) a++
                        if (p8 == 0 && p9 == 1) a++
                        if (p9 == 0 && p2 == 1) a++
                        if (a != 1) continue
                        if (pass == 0) {
                            if (p2 * p4 * p6 != 0) continue
                            if (p4 * p6 * p8 != 0) continue
                        } else {
                            if (p2 * p4 * p8 != 0) continue
                            if (p2 * p6 * p8 != 0) continue
                        }
                        toClear[clearCount++] = idx
                    }
                }
                if (clearCount > 0) {
                    changed = true
                    for (int i = 0; i < clearCount; i++) img[toClear[i]] = 0
                }
            }
            if (!changed) break
        }

        // 8-bağlı bileşen uzunlukları (µm; iteratif yığın)
        boolean[] visited = new boolean[total]
        int[] stack = new int[Math.max(16, total / 8)]
        double diagUm = umPerPx * Math.sqrt(2.0d)
        java.util.ArrayList<Double> lengths = new java.util.ArrayList<Double>()
        double totalSkelUm = 0.0d

        for (int start = 0; start < total; start++) {
            if (img[start] == 0 || visited[start]) continue
            int sp = 0
            stack[sp++] = start
            visited[start] = true
            int pixCount = 0
            double edgeLen = 0.0d
            while (sp > 0) {
                int idx = stack[--sp]
                pixCount++
                int y = (int) (idx / w)
                int x = idx - y * w
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    int nro = ny * w
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue
                        int nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        int nidx = nro + nx
                        if (img[nidx] == 0) continue
                        if (nidx > idx) {
                            edgeLen += (dx == 0 || dy == 0) ? umPerPx : diagUm
                        }
                        if (!visited[nidx]) {
                            visited[nidx] = true
                            if (sp >= stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2)
                            stack[sp++] = nidx
                        }
                    }
                }
            }
            double lenUm = (pixCount == 1) ? umPerPx : edgeLen
            if (lenUm >= MIN_COMPONENT_UM) {
                lengths.add(Double.valueOf(lenUm))
                totalSkelUm += lenUm
            }
        }

        double conn = 0.0d
        if (totalSkelUm > 0.0d) {
            int steps = 50
            double prevX = 0.0d
            double prevY = 1.0d
            double auc = 0.0d
            for (int s = 1; s <= steps; s++) {
                double xRatio = ((double) s) / steps
                double cut = xRatio * REF_LENGTH_UM
                double above = 0.0d
                for (int i = 0; i < lengths.size(); i++) {
                    double l = lengths.get(i).doubleValue()
                    if (l >= cut) above += l
                }
                double yRatio = above / totalSkelUm
                auc += 0.5d * (prevY + yRatio) * (xRatio - prevX)
                prevX = xRatio
                prevY = yRatio
            }
            conn = Math.max(0.0d, Math.min(1.0d, auc))
        }
        double density = (Double.isFinite(roiAreaMm2) && roiAreaMm2 > 0.0d) ? ((totalSkelUm / 1000.0d) / roiAreaMm2) : Double.NaN
        return [
            connectivity           : Double.valueOf(conn),
            skeletonDensityMmPerMm2: Double.valueOf(density),
            totalSkeletonUm        : Double.valueOf(totalSkelUm)
        ] as Map<String, Object>
    }
}

// Resolve extension UI language; standalone scripts keep their Turkish fallback.
private String workshopText(String key, String fallback) {
    try {
        def bundle = Class.forName('io.github.sbalci.qupath.workshop.WorkshopI18n')
        String translated = bundle.getMethod('t', String.class).invoke(null, key) as String
        return translated == key ? fallback : translated
    } catch (Throwable ignored) {
        return fallback
    }
}
