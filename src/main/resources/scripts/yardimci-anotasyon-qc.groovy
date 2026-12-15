/**
 * Yardımcı - Anotasyon Yapısı QC (geometri bütünlüğü denetimi)
 * --------------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+
 *
 * NE YAPAR:
 *   Açık görüntünün anotasyon koleksiyonunu SALT OKUNUR biçimde denetler.
 *   Hiyerarşiyi değiştirmez, ölçüm yazmaz. Olası geometri sorunlarını
 *   sekiz başlık altında sayar ve kısa hatalı-anotasyon listeleri sunar:
 *     (1) ÖRTÜŞME    — bounding-box ön süzgeci, ardından JTS kesişim alanı
 *                      küçük anotasyonun alanının >%5'ini kapsıyorsa çift sayılır.
 *     (2) NEREDEYSE-KOPYA — ağırlık merkezleri < 10 µm VE göreli alan farkı < %1.
 *     (3) BOŞ/TRİVİAL — alanı < 100 µm² ya da boş ROI.
 *     (4) İSİMSİZ+SINIFSIZ — getName() null/boş VE getPathClass()==null.
 *     (5) SINIR DIŞI   — ROI sınırlayıcı kutusu sunucu genişlik/yüksekliğinin dışında.
 *     (6) GEÇERSİZ GEOMETRİ — getROI().getGeometry().isValid()==false.
 *     (7) YÜKSEK KÖŞE YOĞUNLUĞU — 5.000'den fazla köşe ya da kalibre
 *         edilmiş bir sınırda mm başına 500'den fazla köşe.
 *     (8) FARKLI SINIFLI ÖRTÜŞME — (1) içinde farklı iki sınıfa ait çiftler.
 *
 * NE ÖLÇER:
 *   Anotasyon sayıları, örtüşme oranları, alan değerleri (µm² ya da px²),
 *   ağırlık merkezi farkı (µm). Klinik eşik, skor veya yorum ÜRETMEZ.
 *
 * KULLANIM:
 *   1. Denetlemek istediğiniz anotasyonları içeren lamı açın.
 *   2. [Extensions → Atölye → Yardımcılar → Temel araçlar → Anotasyon yapısı QC (denetçi)]
 *      ya da [Automate → Project scripts → bu betik]
 *
 * ÇIKTI:
 *   Her kategori için başlık + adet + en fazla ~10 hatalı anotasyonun
 *   ad/ID listesi. "Geometri bütünlüğü sorunu — elle inceleme gerekir."
 *   uyarısıyla çerçevelenir. Sonuç yalnızca ekran penceresinde/konsolda gösterilir.
 *
 * YÖNTEM / KAYNAK:
 *   • JTS (Java Topology Suite) — QuPath içinde; isValid(), intersection(), getArea(),
 *     buffer(0) düzeltmesi, centroid().distance().
 *   • Bankhead P et al. (2017) Sci Rep — QuPath. doi:10.1038/s41598-017-17204-5
 *
 * ⚠️ Yalnızca araştırma/eğitim amaçlı geometri bütünlüğü denetimi üretir.
 */

import qupath.fx.dialogs.Dialogs
import qupath.lib.scripting.QP

def isHeadless = qupath.lib.gui.QuPathGUI.getInstance() == null

