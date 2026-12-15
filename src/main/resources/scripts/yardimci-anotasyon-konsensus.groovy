/**
 * Yardımcı - Çoklu Gözlemci Anotasyon Uzlaşısı (Dice / IoU)
 * ---------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 *
 * NE YAPAR:
 *   Açık lamdaki 2 veya daha fazla gözlemci sınıfı (ör. Gozlemci_1, Gozlemci_2,
 *   Gozlemci_3) arasındaki ikili alan uzlaşısını (Dice ve IoU) hesaplar.
 *   İsteğe bağlı olarak:
 *     • "Tam Uzlaşı (Kesişim)" — tüm seçili sınıfların ortak kapladığı alan
 *     • "Uyuşmazlık (Fark)"    — birleşim eksi tam kesişim alanı
 *   anotasyonlarını lam hiyerarşisine ekler.
 *
 * NE ÖLÇER (ve ne ÖLÇMEZ):
 *   • Gözlemcilerin çizdiği alan anotasyonları arasındaki geometrik örtüşmeyi
 *     (Dice, IoU, kesişim ve birleşim alanları) ölçer.
 *   • Klinik tanı, yetkinlik değerlendirmesi veya klinik eşik ÜRETMEZ.
 *
 * KULLANIM:
 *   1. Aynı lamda en az iki gözlemciye ait sınıflandırılmış alan anotasyonları
 *      bulunsun (ör. farklı gözlemcilerin GeoJSON'ları ayrı sınıflarla içe
 *      aktarılabilir).
 *   2. [Extensions → Atölye → Yardımcılar → Uzamsal analiz → Çoklu gözlemci anotasyon uzlaşısı (Dice / IoU)]
 *   3. Karşılaştırılacak gözlemci sınıflarını seçin (en az 2 sınıf).
 *
 * GÜVENLİK:
 *   • Önceki uzlaşı anotasyonları varsa SORAR: "Ekle" (varsayılan) hiçbir şeyi
 *     silmez; "Değiştir" yalnız bu yardımcının ürettiği uzlaşı anotasyonlarını
 *     ikinci onayla değiştirir.
 *   • Arayüzsüz kullanımda yalnızca rapor için -a rapor=evet verin.
 *     Önceki çıktılara eklemek için -a mevcut=ekle, yenilemek için -a mevcut=degistir.
 *     İşaretlenmemiş eski çizimler aynı adı taşısalar da silinmez.
 *   • Tüm gözlemci çizimleri aynı görüntü düzleminde olmalıdır.
 *
 * YÖNTEM / KAYNAK:
 *   • Dice = 2·|A ∩ B| / (|A| + |B|), IoU (Jaccard) = |A ∩ B| / |A ∪ B|.
 *   • JTS (Java Topology Suite) UnaryUnionOp, intersection(), difference().
 *   • Bankhead P et al. (2017), Sci Rep — QuPath. doi:10.1038/s41598-017-17204-5
 *
 * ⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.
 */

import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.operation.union.UnaryUnionOp
import qupath.fx.dialogs.Dialogs
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.roi.GeometryTools
import qupath.lib.scripting.QP

def isHeadless = qupath.lib.gui.QuPathGUI.getInstance() == null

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

            stage.setScene(new javafx.scene.Scene(root, 760, 560))
            stage.show()
        } catch (Throwable t) {
            qupath.fx.dialogs.Dialogs.showMessageDialog(windowTitle, windowBody)
        }
    }
}

// ── Sabitler ve önceki sonuç güvenliği (SORULMADAN silinmez) ────────────────
String BASE_CONSENSUS = "Tam Uzlaşı (Kesişim)"
String BASE_DISAGREE  = "Uyuşmazlık (Fark)"
def MODE_ADD     = 'add'
def MODE_REPLACE = 'replace'

// A matching display name does not establish ownership. Preserve unmarked drawings.
String OWNER_KEY = 'atolye.consensus.owner'
String OWNER_VALUE = 'yardimci-anotasyon-konsensus/v1'
def isOutput = { ann -> ann.getMetadata().get(OWNER_KEY) == OWNER_VALUE }
def nextOwnName = { hierarchy, String base ->
    def used = hierarchy.getAnnotationObjects().collect { it.getName() } as Set
    int i = 1
    while (used.contains(i == 1 ? base : base + ' (' + i + ')')) i++
    return i == 1 ? base : base + ' (' + i + ')'
}

