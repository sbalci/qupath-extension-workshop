/**
 * Membran Boya (HER2) - Tek Tıkla HER2 / Membran İHK Skorlaması
 * ---------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 * Atölye için "hızlı deneme" betiği. Seçilen anotasyon içinde HER2 (veya
 * E-kadherin, β-katenin gibi başka bir membran İHK boyamasını) skorlar.
 *
 * BİRİNCİL METRİK — PİKSEL BAZLI H-SCORE (Cellpose gerektirmez):
 *   Seçili (tümör) anotasyon içindeki her piksel DAB OD üzerinden
 *   Negative / 1+ / 2+ / 3+ olarak sınıflanır → alan ağırlıklı H-score.
 *   Hücre tespitinden bağımsız, her zaman çalışır.
 *   Eşikler: 0.10 / 0.30 / 0.60 OD (atölye varsayılanı), 0.05 H OD maskesi.
 *   → Lam-spesifik kalibrasyon için referans noktaları kullanın.
 *
 * İKİNCİL METRİK — HÜCRE BAZLI (karşılaştırma, isteğe bağlı):
 *   Cellpose ya da WatershedCellMembraneDetection ile hücreler tespit edilir,
 *   "Membrane: DAB OD mean" ölçümüyle 0/1+/2+/3+ olarak sınıflanır.
 *   Cellpose / Python yoksa veya hata oluşursa bu adım atlanır — birincil
 *   piksel H-score zaten hesaplanmış olacaktır.
 *   Eşikler: 0.15 / 0.40 / 0.70 OD (Membrane: DAB OD mean).
 *
 * KULLANIM:
 *   1. HER2 İHK lamını açın
 *   2. Image type → "Brightfield (H-DAB)" olduğundan emin olun
 *   3. [R] tuşu → TÜMÖR (epitel) içeren ~1×1 mm dikdörtgen anotasyon çizin
 *      ve SEÇİN (kenarı sarı görünür)
 *   4. Bu betiği çalıştırın → açılan TEK pencerede "Çalıştır"
 *   5. Pencere açık kalır: eşikleri değiştirip (Gelişmiş ayarlar) tekrar
 *      çalıştırabilirsiniz; sonuçlar aynı pencerede güncellenir
 *
 * CELLPOSE KURULUMU (isteğe bağlı — ikincil hücre bazlı metrik için):
 *   • qupath-extension-cellpose JAR + Python + `cellpose` paketi
 *   • Detaylar: https://atolye.patoloji.dev/kaynaklar.html#ileri-kurulumlar
 *
 * KAYNAKLAR:
 *   • Piksel H-score betiği (Sara McArdle): github.com/saramcardle/Image-Analysis-Scripts
 *   • Yöntem makalesi: Ram et al., PLoS One 2021 — doi.org/10.1371/journal.pone.0245638
 *   • Membran bütünlüğü sınırı: Sode et al., Histopathology 2023 — doi.org/10.1111/his.14877
 *   • Hücre oranı eşikli membranöz örnek (FRα, over HGSC): Grillini et al., Histopathology 2026 — doi.org/10.1111/his.70326
 *   • Cellpose builder JavaDoc: biop.github.io/qupath-extension-cellpose
 *   • Watershed plugin: javadoc/docs/qupath/imagej/detect/cells/WatershedCellMembraneDetection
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
// Cellpose algıla
// ──────────────────────────────────────────────────────────────
def cellposeHere = false
try {
    Class.forName('qupath.ext.biop.cellpose.Cellpose2D', false, this.class.classLoader)
    cellposeHere = true
} catch (Throwable ignored) { /* not installed */ }

