/**
 * Nükleer Boya (Ki-67) - Tek Tıkla Ki-67 / Nükleer İHK Kantifikasyonu
 * --------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 * Atölye için "hızlı deneme" betiği. Seçilen anotasyon içinde
 * Ki-67 ve benzeri nükleer DAB boyamalarını (p53 hariç — marker-özgü bir
 * iş akışı gerektirir) otomatik olarak skorlar ve **Ki-67 LI**
 * (etiketleme indeksi) ile grup dağılımını kaydeder.
 *
 * KULLANIM:
 *   1. Ki-67 (veya başka nükleer DAB) İHK lamını açın
 *   2. Image type → "Brightfield (H-DAB)" olduğundan emin olun
 *      ([Image → Image type → Brightfield (H-DAB)])
 *   3. [R] tuşu → tümör içeren ~1×1 mm dikdörtgen anotasyon çizin ve SEÇİN
 *   4. Bu betiği çalıştırın → açılan TEK pencerede "Çalıştır"
 *   5. Pencere açık kalır: eşikleri değiştirip "Yeniden say (hızlı)" ile
 *      hücre tespitini TEKRAR ÇALIŞTIRMADAN saniyeler içinde yeniden sınıflandırın.
 *      "Öğretim modu" açıkken varsayılan ↔ sizin eşik karşılaştırması da gösterilir
 *      (parametrenin etkisini görmek için — HMS-IAC keşif yöntemiyle aynı mantık).
 *
 * NE YAPAR:
 *   • Atölye boya vektörleri ile çekirdek-yoğun DAB sinyalini ayırır
 *   • Her çekirdeği Negative / 1+ / 2+ / 3+ olarak sınıflar
 *     (eşikler: 0.2 / 0.4 / 0.6 OD)
 *   • Pozitif yüzdesini (Ki-67 LI), grup dağılımını ve hücre yoğunluğunu hesaplar
 *
 * NE YAPMAZ:
 *   • Boya vektörlerinizi otomatik tahmin etmez — önceden ayarlanmış olmalı
 *     ya da QuPath'in varsayılan H-DAB vektörlerini kullanır
 *
 * YÖNTEM REFERANSLARI:
 *   • Dowsett M et al. (2011), J Natl Cancer Inst 103(22):1656–1664 — IKWG sayma
 *     standardı (≥500–1.000 invaziv tümör hücresi). doi:10.1093/jnci/djr393
 *   • Nielsen TO et al. (2021), J Natl Cancer Inst 113(7):808–819 — güncellenmiş
 *     IKWG önerileri (analitik geçerlilik, global skorlama). doi:10.1093/jnci/djaa201
 *   • Skjervold AH et al. (2022), Diagn Pathol — manuel vs dijital uyum
 *     doi:10.1186/s13000-022-01225-4
 *   • Acs B et al. (2019), Lab Invest 99(1):107–117 (çevrim içi Ekim 2018) — platform/
 *     gözlemci arası Ki-67 yeniden-üretilebilirliği. doi:10.1038/s41374-018-0123-7
 *   • Catteau X et al. (2023), Technol Cancer Res Treat — dijital Ki-67 yalnızca
 *     patolog-işaretli bölgede manuel skorla uyumlu. doi:10.1177/15330338231169603
 *   • Spyretos C et al. (2026), J Neuropathol Exp Neurol 85(5):475–486 — StarDist
 *     ile tam otomatik, proje-ölçeğinde Ki-67 LI. doi:10.1093/jnen/nlaf163
 *   • Arayüz tarafı eğitimi (cancer-informatics.org, J. Cieślik et al., CC-BY-SA):
 *     cancer-informatics.org/docs/ai/qupath_04_ki67_index/
 *
 * EŞİK HASSASİYETİ:
 *   • Pozitif %, aynı lamda yalnızca tespit + DAB eşiği değiştiğinde ~%3.7 →
 *     ~%24 arası oynayabilir ve tarayıcıya göre farklılaşır (Bankhead 2022
 *     parametre-duyarlılık örneği). Karşılaştırılan tüm lamlarda aynı
 *     parametreleri kullanın; boya vektörlerini her tarayıcı için yeniden
 *     kestirin ([Analyze → Estimate stain vectors]).
 *
 * EŞİK SEÇİMİ (tahmin etmeyin, ölçün):
 *   • Sınırda pozitif bir çekirdeği çift tıklayıp "Nucleus: DAB OD mean"
 *     değerini okuyun ve 1+ eşiğini onun hemen altına koyun. Koyu pozitif bir
 *     çekirdekte aynısını yapıp 3+ eşiğini belirleyin, ortası 2+. Böylece
 *     eşikler bu lamdaki gerçek OD'ye dayanır — varsayılan bir tahmine değil.
 *     Bu pencerede eşikleri değiştirip "Yeniden say (hızlı)" ile yeniden-tespit
 *     olmadan doğrulayabilirsiniz.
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
        workshopText('script.f5ece35a37a0', "Önce bir Ki-67 İHK lamı açın, sonra bu betiği tekrar çalıştırın.")
    )
    return
}

// Image type kontrolü (Brightfield (H-DAB) zorunlu — DAB ayrımı için).
// Modal pencere yerine: aşağıdaki pencere her zaman açılır; tip yanlışsa kullanıcı
// pencere içinde yönlendirilir, Image panelinden tipi düzeltip "Çalıştır"a tekrar
// basabilir (her çalıştırmada yeniden denetlenir — pencere kapanmaz).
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

// H-DAB ise ve "Hematoxylin" adlı boya yoksa atölye varsayılanı GEREKİR — ama varsayılanı
// uygulamak lamın MEVCUT boya vektörlerini değiştirir. Bu yüzden SORULUR; sessizce yapılmaz.
// (Yanlış tipteki lamları otomatik dönüştürmeyiz — yönlendirme pencerede gösterilir.)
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
// 1b) Boya vektörü önerisi + tek tıklamalı tahmin (tüm DAB-OD modüllerinde aynı blok).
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
// 2) Ölçüm + sonuç oluşturma — paylaşılan yardımcılar.
//    Hücreler "Nucleus: DAB OD mean" sütununda sınıflandırılır (3a/3b/7 nükleer).
//    Eşik değişince hücre tespitini yeniden çalıştırmak yerine sadece bu sütun
//    üzerinden yeniden sınıflandırırız (setIntensityClassifications) — saniyeler
//    yerine milisaniyeler. "recount" bunu kullanır, "runDetection" tam tespit yapar.
// ──────────────────────────────────────────────────────────────
def COMPARTMENT = 'Nucleus: DAB OD mean'
// Atölye varsayılan eşikleri — öğretim modu "varsayılan ↔ sizin" karşılaştırması için.
def DEF1 = atolyeD('atolye.nuclear1', 0.20)
def DEF2 = atolyeD('atolye.nuclear2', 0.40)
def DEF3 = atolyeD('atolye.nuclear3', 0.60)
def warnNuclearCount = atolyeI('atolye.warnNuclearCount', 500)

// Seçili dikdörtgen anotasyonu + kalibrasyonu çöz (her çalıştırmada yeniden denetlenir).
def resolveTarget = { ->
    if (!imageTypeOk())
        return [ok:false, error: imageTypeGuidance(), imageTypeIssue:true]
    def selected = QP.getSelectedObject()
    if (selected == null || !(selected instanceof PathAnnotationObject))
        return [ok:false, error:workshopText('script.b32142899c7f', 'Önce ölçmek istediğiniz alan anotasyonunu seçin (üst araç çubuğundan Dikdörtgen [R], Çokgen [P] veya Fırça [B] ile çizip üzerine tıklayın; seçili anotasyonun kenarı SARI görünür).')]
    def cal = (QP.getCurrentImageData() ?: imageData).getServer().getPixelCalibration()
    def pw = cal.getPixelWidthMicrons()
    def ph = cal.getPixelHeightMicrons()
    if (!(pw > 0) || !(ph > 0))
        return [ok:false, error:workshopText('script.a4fc9afcef3e', 'Piksel kalibrasyonu yok; mm² hesaplanamaz (Yardımcılar → Temel araçlar → Kalibrasyon (piksel boyutu)).')]
    return [ok:true, ann:selected, pw:pw, ph:ph]
}

// Verili eşiklerle (yeniden tespit YOK) seçili anotasyonun hücrelerini sınıflandır + say.
def metricsAt = { targetAnnotation, double pw, double ph, double thr1, double thr2, double thr3 ->
    def cells = targetAnnotation.getChildObjects().findAll { it.isDetection() }
    QP.setIntensityClassifications(cells, COMPARTMENT, thr1, thr2, thr3)
    int total = cells.size(), n0 = 0, n1 = 0, n2 = 0, n3 = 0
    cells.each { c ->
        def cls = c.getPathClass()?.getName() ?: ""
        if (cls.contains("3+"))      n3++
        else if (cls.contains("2+")) n2++
        else if (cls.contains("1+")) n1++
        else                          n0++
    }
    int pos = n1 + n2 + n3
    double li = total > 0 ? 100.0 * pos / total : 0.0
    def roi = targetAnnotation.getROI()
    double areaMm2 = roi != null ? (roi.getArea() * pw * ph) / 1_000_000.0 : 0.0
    long density = areaMm2 > 0 ? Math.round(total / areaMm2) : 0L
    return [total:total, n0:n0, n1:n1, n2:n2, n3:n3, pos:pos, li:li, area:areaMm2, density:density]
}

// Sonuç metnini oluştur. baseline != null ise öğretim karşılaştırması eklenir.
def buildResultText = { m, double thr1, double thr2, double thr3, double elapsed, baseline ->
    def pctOf = { int c -> m.total > 0 ? 100.0 * c / m.total : 0.0 }
    def uyari = ""
    if (m.total < warnNuclearCount) {
        uyari = String.format(java.util.Locale.US,
            workshopText('script.72a8978cb4c8', '\n📝 Not: %,d hücre, ayarlı uyarı eşiğinin (%,d) altında. Ki-67 Working Group (Dowsett 2011)\n') +
            workshopText('script.35ce85f80bfe', '  en az 500 invaziv tümör hücresi sayılmasını önerir; daha büyük bir ROI ile tekrar deneyin.'),
            m.total, (warnNuclearCount as long))
    } else if (m.total > 50000) {
        uyari = String.format(java.util.Locale.US,
            workshopText('script.7d2c0a42f8d2', '\n📝 Not: %,d hücre çok fazla — ROI küçültmek hesaplama hızını artırır.'),
            m.total)
    }
    def text = String.format(java.util.Locale.US,
        workshopText('script.d3450eb8c648', 'Eşikler: 1+=%.2f  2+=%.2f  3+=%.2f (Nucleus: DAB OD mean)\n') +
        "────────────────────────────────────\n" +
        workshopText('script.0ef17cd508f1', '📊 Sayım sonuçları\n') +
        "────────────────────\n" +
        workshopText('script.230a0d9a193a', '  Toplam hücre        : %,d\n') +
        workshopText('script.488f40783cb6', '  Negatif             : %,d  (%%%.1f)\n') +
        workshopText('script.7d19001826f1', '  1+ (zayıf)          : %,d  (%%%.1f)\n') +
        workshopText('script.026d1428f1af', '  2+ (orta)           : %,d  (%%%.1f)\n') +
        workshopText('script.2e6b170fda6b', '  3+ (güçlü)          : %,d  (%%%.1f)\n\n') +
        workshopText('script.d4cd8500a7a5', '🎯 Metrikler\n') +
        "─────────────\n" +
        workshopText('script.70be0b1e43d4', '  Ki-67 LI (Pozitif%%)  : %%%.1f\n') +
        workshopText('script.c83bf0cc0aa2', '  Hücre yoğunluğu       : ~%,d hücre/mm²\n') +
        workshopText('script.ea697a56cd04', '  Anotasyon alanı       : %.2f mm²\n') +
        workshopText('script.f635f77291bf', '  Süre                  : %.1f sn\n'),
        thr1, thr2, thr3,
        m.total,
        m.n0, pctOf(m.n0),
        m.n1, pctOf(m.n1),
        m.n2, pctOf(m.n2),
        m.n3, pctOf(m.n3),
        m.li, m.density, m.area, elapsed
    )
    if (baseline != null) {
        text += String.format(java.util.Locale.US,
            workshopText('script.e2e91ded8c5a', '\n🎓 Öğretim — varsayılan ↔ sizin (aynı hücreler, yeniden sınıflandırıldı)\n') +
            "──────────────────────────────────────────────\n" +
            workshopText('script.a0a9b70fb1bc', '  Varsayılan %.2f/%.2f/%.2f → LI %%%.1f  (%,d/%,d pozitif)\n') +
            workshopText('script.dda166b5ff6d', '  Sizin      %.2f/%.2f/%.2f → LI %%%.1f  (%,d/%,d pozitif)\n') +
            workshopText('script.768c25e7a8c5', '  Fark: %+.1f puan  (eşik yükseldikçe LI düşer)\n'),
            DEF1, DEF2, DEF3, baseline.li, baseline.pos, baseline.total,
            thr1, thr2, thr3, m.li, m.pos, m.total,
            (m.li - baseline.li)
        )
    }
    text += workshopText('script.0efe48fc6635', '\nPayda: anotasyonda tespit edilen TÜM çekirdekler. Hücre tipi ayrılmaz; stroma ve iltihap\n') +
            workshopText('script.703eb2bc5d6c', 'hücreleri de sayılır. Yalnız tümör hücreleri için: Tümör içi Ki-67.\n')
    text += uyari + workshopText('script.0a96d0aa4dbc', '\n⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
    return text
}

// Sınıflandır + (öğretim modunda) varsayılanla karşılaştır + metni kur. Son durum daima
// kullanıcı eşikleridir. extraElapsed = tespit süresi (recount'ta 0).
def finishWithMetrics = { t, double thr1, double thr2, double thr3, boolean teaching, double extraElapsed ->
    long t0 = System.currentTimeMillis()
    def m = metricsAt(t.ann, t.pw, t.ph, thr1, thr2, thr3)
    def baseline = null
    if (teaching && (thr1 != DEF1 || thr2 != DEF2 || thr3 != DEF3)) {
        baseline = metricsAt(t.ann, t.pw, t.ph, DEF1, DEF2, DEF3)
        m = metricsAt(t.ann, t.pw, t.ph, thr1, thr2, thr3)   // son durum = sizin eşikleriniz
    }
    QP.fireHierarchyUpdate()
    double elapsed = extraElapsed + (System.currentTimeMillis() - t0) / 1000.0
    def text = buildResultText(m, thr1, thr2, thr3, elapsed, baseline)

    println "─────────────────────────────────────"
    println "Nükleer Boya (Ki-67) - Ki-67 / Nükleer İHK"
    println "─────────────────────────────────────"
    println "  Toplam: ${m.total}  |  Pozitif: ${m.pos}  |  Ki-67 LI: ${String.format(java.util.Locale.US, '%.1f', m.li)}%"
    println "  Yoğunluk: ${m.density}/mm²  |  Süre: ${String.format(java.util.Locale.US, '%.1f', elapsed)} sn"
    println "─────────────────────────────────────"

    return [ok:true, text:text]
}

// QuPath'in hücre tespiti, çalıştığı anotasyonun içindeki MEVCUT tespitleri değiştirir;
// yalnızca bunlar sayılır (anotasyonun alt nesnesi olan tespitler).
def countReplaceable = { ann -> ann == null ? 0 : ann.getChildObjects().findAll { it.isDetection() }.size() }

// Tam tespit (yavaş): PositiveCellDetection çalıştırır, sonra sınıflandırır + özetler.
def runDetection = { double thr1, double thr2, double thr3, boolean teaching, int replaced = 0 ->
    if (!(thr1 < thr2 && thr2 < thr3))
        return [ok:false, error:workshopText('script.80e3c67757b9', 'Eşik sırası hatalı: 1+ < 2+ < 3+ olmalıdır.')]
    def t = resolveTarget()
    if (!t.ok) return t
    def targetAnnotation = t.ann

    def detectionImageBrightfield = atolyeS('atolye.detectionChannel', 'Hematoxylin OD')
    def requestedPixelSizeMicrons = atolyeD('atolye.pixelSize', 0.5)
    def backgroundRadiusMicrons   = atolyeD('atolye.backgroundRadius', 8.0)
    def medianRadiusMicrons       = atolyeD('atolye.medianRadius', 0.0)
    def sigmaMicrons              = atolyeD('atolye.sigma', 1.5)
    def minAreaMicrons            = atolyeD('atolye.minArea', 10.0)
    def maxAreaMicrons            = atolyeD('atolye.maxArea', 400.0)
    def detectionThreshold        = atolyeD('atolye.detectionThreshold', 0.1)
    def watershedPostProcess      = atolyeB('atolye.watershed', true)
    def cellExpansionMicrons      = atolyeD('atolye.cellExpansionNuclear', 5.0)

    long t0 = System.currentTimeMillis()
    QP.selectObjects(targetAnnotation)

    // Tespit kanalı seçimi — yöntemsel not:
    //   "Hematoxylin OD" → çekirdek tespiti hematoksilen sinyali üzerinden (varsayılan).
    //     Yüksek-LI Ki-67'de güçlü DAB hematoksilen sinyalini bastırabilir, bazı
    //     pozitif çekirdekler kaçabilir.
    //   "Optical density sum" → H + DAB + Eozin OD kombinasyonu; ASCO/cancer-informatics
    //     eğitimleri Ki-67 için bu kanalı önerir (DAB-yoğun pozitiflerde daha güvenli).
    //     Trade-off: arka plan gürültüsüne biraz daha duyarlı; eşiklerin yeniden
    //     kalibre edilmesi gerekebilir.
    // Atölye varsayılanı "Hematoxylin OD" — düşük-orta LI'de daha temiz segmentasyon verir.
    // Yüksek-LI vakada WorkshopPrefs'ten 'atolye.detectionChannel' → 'Optical density sum' yapın
    // ve eşikleri referans hücrelerde yeniden test edin.
    QP.runPlugin(
        'qupath.imagej.detect.cells.PositiveCellDetection',
        '{' +
            '"detectionImageBrightfield":"' + detectionImageBrightfield + '",' +
            '"requestedPixelSizeMicrons":' + requestedPixelSizeMicrons + ',' +
            '"backgroundRadiusMicrons":' + backgroundRadiusMicrons + ',' +
            '"medianRadiusMicrons":' + medianRadiusMicrons + ',' +
            '"sigmaMicrons":' + sigmaMicrons + ',' +
            '"minAreaMicrons":' + minAreaMicrons + ',' +
            '"maxAreaMicrons":' + maxAreaMicrons + ',' +
            '"threshold":' + detectionThreshold + ',' +
            '"watershedPostProcess":' + watershedPostProcess + ',' +
            '"cellExpansionMicrons":' + cellExpansionMicrons + ',' +
            '"includeNuclei":true,' +
            '"smoothBoundaries":true,' +
            '"makeMeasurements":true,' +
            '"thresholdCompartment":"Nucleus: DAB OD mean",' +
            '"thresholdPositive1":' + thr1 + ',' +
            '"thresholdPositive2":' + thr2 + ',' +
            '"thresholdPositive3":' + thr3 + ',' +
            '"singleThreshold":false' +
        '}'
    )

    double detectElapsed = (System.currentTimeMillis() - t0) / 1000.0
    def detRes = finishWithMetrics(t, thr1, thr2, thr3, teaching, detectElapsed)
    if (detRes.ok && replaced > 0)
        detRes.text = String.format(java.util.Locale.US, workshopText('script.d0c7ed3d2fd2', 'Not: önceki %,d hücre değiştirildi.'), replaced) + "\n" + detRes.text
    return detRes
}

// Hızlı yeniden say (tespit YOK): yalnızca mevcut hücreleri yeni eşiklerle sınıflandırır.
def recount = { double thr1, double thr2, double thr3, boolean teaching ->
    if (!(thr1 < thr2 && thr2 < thr3))
        return [ok:false, error:workshopText('script.80e3c67757b9', 'Eşik sırası hatalı: 1+ < 2+ < 3+ olmalıdır.')]
    def t = resolveTarget()
    if (!t.ok) return t
    def existing = t.ann.getChildObjects().findAll { it.isDetection() }
    if (existing.isEmpty())
        return [ok:false, error:workshopText('script.c6c7df5dba6e', 'Bu anotasyonda hücre tespiti yok. Önce "Çalıştır" ile tespit yapın, sonra "Yeniden say (hızlı)" kullanın.')]
    return finishWithMetrics(t, thr1, thr2, thr3, teaching, 0.0)
}

// Headless: tek sefer atölye varsayılanlarıyla çalıştır + yazdır.
if (isHeadless) {
    // Tespit mevcut hücreleri DEĞİŞTİRİR: soru sorulamaz, açık onay (-a mevcut=degistir) gerekir.
    def hlMode = headlessArg('mevcut')
    if (hlMode != null && hlMode != 'degistir') {
        println String.format(java.util.Locale.US, workshopText('script.25b257bce6d1', 'DURDU: -a mevcut için geçersiz değer "%s" (yalnızca degistir kabul edilir). Hiçbir şey değiştirilmedi.'), hlMode)
        return
    }
    def hlTarget = resolveTarget()
    int hlPrev = hlTarget.ok ? countReplaceable(hlTarget.ann) : 0
    if (hlPrev > 0 && hlMode != 'degistir') {
        println String.format(java.util.Locale.US, workshopText('script.b1cf692ac056', 'DURDU: hedef anotasyonda zaten %,d hücre tespiti var. Hiçbir şey değiştirilmedi. Bu hücrelerin (elle yapılmış sınıf ve düzeltmeler dahil) değiştirilmesini kabul ediyorsanız -a mevcut=degistir ile yeniden çalıştırın.'), hlPrev)
        return
    }
    def r = runDetection(DEF1, DEF2, DEF3, false, hlPrev)
    println r.ok ? r.text : ("Hata: " + r.error)
    return
}

// ──────────────────────────────────────────────────────────────
// 3) Tek pencere: ayarla → Çalıştır → sonuç → (gerekirse) hızlı yeniden say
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
        stage.setTitle(workshopText('script.29f2743009bc', 'Nükleer Boya (Ki-67) - Ki-67 / Nükleer İHK kantifikasyonu'))
        stage.setAlwaysOnTop(true)

        def title = new javafx.scene.control.Label(workshopText('script.bff6719bd76a', 'Ki-67 / Nükleer İHK kantifikasyonu'))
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
        def spThr1 = new javafx.scene.control.Spinner(0.0, 2.0, DEF1, 0.01)
        def spThr2 = new javafx.scene.control.Spinner(0.0, 2.0, DEF2, 0.01)
        def spThr3 = new javafx.scene.control.Spinner(0.0, 2.0, DEF3, 0.01)
        [spThr1, spThr2, spThr3].each { sp ->
            sp.setEditable(true); sp.setPrefWidth(110)
            sp.focusedProperty().addListener({ obs, was, now -> if (!now) commitSpinner(sp) } as javafx.beans.value.ChangeListener)
        }
        // Feature 2 — parametre açıklayıcısı: DAB optik yoğunluğu (OD) nedir, ne yapar.
        def thrTip = new javafx.scene.control.Tooltip(
            workshopText('script.0fa1675afe6d', 'DAB optik yoğunluğu (OD) eşiği: bir çekirdeğin "Nucleus: DAB OD mean" değeri\n' +
            'bu eşikte veya üzerindeyse (≥) o sınıfa (1+/2+/3+) atanır. Eşiği YÜKSELTMEK pozitif\n' +
            'sayısını AZALTIR; düşürmek artırır. Sıra: 1+ < 2+ < 3+ olmalı.'))
        [spThr1, spThr2, spThr3].each { it.setTooltip(thrTip) }
        def grid = new javafx.scene.layout.GridPane()
        grid.setHgap(8); grid.setVgap(6); grid.setPadding(new javafx.geometry.Insets(6))
        grid.addRow(0, new javafx.scene.control.Label(workshopText('script.24c882487fa5', '1+ eşiği (zayıf, DAB OD)')), spThr1)
        grid.addRow(1, new javafx.scene.control.Label(workshopText('script.27657aeeb615', '2+ eşiği (orta, DAB OD)')),  spThr2)
        grid.addRow(2, new javafx.scene.control.Label(workshopText('script.f442dcf8feff', '3+ eşiği (güçlü, DAB OD)')), spThr3)
        def advHint = new javafx.scene.control.Label(
            workshopText('script.94ad5d1ee123', 'DAB OD eşiği: çekirdeğin DAB sinyali bu eşikte veya üzerindeyse (≥) pozitif sayılır. ' +
            'Yükseltmek pozitif sayısını azaltır.'))
        advHint.setWrapText(true)
        advHint.setStyle('-fx-font-style: italic; -fx-opacity: 0.7; -fx-font-size: 11px;')
        def advBox = new javafx.scene.layout.VBox(6, grid, advHint)
        def adv = new javafx.scene.control.TitledPane(workshopText('script.782a54764f62', '⚙ Gelişmiş ayarlar — eşikler'), advBox)
        adv.setExpanded(false); adv.setAnimated(false)

        def teachChk = new javafx.scene.control.CheckBox(workshopText('script.e8258a4a26d9', 'Öğretim modu (varsayılan ↔ sizin karşılaştırması)'))
        teachChk.setSelected(true)

        def status = new javafx.scene.control.Label(workshopText('script.86bb45e59294', 'Hazır.'))
        def progress = new javafx.scene.control.ProgressBar()
        progress.setMaxWidth(Double.MAX_VALUE); progress.setVisible(false); progress.setManaged(false)
        def resultArea = new javafx.scene.control.TextArea()
        resultArea.setEditable(false); resultArea.setWrapText(false); resultArea.setPrefRowCount(10)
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

        // İlk açılışta görüntü tipi yanlışsa kullanıcıyı pencere içinde yönlendir (modal yok).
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
            [spThr1, spThr2, spThr3].each { commitSpinner(it) }
            double thr1 = spThr1.getValue() as double
            double thr2 = spThr2.getValue() as double
            double thr3 = spThr3.getValue() as double
            boolean teaching = teachChk.isSelected()
            // Tespit, seçili anotasyondaki mevcut hücreleri DEĞİŞTİRİR: tespitten ÖNCE sorulur.
            def selNow = QP.getSelectedObject()
            int nPrev = (selNow instanceof PathAnnotationObject && imageTypeOk() && thr1 < thr2 && thr2 < thr3) ? countReplaceable(selNow) : 0
            if (nPrev > 0) {
                boolean okReplace = confirmReplaceCells(workshopText('script.c8cded1ce05d', 'Önceki hücre tespitleri değiştirilecek'),
                    String.format(java.util.Locale.US, workshopText('script.461bbed70a95', 'Seçili anotasyonda zaten %,d hücre bulunuyor; tespit bunları, elle yapılmış sınıf ve düzeltmeler dahil, değiştirecek.\n\nYalnız eşikleri değiştirmek istiyorsanız "İptal" deyip "Yeniden say (hızlı)" düğmesini kullanın; bu düğme hücreleri silmez.\n\nDevam edilsin mi? ("Tamam" = değiştir, "İptal" = hiçbir şey çalıştırılmaz)'), nPrev))
                if (!okReplace) {
                    status.setStyle(''); status.setText(workshopText('script.0bce6aa77f6b', 'İptal edildi — hiçbir şey çalıştırılmadı, mevcut hücreler korundu.'))
                    return
                }
            }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.e6d86b4eba06', 'Çalışıyor… (hücre tespiti)'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            def worker = new Thread({
                def res = runDetection(thr1, thr2, thr3, teaching, nPrev)
                javafx.application.Platform.runLater { handleResult(res) }
            }, 'Modul3Detect')
            worker.setDaemon(true); worker.start()
        })

        recountBtn.setOnAction({
            [spThr1, spThr2, spThr3].each { commitSpinner(it) }
            runBtn.setDisable(true); recountBtn.setDisable(true)
            status.setStyle(''); status.setText(workshopText('script.001dd7d79da4', 'Yeniden sayılıyor… (tespit yok, yalnızca sınıflandırma)'))
            progress.setVisible(true); progress.setManaged(true); progress.setProgress(-1.0)
            double thr1 = spThr1.getValue() as double
            double thr2 = spThr2.getValue() as double
            double thr3 = spThr3.getValue() as double
            boolean teaching = teachChk.isSelected()
            def worker = new Thread({
                def res = recount(thr1, thr2, thr3, teaching)
                javafx.application.Platform.runLater { handleResult(res) }
            }, 'Modul3Recount')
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

        def content = new javafx.scene.layout.VBox(10, title, info, adv, teachChk, status, fixTypeBtn, progress, resultArea)
        content.setPadding(new javafx.geometry.Insets(14))
        javafx.scene.layout.VBox.setVgrow(resultArea, javafx.scene.layout.Priority.ALWAYS)
        def bottom = new javafx.scene.layout.VBox(8, footer, btnRow)
        bottom.setPadding(new javafx.geometry.Insets(10))
        def root = new javafx.scene.layout.BorderPane()
        root.setCenter(content); root.setBottom(bottom)
        stage.setScene(new javafx.scene.Scene(root, 580, 580))
        stage.show()
    } catch (Throwable t) {
        Dialogs.showErrorMessage(workshopText('script.0a31f15d0375', 'Nükleer boya modülü açılamadı'), t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: ''))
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