String mevcutArg = null
boolean reportOnly = false
if (isHeadless) {
    def options = [:]
    def scriptArgs = binding.hasVariable('args') ? binding.getVariable('args') : []
    for (def raw in (scriptArgs ?: [])) {
        def parts = raw.toString().split('=', 2)
        def key = parts[0].trim()
        def value = parts.size() == 2 ? parts[1].trim().toLowerCase(java.util.Locale.ROOT) : ''
        if (options.containsKey(key) || !(key == 'mevcut' && value in ['ekle', 'degistir'] ||
                key == 'rapor' && value == 'evet')) {
            println workshopText('script.1704ba8f81bf', 'Geçersiz seçenek. Yalnız rapor=evet, mevcut=ekle veya mevcut=degistir kullanın.')
            return
        }
        options[key] = value
    }
    if (options.size() > 1) {
        println workshopText('script.1704ba8f81bf', 'Geçersiz seçenek. Yalnız rapor=evet, mevcut=ekle veya mevcut=degistir kullanın.')
        return
    }
    mevcutArg = options.mevcut
    reportOnly = options.rapor == 'evet'
}

// ── 1) Ön kontroller ────────────────────────────────────────────────────────
def imageData = QP.getCurrentImageData()
if (imageData == null) {
    if (isHeadless) { println workshopText('script.b4c901dc184b', "Görüntü açık değil"); return }
    Dialogs.showErrorMessage(workshopText('script.b4c901dc184b', "Görüntü açık değil"),
        workshopText('script.44a8034164f2', "Önce en az iki gözlemci sınıfı içeren bir lam açın."))
    return
}

def hierarchy = imageData.getHierarchy()
def cal = imageData.getServer().getPixelCalibration()
double pw = cal.getPixelWidthMicrons()
double ph = cal.getPixelHeightMicrons()
boolean calibrated = Double.isFinite(pw) && Double.isFinite(ph) && pw > 0 && ph > 0
double pxToArea = calibrated ? (pw * ph) : 1.0d
String areaUnit = calibrated ? "µm²" : "px²"

def inputs = hierarchy.getAnnotationObjects()
    .findAll { it.getROI()?.isArea() && it.getPathClass() != null && !isOutput(it) }
def classNames = inputs.collect { it.getPathClass().toString() }
    .unique()
    .sort()

if (classNames.size() < 2) {
    def msg = workshopText('script.5dff0ba81a2f', 'Çoklu gözlemci uzlaşısı için en az İKİ farklı sınıfta alan anotasyonu gerekir.')
    if (isHeadless) println msg else Dialogs.showErrorMessage(workshopText('script.f34b330b89e2', "Yetersiz sınıf"), msg)
    return
}

// ── 2) Gözlemci sınıflarını ve çıktı kipini seç ─────────────────────────────
List<String> selectedClasses = []
boolean createAnnotations = !reportOnly
if (isHeadless) {
    selectedClasses = classNames
} else {
    def result = new java.util.concurrent.atomic.AtomicReference(null)
    def latch = new java.util.concurrent.CountDownLatch(1)
    def chooseObservers = {
        try {
            def dlg = new javafx.scene.control.Dialog()
            dlg.setTitle(workshopText('script.f28efe235e3e', 'Çoklu gözlemci anotasyon uzlaşısı'))
            dlg.setHeaderText(workshopText('script.b240ecbfd075', 'Karşılaştırılacak gözlemci sınıflarını seçin (en az 2):'))
            def box = new javafx.scene.layout.VBox(6)
            box.setPadding(new javafx.geometry.Insets(10))
            def checks = classNames.collect { String cn ->
                def cb = new javafx.scene.control.CheckBox(cn)
                cb.setSelected(true)
                box.getChildren().add(cb)
                return cb
            }
            def sep = new javafx.scene.control.Separator()
            def createCb = new javafx.scene.control.CheckBox(workshopText('script.44ec0543bb08', 'Tam Uzlaşı (Kesişim) ve Uyuşmazlık (Fark) anotasyonlarını oluştur'))
            createCb.setSelected(true)
            box.getChildren().addAll(sep, createCb)
            def scroll = new javafx.scene.control.ScrollPane(box)
            scroll.setFitToWidth(true)
            scroll.setPrefHeight(Math.min(320, 90 + classNames.size() * 26))
            dlg.getDialogPane().setContent(scroll)
            dlg.getDialogPane().getButtonTypes().addAll(javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL)
            dlg.setResultConverter { bt ->
                if (bt == javafx.scene.control.ButtonType.OK) {
                    return [classes: checks.findAll { it.isSelected() }.collect { it.getText() }, create: createCb.isSelected()]
                }
                return null
            }
            def opt = dlg.showAndWait()
            if (opt.isPresent()) result.set(opt.get())
        } finally {
            latch.countDown()
        }
    }
    if (javafx.application.Platform.isFxApplicationThread()) chooseObservers()
    else {
        javafx.application.Platform.runLater(chooseObservers as Runnable)
        latch.await()
    }
    def picked = result.get()
    if (picked == null) { println workshopText('script.fee85e45842b', 'İptal edildi.'); return }
    selectedClasses = picked.classes as List<String>
    createAnnotations = (boolean) picked.create
}