// ──────────────────────────────────────────────────────────────
// 2) Tespit + sonuç toplama tek yerde — pencere kapanmadan tekrar
//    (eşikleri değiştirip) çağrılabilir.
//    Parametreler:
//      m1/m2/m3   — hücre membran DAB OD eşikleri (1+/2+/3+)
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

    // ── 4b) Hücre bazlı H-score — İKİNCİL, non-blocking ──
    //        Membran-aware hücre tespiti: Cellpose öncelikli, Watershed yedek.
    //        Herhangi bir hata → cellBasedOk = false, atlanır. Birincil piksel
    //        sonucu etkilenmez.

    // Tüm hücre bazlı değişkenleri try bloğunun DIŞINDA tanımla
    // (result window her iki durumda da bunlara erişir)
    boolean cellBasedOk = true
    String detector = "—"
    int totalCells = 0, n0 = 0, n1 = 0, n2 = 0, n3 = 0
    double hScore = 0.0
    double cellElapsed = 0.0

    // Atölye parametreleri (hücre bazlı)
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
            def cellposeAvailable = cellposeHere
            if (!cellposeAvailable) {
                println "Cellpose eklentisi bulunamadı → WatershedCellMembraneDetection'a düşülüyor."
            }

            detector = cellposeAvailable ? "Cellpose (cyto3, DAB + H OD)" : workshopText('script.b6d2559996ac', 'WatershedCellMembraneDetection (DAB-temelli)')
            println "Hücre bazlı tespit başlatılıyor (ikincil)..."
            println "  • Dedektör: ${detector}"
            println "  • Grup eşikleri (Membrane: DAB OD mean): ${m1} / ${m2} / ${m3}"
            println "  • Hücre genişletme (cell expansion): ${cellExpansion} µm"

            QP.selectObjects(targetAnnotation)

            // Yardımcı kapatma: Watershed-tabanlı yedek dedektör.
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
                        '"limitExpansionByNucleusSize":false,' +
                        '"includeNuclei":true,' +
                        '"smoothBoundaries":false,' +
                        '"makeMeasurements":true' +
                    '}'
                )
            }

            if (cellposeAvailable) {
                def innerScript = """
                    import qupath.ext.biop.cellpose.Cellpose2D
                    import qupath.lib.scripting.QP
                    import qupath.opencv.ops.ImageOps

                    def stainVectors = QP.getCurrentImageData().getColorDeconvolutionStains()

                    def cellpose = Cellpose2D.builder("${cellposeModel}")
                        .pixelSize(${pixelSize})
                        .preprocess(
                            ImageOps.Channels.deconvolve(stainVectors),
                            ImageOps.Channels.extract(1, 0)   // 1=DAB (cyto), 0=Hematoxylin (nuclei)
                        )
                        .cellposeChannels(1, 2)               // Cellpose CLI: --chan 1 (DAB) --chan2 2 (H)
                        .normalizePercentilesGlobal(0.1, 99.8, 10)
                        .diameter(${cellposeDiameter})
                        .cellExpansion(${cellExpansion})
                        .measureShape()
                        .measureIntensity()
                        .build()

                    cellpose.detectObjects(QP.getCurrentImageData(), QP.getSelectedObjects())
                """
                try {
                    new groovy.lang.GroovyShell(this.class.classLoader).evaluate(innerScript)
                } catch (Throwable cellposeError) {
                    def reason = cellposeError.getMessage() ?: cellposeError.getClass().getSimpleName()
                    println "⚠ Cellpose çalıştırılamadı: ${reason}"
                    println "→ WatershedCellMembraneDetection yedeğine düşülüyor."
                    if (!isHeadless) {
                        def cpMsg = String.format(java.util.Locale.US, workshopText('script.14ae5da27c97', 'Cellpose çalıştırılamadı; hücre bazlı tespit Watershed yöntemiyle sürdürüldü (sonuç metninde dedektör adı yazar), piksel tabanlı H-score etkilenmedi. Cellpose\'u kullanmak için ortamı denetleyin: Extensions → Atölye → Yardımcılar → Hücre ve çekirdek tespiti → Cellpose hücre/çekirdek tespiti sihirbazı.\nTeknik ayrıntı: %s'), String.valueOf(reason))
                        javafx.application.Platform.runLater { qupath.fx.dialogs.Dialogs.showWarningNotification(workshopText('script.a8c1a833bf41', 'Cellpose çalıştırılamadı'), cpMsg) }
                    }
                    cellposeAvailable = false
                    detector = workshopText('script.d4ac7dfb91fc', 'WatershedCellMembraneDetection (Cellpose başarısız oldu)')
                    def partial = targetAnnotation.getChildObjects().findAll { it.isDetection() }
                    if (!partial.isEmpty()) {
                        QP.removeObjects(partial, true)
                    }
                    QP.selectObjects(targetAnnotation)
                    runWatershedFallback()
                }
            } else {
                runWatershedFallback()
            }
        }

        // Cell-by-cell intensity classification by membrane DAB OD (yalnız hedef anotasyondaki hücreler)
        // Creates classes: "Negative", "1+", "2+", "3+"
        def cells = targetAnnotation.getChildObjects().findAll { it.isDetection() }
        def measuredCells = cells.findAll { c ->
            def v = c.measurements["Membrane: DAB OD mean"]
            v != null && Double.isFinite((v as Number).doubleValue())
        }
        if (cells.isEmpty() || measuredCells.isEmpty()) {
            throw new IllegalStateException(
                "Hücre nesnelerinde geçerli 'Membrane: DAB OD mean' ölçümü bulunamadı " +
                "(toplam tespit=${cells.size()}, ölçülü=${measuredCells.size()}). " +
                "Hücre genişletme (cell expansion) ve yoğunluk ölçümlerini kontrol edin."
            )
        }
        int missingMembraneCount = cells.size() - measuredCells.size()
        if (missingMembraneCount > 0) {
            println "⚠ ${missingMembraneCount} hücrede sonlu 'Membrane: DAB OD mean' yok; hücre bazlı H-score yalnız ${measuredCells.size()} ölçülü hücre üzerinden hesaplandı."
        }
        QP.setIntensityClassifications(measuredCells, "Membrane: DAB OD mean", m1, m2, m3)
        QP.fireHierarchyUpdate()

        cellElapsed = (System.currentTimeMillis() - t0) / 1000.0

        // Hücre sayımı (yalnız ölçülü hücreler üzerinden — eksik ölçüm sahte 0/300 üretmez)
        totalCells = measuredCells.size()

        measuredCells.each { c ->
            def cls = c.getPathClass()?.getName() ?: ""
            if (cls.contains("3+"))      n3++
            else if (cls.contains("2+")) n2++
            else if (cls.contains("1+")) n1++
            else                          n0++
        }

        def pct = { count -> totalCells > 0 ? 100.0 * count / totalCells : 0.0 }
        hScore = pct(n1) + 2.0 * pct(n2) + 3.0 * pct(n3)

        println "  Hücre bazlı H-score: ${String.format(java.util.Locale.US, '%.0f', hScore)} / 300  (${totalCells} hücre, ${String.format(java.util.Locale.US, '%.1f', cellElapsed)} sn)"
        if (cellposeAvailable && cellExpansion > 0) {
            println "  ⓘ Not: BIOP Cellpose2D içinde .cellExpansion(${String.format(java.util.Locale.US, '%.1f', cellExpansion)}) µm uygulandı; tam hücre maskesi üzerinde ek genişletme komşu sitoplazma/membran taşmasına yol açabilir."
        }

    } catch (Throwable cellErr) {
        cellBasedOk = false
        def reason = cellErr.getMessage() ?: cellErr.getClass().getSimpleName()
        println "⚠ Hücre bazlı tespit atlandı: ${reason}"
        println "  Birincil piksel H-score sonucu etkilenmedi."
        if (!isHeadless) {
            def cbMsg = String.format(java.util.Locale.US, workshopText('script.540c7a7a0d5c', 'Hücre bazlı tespit atlandı; piksel tabanlı H-score yine de hesaplandı ve geçerlidir. Hücre bazlı karşılaştırma gerekiyorsa ortamı denetleyin (Extensions → Atölye → Ortam kontrolü…) ve aracı yeniden çalıştırın.\nTeknik ayrıntı: %s'), String.valueOf(reason))
            javafx.application.Platform.runLater { qupath.fx.dialogs.Dialogs.showWarningNotification(workshopText('script.0cbb791f2c5b', 'Hücre bazlı tespit atlandı'), cbMsg) }
        }
    }

    // ── 5) Sonuç dizesi ──
    // Per-cell percentages (safe: totalCells=0 when cellBasedOk=false → all 0.0)
    def pct0Cell = totalCells > 0 ? 100.0 * n0 / totalCells : 0.0
    def pct1Cell = totalCells > 0 ? 100.0 * n1 / totalCells : 0.0
    def pct2Cell = totalCells > 0 ? 100.0 * n2 / totalCells : 0.0
    def pct3Cell = totalCells > 0 ? 100.0 * n3 / totalCells : 0.0

    // Piksel bazlı blok (her zaman)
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
        String.format(java.util.Locale.US, workshopText('script.aa5a4cb20e8a', '  Eşikler: DAB [%s / '), String.format(java.util.Locale.US, '%.2f', pixDABthresholds[0])) +
                        "${String.format(java.util.Locale.US, '%.2f', pixDABthresholds[1])} / " +
                        "${String.format(java.util.Locale.US, '%.2f', pixDABthresholds[2])}] OD," +
                  "  H mask ${String.format(java.util.Locale.US, '%.2f', pixHthreshold)} OD\n" +
        (pixCalibrated
            ? String.format(java.util.Locale.US, workshopText('script.7bb486751399', '  Alan (boyalı)    : %s µm²\n'), String.format(java.util.Locale.US, '%,.0f', pxAreaDenom))
            : String.format(java.util.Locale.US, workshopText('script.7bb486751399', '  Alan (boyalı)    : %s µm²\n'), String.format(java.util.Locale.US, '%,.0f', pxAreaDenom)).replace('µm²', 'px²')) +
        workshopText('script.0ab1c9e7a7c9', '  Bölge            : seçili ROI · ') + (pixCalibrated ? "${String.format(java.util.Locale.US, '%.2f', areaMm2)} mm²" : workshopText('script.cbb528582308', 'kalibre değil')) +
                            String.format(java.util.Locale.US, workshopText('script.74b8a02c36f7', '  (süre: %s sn)\n\n'), String.format(java.util.Locale.US, '%.1f', pixElapsed))

    // Hücre bazlı blok (koşullu)
    def cellBlock
    if (cellBasedOk) {
        def uyari = totalCells < warnCount
            ? String.format(java.util.Locale.US, workshopText('script.5f6e404b4f57', '\n  Not: %s hücre < %s'), String.format(java.util.Locale.US, '%,d', totalCells), String.format(java.util.Locale.US, '%,d', warnCount)) +
              workshopText('script.11becc090344', ' — küçük örneklem; istatistiksel güvenilirlik sınırlı.')
            : ""
        cellBlock =
            "═══════════════════════════════════════════════════════════\n" +
            String.format(java.util.Locale.US, workshopText('script.70544f9f3e4d', '  Hücre bazlı  (karşılaştırma · ring) — %s\n'), detector) +
            "═══════════════════════════════════════════════════════════\n" +
            "  H-score          : ${String.format(java.util.Locale.US, '%.0f', hScore)} / 300\n" +
            String.format(java.util.Locale.US, workshopText('script.6adfbf38aec8', '  Toplam hücre     : %s\n'), String.format(java.util.Locale.US, '%,d', totalCells)) +
            "  0  (negatif)     : ${String.format(java.util.Locale.US, '%,d', n0)}  (%${String.format(java.util.Locale.US, '%.1f', pct0Cell)})\n" +
            String.format(java.util.Locale.US, workshopText('script.73726edf6fd2', '  1+ (zayıf)       : %s  (%%%s)\n'), String.format(java.util.Locale.US, '%,d', n1), String.format(java.util.Locale.US, '%.1f', pct1Cell)) +
            "  2+ (orta)        : ${String.format(java.util.Locale.US, '%,d', n2)}  (%${String.format(java.util.Locale.US, '%.1f', pct2Cell)})\n" +
            String.format(java.util.Locale.US, workshopText('script.009f9b9bee52', '  3+ (güçlü)       : %s  (%%%s)\n'), String.format(java.util.Locale.US, '%,d', n3), String.format(java.util.Locale.US, '%.1f', pct3Cell)) +
            String.format(java.util.Locale.US, workshopText('script.f8a1024f6cd7', '  Süre             : %s sn%s\n'), String.format(java.util.Locale.US, '%.1f', cellElapsed), uyari) +
            workshopText('script.37547b709511', '  ⓘ İki yöntem farklıysa: ring sitoplazma/eksik membranı yanlış örnekleyebilir.\n\n')
    } else {
        cellBlock = workshopText('script.c48f93f399d1', 'Hücre bazlı karşılaştırma atlandı (Cellpose/Watershed yok ya da hata).\n\n')
    }

    // Bütünlük notu (her zaman)
    def completenessNote =
        "───────────────────────────────────────────────────────────\n" +
        workshopText('script.9b038f83e1b5', 'Not: Bu betik membran boyamasının GÜCÜNÜ ölçer; membranın\n') +
        workshopText('script.bbaa63537a0d', 'kaç hücrede TAM çevrelendiğini (bütünlük) ÖLÇMEZ. (Sode 2023)\n\n')

    // Büyük ROI uyarısı (koşullu — boş string ise eklenmez)
    def roiWarn = roiWarnStr.isEmpty() ? "" : roiWarnStr + "\n"

    // Son uyarı satırı
    def finalDisclaimer = workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')

    def fullText = pixBlock + cellBlock + completenessNote + roiWarn + finalDisclaimer

    println "─────────────────────────────────────"
    println "Tamamlandı:"
    println "  Piksel H-score: ${String.format(java.util.Locale.US, '%.0f', pixelHScore)} / 300"
    println "    Neg:${String.format(java.util.Locale.US, '%.1f', pxPctNeg)}% | 1+:${String.format(java.util.Locale.US, '%.1f', pxPct1)}% | 2+:${String.format(java.util.Locale.US, '%.1f', pxPct2)}% | 3+:${String.format(java.util.Locale.US, '%.1f', pxPct3)}%"
    if (cellBasedOk) {
        println "  Hücre (n=${totalCells}) | H-score: ${String.format(java.util.Locale.US, '%.0f', hScore)}"
        println "  0:${n0} (${String.format(java.util.Locale.US, '%.1f', pct0Cell)}%) | 1+:${n1} (${String.format(java.util.Locale.US, '%.1f', pct1Cell)}%) | 2+:${n2} (${String.format(java.util.Locale.US, '%.1f', pct2Cell)}%) | 3+:${n3} (${String.format(java.util.Locale.US, '%.1f', pct3Cell)}%)"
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
            workshopText('script.cc9c09df8737', 'Bir TÜMÖR (epitel) anotasyonu çizip SEÇİN (kenarı sarı), sonra "Çalıştır".\n' +
            'Birincil metrik piksel bazlı H-score (her zaman çalışır); hücre bazlı ring\n' +
            'H-score isteğe bağlıdır (Cellpose varsa kullanılır, yoksa Watershed ile çalışır).\n' +
            'Eşikleri değiştirince "Eşikleri yeniden uygula (hızlı)" ile hücre tespitini tekrarlamadan güncelleyebilirsiniz.'))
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
        // 7 spinner: Membran 1+/2+/3+, Piksel DAB 1+/2+/3+, Piksel H maskesi
        def spM1  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.membrane1', 0.15), 0.01)
        def spM2  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.membrane2', 0.40), 0.01)
        def spM3  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.membrane3', 0.70), 0.01)
        def spPD1 = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixDab1',   0.10), 0.01)
        def spPD2 = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixDab2',   0.30), 0.01)
        def spPD3 = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixDab3',   0.60), 0.01)
        def spPH  = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.pixHmask',  0.05), 0.01)
        [spM1, spM2, spM3, spPD1, spPD2, spPD3, spPH].each { sp ->
            sp.setEditable(true); sp.setPrefWidth(110)
            sp.focusedProperty().addListener({ obs, was, now -> if (!now) commitSpinner(sp) } as javafx.beans.value.ChangeListener)
        }

        def grid = new javafx.scene.layout.GridPane()
        grid.setHgap(8); grid.setVgap(6); grid.setPadding(new javafx.geometry.Insets(6))
        grid.addRow(0, new javafx.scene.control.Label('Membran 1+ (DAB OD mean)'), spM1)
        grid.addRow(1, new javafx.scene.control.Label('Membran 2+ (DAB OD mean)'), spM2)
        grid.addRow(2, new javafx.scene.control.Label('Membran 3+ (DAB OD mean)'), spM3)
        grid.addRow(3, new javafx.scene.control.Label(workshopText('script.64320414ea09', 'Piksel 1+ (DAB OD)')),        spPD1)
        grid.addRow(4, new javafx.scene.control.Label(workshopText('script.db7110521ee3', 'Piksel 2+ (DAB OD)')),        spPD2)
        grid.addRow(5, new javafx.scene.control.Label(workshopText('script.0e2a812ea5da', 'Piksel 3+ (DAB OD)')),        spPD3)
        grid.addRow(6, new javafx.scene.control.Label(workshopText('script.0ef97383e4bf', 'Piksel H maskesi (OD)')),     spPH)
        def adv = new javafx.scene.control.TitledPane(workshopText('script.782a54764f62', '⚙ Gelişmiş ayarlar — eşikler'), grid)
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
            [spM1, spM2, spM3, spPD1, spPD2, spPD3, spPH].each { commitSpinner(it) }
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
            [spM1, spM2, spM3, spPD1, spPD2, spPD3, spPH].each { commitSpinner(it) }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.c6392ec5569a', 'Eşikler yeniden uygulanıyor… (hücre tespiti tekrarlanmaz)'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            double m1  = spM1.getValue()  as double
            double m2  = spM2.getValue()  as double
            double m3  = spM3.getValue()  as double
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
