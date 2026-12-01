/**
 * Sitoplazmik Boya - Tek Tıkla CD68 / Sitoplazmik İHK Kantifikasyonu
 * ----------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 * Atölye için "hızlı deneme" betiği. Sitoplazmik DAB boyamasını (CD68,
 * CD163 ve sitokeratinler gibi belirteçleri) ölçer. Her hücre sitoplazmik DAB yoğunluğuna göre
 * 0 (negatif) / 1+ (zayıf) / 2+ (orta) / 3+ (güçlü) sınıflarına atanır.
 *
 * KULLANIM:
 *   1. CD68 (veya benzeri sitoplazmik DAB) İHK lamını açın
 *   2. Image type → "Brightfield (H-DAB)"
 *   3. [R] tuşu → ~1×1 mm dikdörtgen anotasyon çizin ve SEÇİN
 *   4. Bu betiği çalıştırın → açılan TEK pencerede "Çalıştır"
 *   5. Pencere açık kalır: eşikleri değiştirip "Yeniden say (hızlı)" ile
 *      hücre tespitini TEKRAR ÇALIŞTIRMADAN saniyeler içinde yeniden sınıflandırın
 *
 * NEDEN SİTOPLAZMA FARKLI?
 *   • Sitoplazma çekirdekten **çok daha büyük hacme** sahip
 *   • Aynı miktarda DAB → daha düşük ortalama OD
 *   • Bu yüzden EŞİKLER DAHA DÜŞÜK olmalı:
 *       - Nükleer Ki-67: 0.20 / 0.40 / 0.60
 *       - Sitoplazmik CD68: 0.10 / 0.20 / 0.35  ← bu betik
 *   • Hücre genişletme (cell expansion) DAHA BÜYÜK (7 µm) — sitoplazma hacmini örneklemek için
 */

import qupath.fx.dialogs.Dialogs
import qupath.lib.scripting.QP
import qupath.lib.objects.PathAnnotationObject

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
        workshopText('script.e4f684169f3a', "Önce bir CD68 (veya başka sitoplazmik İHK) lamı açın.")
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