if (selectedClasses.size() < 2) {
    def msg = workshopText('script.5dff0ba81a2f', 'Çoklu gözlemci uzlaşısı için en az İKİ farklı sınıfta alan anotasyonu gerekir.')
    if (isHeadless) println msg else Dialogs.showWarningNotification(workshopText('script.f28efe235e3e', 'Çoklu gözlemci anotasyon uzlaşısı'), msg)
    return
}

// ── 3) Önceki uzlaşı anotasyonları varsa HESAPLAMADAN ÖNCE sor ──────────────
def chosen = inputs.findAll { selectedClasses.contains(it.getPathClass().toString()) }
def planes = chosen.collect { it.getROI().getImagePlane() }.unique()
if (planes.size() != 1) {
    def msg = workshopText('script.b47b01476e24', 'Aynı görüntü düzleminde çizilmiş sınıfları seçin. Hiçbir değişiklik yapılmadı.')
    if (isHeadless) println msg else Dialogs.showErrorMessage(workshopText('script.f28efe235e3e', 'Çoklu gözlemci anotasyon uzlaşısı'), msg)
    return
}
def plane = planes.first()
def prev = hierarchy.getAnnotationObjects().findAll { isOutput(it) && it.getROI()?.getImagePlane() == plane }
String writeMode = MODE_ADD
if (createAnnotations) {
    if (!prev.isEmpty()) {
        if (isHeadless) {
            if (mevcutArg == null) {
                println workshopText('script.8338aa091c65', 'DURDURULDU: Önceki uzlaşı anotasyonları var. Başsız kipte -a mevcut=ekle veya -a mevcut=degistir verin.')
                return
            }
            writeMode = (mevcutArg == 'degistir') ? MODE_REPLACE : MODE_ADD
        } else {
            String optAdd = workshopText('script.e6b0dca2f71e', 'Öncekine dokunma — yeni bir özet olarak ekle (varsayılan)')
            String optRep = workshopText('script.a6acda1d7a48', 'Öncekini değiştir (yalnız bu yardımcının uzlaşı anotasyonları silinir)')
            def pick = Dialogs.showChoiceDialog(
                workshopText('script.f85eef32fe02', 'Önceki uzlaşı anotasyonları'),
                String.format(java.util.Locale.US, workshopText('script.9eff82675595', 'Bu lamda bu yardımcının oluşturduğu %,d uzlaşı anotasyonu zaten var.\n\n"Ekle" hiçbir şeyi silmez. "Değiştir" yalnız önceki uzlaşı anotasyonlarını siler.'), prev.size()),
                [optAdd, optRep], optAdd)
            if (pick == null) { println workshopText('script.fee85e45842b', 'İptal edildi.'); return }
            if (pick == optRep) {
                boolean ok = Dialogs.showConfirmDialog(
                    workshopText('script.0f367bb82c3c', 'Önceki uzlaşı anotasyonları silinecek'),
                    String.format(java.util.Locale.US, workshopText('script.d8434baf5b27', '%,d önceki uzlaşı anotasyonu silinecek. Kendi gözlemci anotasyonlarınıza dokunulmaz.\n\nDevam edilsin mi?'), prev.size()))
                if (!ok) { println workshopText('script.fee85e45842b', 'İptal edildi.'); return }
                writeMode = MODE_REPLACE
            }
        }
    }
}