// ── showResultWindow — VERBATIM from yardimci-kesisim-alani.groovy ──────────
def showResultWindow = { String windowTitle, String windowBody ->
    if (isHeadless) {
        println "=== ${windowTitle} ===\n${windowBody}\n=================="
        return
    }
    javafx.application.Platform.runLater {
        try {
            def stage = new javafx.stage.Stage()
            stage.initModality(javafx.stage.Modality.NONE)
            stage.setTitle(windowTitle)
            stage.setAlwaysOnTop(true)

            def textArea = new javafx.scene.control.TextArea(windowBody)
            textArea.setEditable(false)
            textArea.setWrapText(false)
            textArea.setStyle("-fx-font-family: 'Consolas', 'Menlo', 'Courier New', monospace; -fx-font-size: 12px;")

            def alwaysTop = new javafx.scene.control.CheckBox(workshopText('script.70ca64c0c43a', "Üstte tut"))
            alwaysTop.setSelected(true)
            alwaysTop.selectedProperty().addListener(
                { obs, o, n -> stage.setAlwaysOnTop(n) } as javafx.beans.value.ChangeListener
            )

            def copyBtn = new javafx.scene.control.Button(workshopText('script.a8bcca42d9ce', "Kopyala"))
            copyBtn.setOnAction({
                def cb = javafx.scene.input.Clipboard.getSystemClipboard()
                def content = new javafx.scene.input.ClipboardContent()
                content.putString(windowBody)
                cb.setContent(content)
            })

            def closeBtn = new javafx.scene.control.Button(workshopText('script.7b31a9fc4816', "Kapat"))
            closeBtn.setDefaultButton(true)
            closeBtn.setOnAction({ stage.close() })

            def spacer = new javafx.scene.layout.Region()
            javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS)

            def buttons = new javafx.scene.layout.HBox(10, alwaysTop, spacer, copyBtn, closeBtn)
            buttons.setAlignment(javafx.geometry.Pos.CENTER_RIGHT)
            buttons.setPadding(new javafx.geometry.Insets(8))

            def root = new javafx.scene.layout.BorderPane()
            root.setCenter(textArea)
            def __footer = new javafx.scene.control.Label(workshopText('script.be46103cef99', "QuPath Atölye Betikleri · araştırma/eğitim amaçlı"))
            __footer.setMaxWidth(Double.MAX_VALUE)
            __footer.setStyle("-fx-text-fill: -fx-text-base-color; -fx-opacity: 0.55; -fx-font-style: italic; -fx-padding: 2 4 2 4; -fx-font-size: 11px;")
            def __bottom = new javafx.scene.layout.VBox(8.0, __footer, buttons)
            __bottom.setPadding(new javafx.geometry.Insets(8))
            root.setBottom(__bottom)

            stage.setScene(new javafx.scene.Scene(root, 720, 560))
            stage.show()
        } catch (Throwable t) {
            qupath.fx.dialogs.Dialogs.showMessageDialog(windowTitle, windowBody)
        }
    }
}
// ── End showResultWindow ─────────────────────────────────────────────────────

// ── Ön kontrol ───────────────────────────────────────────────────────────────
def imageData = QP.getCurrentImageData()
if (imageData == null) {
    if (isHeadless) { println "Hata: Görüntü açık değil."; return }
    Dialogs.showErrorMessage(workshopText('script.b4c901dc184b', "Görüntü açık değil"), workshopText('script.1d4742b56dd5', "Önce anotasyon içeren bir lam açın."))
    return
}

def server = imageData.getServer()
double srvW = server.getWidth()  as double
double srvH = server.getHeight() as double

def cal = server.getPixelCalibration()
double pw = cal.getPixelWidthMicrons()
double ph = cal.getPixelHeightMicrons()
boolean calibrated = Double.isFinite(pw) && pw > 0 && Double.isFinite(ph) && ph > 0
String areaUnit = calibrated ? "µm²" : workshopText('script.c7ff0bb23539', 'px² (kalibrasyon yok)')
// Alanı µm² veya px² döndüren kapanım
def toArea = { double pxArea -> calibrated ? pxArea * pw * ph : pxArea }

// Merkez mesafesi (µm ya da px — calibrated ise µm)
def centDist = { g1, g2 ->
    def c1 = g1.getCentroid(); def c2 = g2.getCentroid()
    // Anizotropik piksellerde X genişlikle, Y yükseklikle ölçeklenir (calibrated ise pw/ph > 0).
    double dx = (c1.getX() - c2.getX()) * (calibrated ? pw : 1.0d)
    double dy = (c1.getY() - c2.getY()) * (calibrated ? ph : 1.0d)
    Math.sqrt(dx * dx + dy * dy)
}

def annots = QP.getAnnotationObjects()
int total = annots.size()
if (total == 0) {
    def msg = workshopText('script.63a336155766', 'Bu görüntüde hiç anotasyon yok.')
    if (isHeadless) { println msg; return }
    Dialogs.showWarningNotification(workshopText('script.79f41bc67a0a', "Anotasyon QC"), msg)
    return
}

// ── Yardımcı: anotasyonun görünen adı ───────────────────────────────────────
def label = { ann ->
    def n = ann.getName()
    def c = ann.getPathClass()?.toString() ?: ""
    if (n != null && !n.isBlank()) return n
    if (!c.isBlank()) return "[${c}] (id=${ann.getID().toString().take(8)})"
    return "(id=${ann.getID().toString().take(8)})"
}

def MAX_LIST = 10  // Her kategoride gösterilecek max offender