// H-DAB ise ve boya vektörleri eksikse atölye varsayılanını uygula.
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
        double svPix = (svRoi.getBoundsWidth() as double) * (svRoi.getBoundsHeight() as double)
        double svDown = Math.max(1.0d, Math.sqrt(svPix / 16_000_000d))
        // QuPath 0.8 validates readRegion bounds strictly. Check the ROI in double
        // coordinates before ImageRegion.createInstance() truncates a small negative origin.
        // Reject rather than clip: clipping a quantitative stain-vector sample would silently
        // change the sampled field while leaving the user's ROI unchanged.
        double svMinX = svRoi.getBoundsX() as double
        double svMinY = svRoi.getBoundsY() as double
        double svMaxX = svMinX + (svRoi.getBoundsWidth() as double)
        double svMaxY = svMinY + (svRoi.getBoundsHeight() as double)
        int svZ = svRoi.getZ() as int
        int svT = svRoi.getT() as int
        if (svMinX < 0.0d || svMinY < 0.0d ||
                svMaxX > svServer.getWidth() || svMaxY > svServer.getHeight() ||
                svZ < 0 || svZ >= svServer.nZSlices() ||
                svT < 0 || svT >= svServer.nTimepoints()) {
            throw new IllegalArgumentException('Selected stain-vector ROI extends outside the available image plane')
        }
        def svRegion = qupath.lib.regions.ImageRegion.createInstance(svRoi)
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
// 2) Tespit + sonuç toplama tek yerde — pencere kapanmadan tekrar
//    (eşikleri değiştirip) çağrılabilir. Dönüş: [ok, text] | [ok:false, error].
// ──────────────────────────────────────────────────────────────
def finishCytoMetrics = { targetAnnotation, double cyto1, double cyto2, double cyto3, double cellExpansionCyto, double detectElapsed ->
    long t0 = System.currentTimeMillis()
    def cells = targetAnnotation.getChildObjects().findAll { it.isDetection() }
    QP.setIntensityClassifications(cells, "Cytoplasm: DAB OD mean", cyto1, cyto2, cyto3)
    QP.fireHierarchyUpdate()
    def totalCells = cells.size()
    def nNeg = 0, n1 = 0, n2 = 0, n3 = 0
    cells.each { c ->
        def cls = c.getPathClass()?.getName() ?: ""
        if (cls.contains("3+"))      n3++
        else if (cls.contains("2+")) n2++
        else if (cls.contains("1+")) n1++
        else                          nNeg++
    }
    def positives = n1 + n2 + n3
    def positivePct = totalCells > 0 ? 100.0 * positives / totalCells : 0.0
    def hScore = totalCells > 0
        ? (1.0 * n1 + 2.0 * n2 + 3.0 * n3) * 100.0 / totalCells
        : 0.0
    def cal = (QP.getCurrentImageData() ?: imageData).getServer().getPixelCalibration()
    def pixelWidth  = cal.getPixelWidthMicrons()
    def pixelHeight = cal.getPixelHeightMicrons()
    def totalAreaMm2 = 0.0
    def roi = targetAnnotation.getROI()
    if ((pixelWidth > 0) && (pixelHeight > 0) && roi != null)
        totalAreaMm2 = (roi.getArea() * pixelWidth * pixelHeight) / 1_000_000.0
    def totalDensity   = totalAreaMm2 > 0 ? Math.round(totalCells / totalAreaMm2)  : 0L
    def positiveDensity = totalAreaMm2 > 0 ? Math.round(positives / totalAreaMm2) : 0L
    def pctNeg = totalCells > 0 ? 100.0 * nNeg / totalCells : 0.0
    def pct1   = totalCells > 0 ? 100.0 * n1 / totalCells : 0.0
    def pct2   = totalCells > 0 ? 100.0 * n2 / totalCells : 0.0
    def pct3   = totalCells > 0 ? 100.0 * n3 / totalCells : 0.0
    int warnGenericCount = atolyeI('atolye.warnGenericCount', 200)
    def uyari = ""
    if (totalCells < warnGenericCount) {
        uyari = String.format(java.util.Locale.US, workshopText('script.d4cf789a9ab8', '\n⚠️ Sadece %,d hücre — istatistiksel olarak güvenilmez (≥%d önerilir).'), totalCells, warnGenericCount)
    }
    double elapsed = detectElapsed + (System.currentTimeMillis() - t0) / 1000.0
    def text = String.format(java.util.Locale.US,
        workshopText('script.5a1118944ff2', 'CD68 / Sitoplazmik İHK bitti.\n\n') +
        workshopText('script.180d31043f7b', 'Parametreler : 1+=%.2f  2+=%.2f  3+=%.2f  genişletme=%.1f µm\n') +
        "────────────────────────────────────\n" +
        workshopText('script.fd5a45d6ff22', '📊 Hücre dağılımı (n = %,d toplam)\n') +
        "────────────────────────────────────\n" +
        workshopText('script.8bdb8da5d919', '  0  (negatif)        : %,d  (%%%.1f)\n') +
        workshopText('script.7d19001826f1', '  1+ (zayıf)          : %,d  (%%%.1f)\n') +
        workshopText('script.026d1428f1af', '  2+ (orta)           : %,d  (%%%.1f)\n') +
        workshopText('script.2e6b170fda6b', '  3+ (güçlü)          : %,d  (%%%.1f)\n\n') +
        workshopText('script.f465893309dd', '🎯 Bütünleşik metrikler\n') +
        "────────────────────────\n" +
        workshopText('script.5b94c5ef2c93', '  Pozitif yüzdesi       : %%%.1f\n') +
        "  H-score (0–300)       : %.0f\n" +
        workshopText('script.8f9c0d6c4fb7', '  Toplam yoğunluk       : ~%,d hücre/mm²\n') +
        workshopText('script.e233c73268ac', '  CD68+ yoğunluk        : ~%,d hücre/mm²\n') +
        workshopText('script.ea697a56cd04', '  Anotasyon alanı       : %.2f mm²\n') +
        workshopText('script.4ffb245e4266', '  Süre                  : %.1f sn\n\n') +
        workshopText('script.949356b80a55', 'Payda: anotasyonda tespit edilen TÜM hücreler (hücre tipi ayrılmaz).\n') +
        "%s\n" +
        workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.'),
        cyto1, cyto2, cyto3, cellExpansionCyto,
        totalCells,
        nNeg, pctNeg, n1, pct1, n2, pct2, n3, pct3,
        positivePct, hScore, totalDensity, positiveDensity, totalAreaMm2, elapsed,
        uyari
    )
    return [ok:true, text:text]
}

// QuPath'in hücre tespiti, çalıştığı anotasyonun içindeki MEVCUT tespitleri değiştirir;
// yalnızca bunlar sayılır (anotasyonun alt nesnesi olan tespitler).
def countReplaceable = { ann -> ann == null ? 0 : ann.getChildObjects().findAll { it.isDetection() }.size() }