// ── 4) Her gözlemci sınıfının birleşik geometrisini oluştur ─────────────────
def geometryFailure = {
    def msg = workshopText('script.f71f9da13684', 'Geometri hesaplanamadı. Çizimleri denetleyin. Önceki sonuçlar korundu.')
    if (isHeadless) println msg else Dialogs.showErrorMessage(workshopText('script.f28efe235e3e', 'Çoklu gözlemci anotasyon uzlaşısı'), msg)
}
def classGeoms = new LinkedHashMap<String, Geometry>()
try {
    selectedClasses.each { String cn ->
        def geoms = chosen.findAll { it.getPathClass().toString() == cn }.collect { ann ->
            Geometry g = ann.getROI().getGeometry()
            if (!g.isValid()) g = g.buffer(0)
            if (!g.isValid() || g.isEmpty() || !(g.getArea() > 0)) throw new IllegalArgumentException()
            g
        }
        def union = UnaryUnionOp.union(geoms)
        if (!union || union.isEmpty() || !union.isValid()) throw new IllegalArgumentException()
        classGeoms[cn] = union
    }
} catch (RuntimeException invalid) {
    geometryFailure()
    return
}
def validClasses = classGeoms.keySet().toList()

// ── 5) İkili Dice / IoU ve genel kesişim/birleşim hesabı ────────────────────
def sb = new StringBuilder()
sb << workshopText('script.3c1c373ef9df', 'ÇOKLU GÖZLEMCİ ANOTASYON UZLAŞISI (DICE / IoU)\n')
sb << "════════════════════════════════════════════════════════════\n"
sb << String.format(java.util.Locale.US, workshopText('script.d932b75c9b17', 'Gözlemci sınıfı : %d  |  Alan birimi : %s\n\n'), validClasses.size(), areaUnit)

sb << workshopText('script.30a4ff6436fd', 'Sınıf toplam alanları:\n')
validClasses.each { String cn ->
    double a = classGeoms[cn].getArea() * pxToArea
    sb << String.format(java.util.Locale.US, "  • %-24s : %,.1f %s\n", cn, a, areaUnit)
}

sb << '\n' + workshopText('script.a00a14f48e0b', 'İkili uzlaşı tablosu (Dice ve IoU):\n')
sb << String.format(java.util.Locale.US, "  %-20s %-20s %8s %8s %14s\n", workshopText('script.44a39e2659a5', 'Sınıf A'),
    workshopText('script.a29ec609fe63', 'Sınıf B'), "Dice", "IoU",
    workshopText('script.6508c0c1d8c7', 'Kesişim') + ' (' + areaUnit + ')')
sb << "  " + ("─" * 74) + "\n"

def diceValues = []
def iouValues = []
for (int i = 0; i < validClasses.size() - 1; i++) {
    for (int j = i + 1; j < validClasses.size(); j++) {
        String cA = validClasses[i], cB = validClasses[j]
        Geometry gA = classGeoms[cA], gB = classGeoms[cB]
        double aA = gA.getArea() * pxToArea
        double aB = gB.getArea() * pxToArea
        double interA
        try {
            interA = gA.intersection(gB).getArea() * pxToArea
        } catch (RuntimeException invalid) {
            geometryFailure()
            return
        }
        double unionA = Math.max(0.0d, aA + aB - interA)
        double dice = (aA + aB > 0.0d) ? (2.0d * interA / (aA + aB)) : 0.0d
        double iou  = (unionA > 0.0d) ? (interA / unionA) : 0.0d
        diceValues << dice
        iouValues << iou
        sb << String.format(java.util.Locale.US, "  %-20s %-20s %8.3f %8.3f %14.1f\n", cA, cB, dice, iou, interA)
    }
}

double meanDice = diceValues.sum() / diceValues.size()
double meanIou  = iouValues.sum() / iouValues.size()
sb << "  " + ("─" * 74) + "\n"
sb << String.format(java.util.Locale.US, workshopText('script.b7f96013d048', '  Ortalama ikili Dice : %.3f  |  Ortalama ikili IoU : %.3f\n\n'), meanDice, meanIou)