// ── Kategori listeleri ────────────────────────────────────────────────────────
def overlapPairs     = []   // String açıklamaları
int nestedPairs      = 0    // biri ötekinin TAMAMEN içinde: olağan iç içe yapı (doku > tümör, ROI > karo); sorun sayılmaz
def nearDupPairs     = []
def emptyTrivial     = []
def unnamedUnclassed = []
def outOfBounds      = []
def invalidGeom      = []
def vertexBloat      = []
def classConflictPairs = []

// Geometrileri önbelleğe al (null-safe)
def geomCache = [:]
annots.each { ann ->
    try {
        def roi = ann.getROI()
        if (roi != null) {
            def g = roi.getGeometry()
            geomCache[ann] = g
        }
    } catch (Throwable ig) { }
}

// ── (3) BOŞ / TRİVİAL ───────────────────────────────────────────────────────
double TRIVIAL_UM2 = 100.0
annots.each { ann ->
    def roi = ann.getROI()
    if (roi == null || (geomCache[ann] != null && geomCache[ann].isEmpty())) {
        emptyTrivial << label(ann)
        return
    }
    def g = geomCache[ann]
    if (g == null) { emptyTrivial << label(ann); return }
    double areaPx = g.getArea()
    double areaScaled = toArea(areaPx)
    if (areaScaled < TRIVIAL_UM2) emptyTrivial << label(ann)
}

// ── (4) İSİMSİZ + SINIFSIZ ──────────────────────────────────────────────────
annots.each { ann ->
    def n = ann.getName()
    if ((n == null || n.isBlank()) && ann.getPathClass() == null)
        unnamedUnclassed << label(ann)
}

// ── (5) SINIR DIŞI ──────────────────────────────────────────────────────────
annots.each { ann ->
    def roi = ann.getROI()
    if (roi == null) return
    if (roi.getBoundsX() < 0 || roi.getBoundsY() < 0 ||
        roi.getBoundsX() + roi.getBoundsWidth()  > srvW ||
        roi.getBoundsY() + roi.getBoundsHeight() > srvH)
        outOfBounds << label(ann)
}

// ── (6) GEÇERSİZ GEOMETRİ ───────────────────────────────────────────────────
annots.each { ann ->
    def g = geomCache[ann]
    if (g == null) return
    try { if (!g.isValid()) invalidGeom << label(ann) }
    catch (Throwable ig) { invalidGeom << label(ann) }
}

// ── (7) YÜKSEK KÖŞE YOĞUNLUĞU ───────────────────────────────────────────────
int MAX_VERTICES = 5000
double MAX_VERTICES_PER_MM = 500.0d
// Anizotropik piksellerde uzunluğu her iki eksende ayrı ölçekleyin.
// JTS dönüşümü kaynak geometriyi değiştirmez.
def toMicrons = calibrated ? org.locationtech.jts.geom.util.AffineTransformation.scaleInstance(pw, ph) : null
annots.each { ann ->
    def g = geomCache[ann]
    if (g == null || g.isEmpty()) return
    int nPts = g.getNumPoints()
    // Küçük, basit şekillerde birkaç köşe yüksek bir oran verebilir.
    // Bu nedenle yoğunluğu yalnızca >500 köşede ve >50 µm çevrede değerlendirin.
    double lengthMm = calibrated && nPts > 500 ? toMicrons.transform(g).getLength() / 1000.0d : 0.0d
    double density = lengthMm > 0.05d ? nPts / lengthMm : 0.0d
    if (nPts > MAX_VERTICES || density > MAX_VERTICES_PER_MM) {
        String suffix = density > 0 ? String.format(java.util.Locale.US,
            workshopText('script.cf55194ad64b', ', %.0f köşe/mm'), density) : ''
        vertexBloat << String.format(java.util.Locale.US,
            workshopText('script.aa8f6e2ff466', '%s (%d köşe%s)'), label(ann), nPts, suffix)
    }
}

// ── (1) ÖRTÜŞME + (2) NEREDEYSE-KOPYA (çift döngü) ─────────────────────────
double OVERLAP_FRAC = 0.05   // Küçük anotasyon alanının >%5'i
double NEAR_DUP_DIST_UM = 10.0
double NEAR_DUP_AREA_FRAC = 0.01