def runDetection = { double cyto1, double cyto2, double cyto3, double cellExpansionCyto, int replaced = 0 ->
    if (!(cyto1 < cyto2 && cyto2 < cyto3))
        return [ok:false, error:workshopText('script.80e3c67757b9', 'Eşik sırası hatalı: 1+ < 2+ < 3+ olmalıdır.')]
    if (!imageTypeOk())
        return [ok:false, error: imageTypeGuidance(), imageTypeIssue:true]
    def selected = QP.getSelectedObject()
    if (selected == null || !(selected instanceof PathAnnotationObject))
        return [ok:false, error:workshopText('script.b32142899c7f', 'Önce ölçmek istediğiniz alan anotasyonunu seçin (üst araç çubuğundan Dikdörtgen [R], Çokgen [P] veya Fırça [B] ile çizip üzerine tıklayın; seçili anotasyonun kenarı SARI görünür).')]
    def targetAnnotation = selected
    double pixelSize       = atolyeD('atolye.pixelSize', 0.5)
    double backgroundRadius = atolyeD('atolye.backgroundRadius', 8.0)
    double medianRadius    = atolyeD('atolye.medianRadius', 0.0)
    double sigma           = atolyeD('atolye.sigma', 1.5)
    double minArea         = atolyeD('atolye.minArea', 10.0)
    double maxArea         = atolyeD('atolye.maxArea', 400.0)
    double detectionThreshold = atolyeD('atolye.detectionThreshold', 0.1)
    boolean watershed      = atolyeB('atolye.watershed', true)
    long t0 = System.currentTimeMillis()
    QP.selectObjects(targetAnnotation)
    QP.runPlugin(
        'qupath.imagej.detect.cells.PositiveCellDetection',
        '{' +
            '"detectionImageBrightfield":"Hematoxylin OD",' +
            '"requestedPixelSizeMicrons":' + pixelSize + ',' +
            '"backgroundRadiusMicrons":' + backgroundRadius + ',' +
            '"medianRadiusMicrons":' + medianRadius + ',' +
            '"sigmaMicrons":' + sigma + ',' +
            '"minAreaMicrons":' + minArea + ',' +
            '"maxAreaMicrons":' + maxArea + ',' +
            '"threshold":' + detectionThreshold + ',' +
            '"watershedPostProcess":' + watershed + ',' +
            '"cellExpansionMicrons":' + cellExpansionCyto + ',' +
            '"includeNuclei":true,' +
            '"smoothBoundaries":true,' +
            '"makeMeasurements":true,' +
            '"thresholdCompartment":"Cytoplasm: DAB OD mean",' +
            '"thresholdPositive1":' + cyto1 + ',' +
            '"thresholdPositive2":' + cyto2 + ',' +
            '"thresholdPositive3":' + cyto3 + ',' +
            '"singleThreshold":false' +
        '}'
    )
    double detectElapsed = (System.currentTimeMillis() - t0) / 1000.0
    def detRes = finishCytoMetrics(targetAnnotation, cyto1, cyto2, cyto3, cellExpansionCyto, detectElapsed)
    if (detRes.ok && replaced > 0)
        detRes.text = String.format(java.util.Locale.US, workshopText('script.d0c7ed3d2fd2', 'Not: önceki %,d hücre değiştirildi.'), replaced) + "\n" + detRes.text
    return detRes
}

// Hızlı yeniden say (tespit YOK): yalnızca mevcut hücreleri yeni eşiklerle sınıflandırır.
def recount = { double cyto1, double cyto2, double cyto3, double cellExpansionCyto ->
    if (!(cyto1 < cyto2 && cyto2 < cyto3))
        return [ok:false, error:workshopText('script.80e3c67757b9', 'Eşik sırası hatalı: 1+ < 2+ < 3+ olmalıdır.')]
    if (!imageTypeOk())
        return [ok:false, error: imageTypeGuidance(), imageTypeIssue:true]
    def selected = QP.getSelectedObject()
    if (selected == null || !(selected instanceof PathAnnotationObject))
        return [ok:false, error:workshopText('script.b32142899c7f', 'Önce ölçmek istediğiniz alan anotasyonunu seçin (üst araç çubuğundan Dikdörtgen [R], Çokgen [P] veya Fırça [B] ile çizip üzerine tıklayın; seçili anotasyonun kenarı SARI görünür).')]
    def existing = selected.getChildObjects().findAll { it.isDetection() }
    if (existing.isEmpty())
        return [ok:false, error:workshopText('script.c6c7df5dba6e', 'Bu anotasyonda hücre tespiti yok. Önce "Çalıştır" ile tespit yapın, sonra "Yeniden say (hızlı)" kullanın.')]
    return finishCytoMetrics(selected, cyto1, cyto2, cyto3, cellExpansionCyto, 0.0)
}