// Genel kesişim (tüm gözlemcilerin ortak alanı) ve genel birleşim
Geometry allInter = classGeoms[validClasses[0]]
Geometry allUnion = classGeoms[validClasses[0]]
Geometry allDisagree
try {
    for (int i = 1; i < validClasses.size(); i++) {
        Geometry gNext = classGeoms[validClasses[i]]
        if (!allInter.isEmpty()) allInter = allInter.intersection(gNext)
        allUnion = allUnion.union(gNext)
    }
    allDisagree = allInter.isEmpty() ? allUnion : allUnion.difference(allInter)
} catch (RuntimeException invalid) {
    geometryFailure()
    return
}

double interAreaAll = (allInter != null && !allInter.isEmpty()) ? allInter.getArea() * pxToArea : 0.0d
double unionAreaAll = (allUnion != null && !allUnion.isEmpty()) ? allUnion.getArea() * pxToArea : 0.0d
double disagreeArea = (allDisagree != null && !allDisagree.isEmpty()) ? allDisagree.getArea() * pxToArea : 0.0d
double allIou = (unionAreaAll > 0.0d) ? (interAreaAll / unionAreaAll) : 0.0d

sb << workshopText('script.4f251817cf96', 'Genel çoklu gözlemci özeti:\n')
sb << String.format(java.util.Locale.US, workshopText('script.390af1f86781', '  • Tam uzlaşı (tüm sınıfların kesişimi) : %,.1f %s (genel IoU = %.3f)\n  • Toplam birleşim alanı                : %,.1f %s\n  • Uyuşmazlık alanı (birleşim − kesişim): %,.1f %s\n'),
    interAreaAll, areaUnit, allIou, unionAreaAll, areaUnit, disagreeArea, areaUnit)

// ── 6) İsteğe bağlı anotasyon oluşturma ─────────────────────────────────────
if (createAnnotations) {
    def created = []
    if (allInter != null && !allInter.isEmpty() && interAreaAll > 0.0d) {
        def roi = GeometryTools.geometryToROI(allInter, plane)
        def ann = PathObjects.createAnnotationObject(roi, PathClass.fromString("Tam Uzlaşı"))
        ann.setName(nextOwnName(hierarchy, BASE_CONSENSUS))
        ann.getMeasurementList().put("Ortalama ikili Dice", meanDice)
        ann.getMeasurementList().put("Genel IoU", allIou)
        created << ann
    }
    if (allDisagree != null && !allDisagree.isEmpty() && disagreeArea > 0.0d) {
        def roi = GeometryTools.geometryToROI(allDisagree, plane)
        def ann = PathObjects.createAnnotationObject(roi, PathClass.fromString("Uyuşmazlık"))
        ann.setName(nextOwnName(hierarchy, BASE_DISAGREE))
        created << ann
    }
    if (!created.isEmpty()) {
        created.each { it.getMetadata().put(OWNER_KEY, OWNER_VALUE) }
        hierarchy.addObjects(created)
        if (writeMode == MODE_REPLACE) {
            hierarchy.removeObjects(prev.findAll { isOutput(it) }, true)
        } else if (!prev.isEmpty()) {
            sb << workshopText('script.360e891ece4c', '\nÖnceki sonuçlar korundu. Silmek için Hierarchy bölümünde ilgili çıktıyı seçin.\n')
            sb << prev.collect { it.getName() }.join(', ') + '\n'
        }
        hierarchy.fireHierarchyChangedEvent(this)
        sb << String.format(java.util.Locale.US, workshopText('script.da67a2d3b6d7', '\n✓ %,d uzlaşı/uyuşmazlık anotasyonu eklendi.\n'), created.size())
    }
}

sb << '\n' + workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
showResultWindow(workshopText('script.f28efe235e3e', 'Çoklu gözlemci anotasyon uzlaşısı'), sb.toString())
println String.format(java.util.Locale.US, workshopText('script.7b432a4633e9', '✓ Çoklu gözlemci uzlaşısı tamamlandı: %d sınıf, ort. Dice=%.3f, ort. IoU=%.3f.'), validClasses.size(), meanDice, meanIou)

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