def annotList = annots.toList()
for (int i = 0; i < annotList.size() - 1; i++) {
    def a = annotList[i]
    def ga = geomCache[a]
    if (ga == null || ga.isEmpty()) continue
    double areaA = toArea(ga.getArea())

    def roiA = a.getROI()
    double axMin = roiA.getBoundsX(), axMax = axMin + roiA.getBoundsWidth()
    double ayMin = roiA.getBoundsY(), ayMax = ayMin + roiA.getBoundsHeight()

    for (int j = i + 1; j < annotList.size(); j++) {
        def b = annotList[j]
        def gb = geomCache[b]
        if (gb == null || gb.isEmpty()) continue
        double areaB = toArea(gb.getArea())

        // ─ Bounding-box ön süzgeci (örtüşme için) ─
        def roiB = b.getROI()
        if (roiA.getZ() != roiB.getZ() || roiA.getT() != roiB.getT()) continue
        double bxMin = roiB.getBoundsX(), bxMax = bxMin + roiB.getBoundsWidth()
        double byMin = roiB.getBoundsY(), byMax = byMin + roiB.getBoundsHeight()
        boolean bbOverlap = !(axMax <= bxMin || bxMax <= axMin || ayMax <= byMin || byMax <= ayMin)

        // ─ (2) NEREDEYSE-KOPYA ─
        double distUm = centDist(ga, gb)
        double smallerArea = Math.min(areaA, areaB)
        double largerArea  = Math.max(areaA, areaB)
        double relAreaDiff = (largerArea > 0) ? Math.abs(areaA - areaB) / largerArea : 0.0
        if (distUm < NEAR_DUP_DIST_UM && relAreaDiff < NEAR_DUP_AREA_FRAC) {
            nearDupPairs << String.format(java.util.Locale.US,
                workshopText('script.494ea1158c46', '%s ↔ %s (mesafe=%.1f %s, alan farkı=%.2f%%)'),
                label(a), label(b), distUm, calibrated ? "µm" : "px", relAreaDiff * 100)
        }

        // ─ (1) ÖRTÜŞME (JTS kesişim) ─
        if (bbOverlap && smallerArea > 0) {
            def inter
            boolean rescued = false
            try {
                inter = ga.intersection(gb)
            } catch (RuntimeException firstError) {
                // buffer(0) kurtarma. İki yolda da aynı sınıf denetimini uygulayın.
                try {
                    inter = ga.buffer(0).intersection(gb.buffer(0))
                    rescued = true
                } catch (RuntimeException secondError) {
                    continue  // Geçersiz şekiller ayrıca (6)'da denetlenir.
                }
            }
            if (inter == null || inter.isEmpty()) continue
            double frac = toArea(inter.getArea()) / smallerArea
            if (frac >= 0.999d) {
                nestedPairs++
            } else if (frac > OVERLAP_FRAC) {
                String template = rescued ?
                    workshopText('script.debdbc1fa1e5', '%s ↔ %s (örtüşme=%.1f%% küçük anot., buffer kurtarma)') :
                    workshopText('script.87b4ba6e1324', '%s ↔ %s (örtüşme=%.1f%% küçük anot.)')
                overlapPairs << String.format(java.util.Locale.US, template, label(a), label(b), frac * 100)
                // (8) Yalnızca iki ayrı sınıfı olan kısmi örtüşmeler.
                def clsA = a.getPathClass()?.toString()
                def clsB = b.getPathClass()?.toString()
                if (clsA && clsB && clsA != clsB) {
                    classConflictPairs << String.format(java.util.Locale.US,
                        workshopText('script.8044caca2bc7', '%s [%s] ↔ %s [%s] (örtüşme=%.1f%%)'),
                        label(a), clsA, label(b), clsB, frac * 100)
                }
            }
        }
    }
}

// ── Sonuç metnini oluştur ────────────────────────────────────────────────────
def fmt = { List<String> lst ->
    if (lst.isEmpty()) return workshopText('script.dd7b160ff217', '  ✓ Sorun bulunamadı.\n')
    def sb = new StringBuilder()
    lst.take(MAX_LIST).each { sb << "  • ${it}\n" }
    if (lst.size() > MAX_LIST)
        sb << String.format(java.util.Locale.US, workshopText('script.a984b6268805', '  … ve %d sorunlu anotasyon daha (pencere sınırı)\n'), lst.size() - MAX_LIST)
    return sb.toString()
}