// Headless: tek sefer atölye varsayılanlarıyla çalıştır + yazdır.
if (isHeadless) {
    // Tespit mevcut hücreleri DEĞİŞTİRİR: soru sorulamaz, açık onay (-a mevcut=degistir) gerekir.
    def hlMode = headlessArg('mevcut')
    if (hlMode != null && hlMode != 'degistir') {
        println String.format(java.util.Locale.US, workshopText('script.25b257bce6d1', 'DURDU: -a mevcut için geçersiz değer "%s" (yalnızca degistir kabul edilir). Hiçbir şey değiştirilmedi.'), hlMode)
        return
    }
    def hlSel = QP.getSelectedObject()
    int hlPrev = (hlSel instanceof PathAnnotationObject && imageTypeOk()) ? countReplaceable(hlSel) : 0
    if (hlPrev > 0 && hlMode != 'degistir') {
        println String.format(java.util.Locale.US, workshopText('script.b1cf692ac056', 'DURDU: hedef anotasyonda zaten %,d hücre tespiti var. Hiçbir şey değiştirilmedi. Bu hücrelerin (elle yapılmış sınıf ve düzeltmeler dahil) değiştirilmesini kabul ediyorsanız -a mevcut=degistir ile yeniden çalıştırın.'), hlPrev)
        return
    }
    def r = runDetection(
        atolyeD('atolye.cyto1', 0.10),
        atolyeD('atolye.cyto2', 0.20),
        atolyeD('atolye.cyto3', 0.35),
        atolyeD('atolye.cellExpansionCyto', 7.0),
        hlPrev
    )
    println r.ok ? r.text : ("Hata: " + r.error)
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
        stage.setTitle(workshopText('script.228ccf860ca4', 'Sitoplazmik Boya - CD68 / Sitoplazmik İHK kantifikasyonu'))
        stage.setAlwaysOnTop(true)

        def title = new javafx.scene.control.Label(workshopText('script.77f6678df1c3', 'CD68 / Sitoplazmik İHK kantifikasyonu'))
        title.setStyle('-fx-font-size: 14px; -fx-font-weight: bold;')
        def info = new javafx.scene.control.Label(
            workshopText('script.9fd4af8ce38e', 'Bir dikdörtgen anotasyon (R) çizip SEÇİN (kenarı sarı), sonra "Çalıştır".\n' +
            'Eşik değiştirince "Yeniden say (hızlı)" tespiti tekrarlamadan saniyeler içinde günceller.'))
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
        def spCyto1 = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.cyto1', 0.10), 0.01)
        def spCyto2 = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.cyto2', 0.20), 0.01)
        def spCyto3 = new javafx.scene.control.Spinner(0.0, 2.0, atolyeD('atolye.cyto3', 0.35), 0.01)
        def spExp   = new javafx.scene.control.Spinner(0.0, 20.0, atolyeD('atolye.cellExpansionCyto', 7.0), 0.5)
        [spCyto1, spCyto2, spCyto3, spExp].each { sp ->
            sp.setEditable(true); sp.setPrefWidth(110)
            sp.focusedProperty().addListener({ obs, was, now -> if (!now) commitSpinner(sp) } as javafx.beans.value.ChangeListener)
        }
        def grid = new javafx.scene.layout.GridPane()
        grid.setHgap(8); grid.setVgap(6); grid.setPadding(new javafx.geometry.Insets(6))
        grid.addRow(0, new javafx.scene.control.Label(workshopText('script.24c882487fa5', '1+ eşiği (zayıf, DAB OD)')), spCyto1)
        grid.addRow(1, new javafx.scene.control.Label(workshopText('script.27657aeeb615', '2+ eşiği (orta, DAB OD)')), spCyto2)
        grid.addRow(2, new javafx.scene.control.Label(workshopText('script.f442dcf8feff', '3+ eşiği (güçlü, DAB OD)')), spCyto3)
        grid.addRow(3, new javafx.scene.control.Label(workshopText('script.54ce968f12fc', 'Hücre genişletme (µm)')), spExp)
        def adv = new javafx.scene.control.TitledPane(workshopText('script.782a54764f62', '⚙ Gelişmiş ayarlar — eşikler'), grid)
        adv.setExpanded(false); adv.setAnimated(false)

        def status = new javafx.scene.control.Label(workshopText('script.86bb45e59294', 'Hazır.'))
        def progress = new javafx.scene.control.ProgressBar()
        progress.setMaxWidth(Double.MAX_VALUE); progress.setVisible(false); progress.setManaged(false)
        def resultArea = new javafx.scene.control.TextArea()
        resultArea.setEditable(false); resultArea.setWrapText(false); resultArea.setPrefRowCount(12)
        resultArea.setPromptText(workshopText('script.4adde9b85aed', 'Sonuçlar burada görünecek…'))
        resultArea.setStyle("-fx-font-family: 'Consolas','Menlo','Courier New',monospace; -fx-font-size: 12px;")

        def runBtn = new javafx.scene.control.Button(workshopText('script.79ef801ff99f', 'Çalıştır')); runBtn.setDefaultButton(true)
        def recountBtn = new javafx.scene.control.Button(workshopText('script.12c291ed7b57', 'Yeniden say (hızlı)')); recountBtn.setDisable(!hasDetections.get())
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
                status.setStyle(''); status.setText(workshopText('script.0d10b0792204', 'Tamamlandı ✅ — eşikleri değiştirip "Yeniden say (hızlı)" deneyin.'))
                resultArea.setText(res.text)
            } else if (res.imageTypeIssue) {
                status.setStyle('-fx-text-fill: -qp-script-error-color;')
                status.setText(workshopText('script.d6e9c7dd78f5', "⚠ Görüntü tipi 'Brightfield (H-DAB)' değil — tek tıkla düzeltebilirsiniz."))
                resultArea.setText(res.error)
                fixTypeBtn.setVisible(true); fixTypeBtn.setManaged(true)
            } else {
                status.setStyle('-fx-text-fill: -qp-script-error-color;'); status.setText('⚠ ' + res.error)
            }
        }

        runBtn.setOnAction({
            [spCyto1, spCyto2, spCyto3, spExp].each { commitSpinner(it) }
            double c1  = spCyto1.getValue() as double
            double c2  = spCyto2.getValue() as double
            double c3  = spCyto3.getValue() as double
            double exp = spExp.getValue() as double
            // Tespit, seçili anotasyondaki mevcut hücreleri DEĞİŞTİRİR: tespitten ÖNCE sorulur.
            def selNow = QP.getSelectedObject()
            int nPrev = (selNow instanceof PathAnnotationObject && imageTypeOk() && c1 < c2 && c2 < c3) ? countReplaceable(selNow) : 0
            if (nPrev > 0) {
                boolean okReplace = confirmReplaceCells(workshopText('script.c8cded1ce05d', 'Önceki hücre tespitleri değiştirilecek'),
                    String.format(java.util.Locale.US, workshopText('script.461bbed70a95', 'Seçili anotasyonda zaten %,d hücre bulunuyor; tespit bunları, elle yapılmış sınıf ve düzeltmeler dahil, değiştirecek.\n\nYalnız eşikleri değiştirmek istiyorsanız "İptal" deyip "Yeniden say (hızlı)" düğmesini kullanın; bu düğme hücreleri silmez.\n\nDevam edilsin mi? ("Tamam" = değiştir, "İptal" = hiçbir şey çalıştırılmaz)'), nPrev))
                if (!okReplace) {
                    status.setStyle(''); status.setText(workshopText('script.0bce6aa77f6b', 'İptal edildi — hiçbir şey çalıştırılmadı, mevcut hücreler korundu.'))
                    return
                }
            }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.1133be217276', 'Hücreler tespit ediliyor…'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            def worker = new Thread({
                def res = runDetection(c1, c2, c3, exp, nPrev)
                javafx.application.Platform.runLater { handleResult(res) }
            }, 'Modul5Detect')
            worker.setDaemon(true); worker.start()
        })

        recountBtn.setOnAction({
            [spCyto1, spCyto2, spCyto3, spExp].each { commitSpinner(it) }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.001dd7d79da4', 'Yeniden sayılıyor… (tespit yok, yalnızca sınıflandırma)'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            double c1  = spCyto1.getValue() as double
            double c2  = spCyto2.getValue() as double
            double c3  = spCyto3.getValue() as double
            double exp = spExp.getValue() as double
            def worker = new Thread({
                def res = recount(c1, c2, c3, exp)
                javafx.application.Platform.runLater { handleResult(res) }
            }, 'Modul5Recount')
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
        stage.setScene(new javafx.scene.Scene(root, 560, 540))
        stage.show()
    } catch (Throwable t) {
        Dialogs.showErrorMessage(workshopText('script.055f90a90b2f', 'Sitoplazmik boya modülü açılamadı'), t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: ''))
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