def body = new StringBuilder()
body << workshopText('script.04867dc13e98', 'ANOTASYON YAPISI QC — geometri bütünlüğü denetimi\n')
body << "════════════════════════════════════════════════════\n"
body << String.format(java.util.Locale.US, workshopText('script.c0eb53b8aea8', 'Toplam anotasyon : %d\n'), total)
body << String.format(java.util.Locale.US, workshopText('script.8461670350e9', 'Alan birimi      : %s\n'), areaUnit)
body << workshopText('script.7322e5173b12', 'Not: Sorunlu anotasyonlar elle incelenmelidir.\n\n')

body << String.format(java.util.Locale.US,
    workshopText('script.99b730e00072', '(1) KISMİ ÖRTÜŞME çiftleri (>%%5)        : %d çift\n'), overlapPairs.size())
body << fmt(overlapPairs)
if (nestedPairs > 0) body << String.format(java.util.Locale.US,
    workshopText('script.6aa63faa694f', '    Bilgi: %d çiftte biri ötekinin tamamen içinde (iç içe yapı); sorun sayılmadı.\n'), nestedPairs)

body << String.format(java.util.Locale.US,
    workshopText('script.c187cd90960c', '(2) NEREDEYSE-KOPYA çiftleri (<10 %s, alan farkı <%%1) : %d çift\n'),
    calibrated ? "µm" : "px", nearDupPairs.size())
body << fmt(nearDupPairs)

body << String.format(java.util.Locale.US,
    workshopText('script.2db560b37f3f', '(3) BOŞ / TRİVİAL (<100 %s ya da boş ROI) : %d\n'), areaUnit, emptyTrivial.size())
body << fmt(emptyTrivial)

body << String.format(java.util.Locale.US,
    workshopText('script.bcea0360d8bd', '(4) İSİMSİZ + SINIFSIZ                   : %d\n'), unnamedUnclassed.size())
body << fmt(unnamedUnclassed)

body << String.format(java.util.Locale.US,
    workshopText('script.e491b292c4b9', '(5) SINIR DIŞI                            : %d\n'), outOfBounds.size())
body << fmt(outOfBounds)

body << String.format(java.util.Locale.US,
    workshopText('script.36f55c1a6e94', '(6) GEÇERSİZ GEOMETRİ (JTS isValid=false) : %d\n'), invalidGeom.size())
body << fmt(invalidGeom)

body << String.format(java.util.Locale.US,
    workshopText('script.f9c0c39770c6', '(7) YÜKSEK KÖŞE YOĞUNLUĞU (>5000 köşe veya >500 köşe/mm) : %d\n'), vertexBloat.size())
body << fmt(vertexBloat)
if (!vertexBloat.isEmpty()) body << workshopText('script.615a9011e2a4', '    Fırça veya Sihirli Değnek ile çizilen sınırları büyüterek inceleyin. Sadeleştirme yapacaksanız önce bir kopyada alanı karşılaştırın.\n')

body << String.format(java.util.Locale.US,
    workshopText('script.48accb90757e', '(8) FARKLI SINIFLI ÖRTÜŞME (>%%5) : %d çift\n'), classConflictPairs.size())
body << fmt(classConflictPairs)

int totalIssues = overlapPairs.size() + nearDupPairs.size() + emptyTrivial.size() +
                  unnamedUnclassed.size() + outOfBounds.size() + invalidGeom.size() +
                  vertexBloat.size() + classConflictPairs.size()
body << "────────────────────────────────────────────────────\n"
body << String.format(java.util.Locale.US,
    workshopText('script.7a1d6b35812b', 'Toplam sorunlu giriş (çiftler ayrı sayılır) : %d\n\n'), totalIssues)
body << workshopText('script.4b134b3e9a72', 'Bu betik hiyerarşiyi değiştirmez ve ölçüm yazmaz.\n')
body << workshopText('script.ddd878c99d76', 'Geometri bütünlüğü sorunu — elle inceleme gerekir.\n\n')
body << workshopText('script.c46d6fa5b1b9', '⚠️ Yalnızca araştırma/eğitim amaçlı geometri bütünlüğü denetimi üretir.')

showResultWindow(workshopText('script.535fe979150a', 'Anotasyon Yapısı QC'), body.toString())
println String.format(java.util.Locale.US,
    workshopText('script.081bcc5277d5', '✓ Anotasyon QC tamamlandı: %d anotasyon incelendi, %d sorunlu giriş.'),
    total, totalIssues)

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
