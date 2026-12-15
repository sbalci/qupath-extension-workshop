/**
 * Yardımcı - Kalibrasyon (piksel boyutu)
 * --------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 * Açık lamın piksel boyutunu (µm/px) ayarlar. QuPath fiziksel ölçeği bu
 * sayıdan bilir; eksikse alan/yoğunluk/çap ölçümleri yanlış olur — "Kalibrasyon
 * yok" uyarısının çözümü budur.
 *
 * TEK PENCERE: Tüm akış tek bir pencerede adım adım ilerler — yöntem seçimi,
 * değer/cetvel girişi, proje-geneli sorusu ve sonuç. Ayrı pop-up dialog açılmaz.
 *
 * İKİ MOD:
 *   A) Doğrudan değer gir — µm/px değerini elle girin.
 *      Atölye tarayıcıları: Leica Aperio GT450 (40×) ≈ 0.26 µm/px;
 *                           Aperio AT2 (40×) ≈ 0.25 µm/px (20× ≈ 0.50).
 *      Not: Yerel Aperio .svs dosyaları piksel boyutunu zaten gömer (QuPath
 *      otomatik kalibre eder); bu araç asıl olarak meta verisi silinmiş
 *      dönüştürülmüş/dışa aktarılmış dosyalar (ör. TIFF) içindir.
 *   B) Cetvelden ölç — Çizgi (Line) aracı otomatik seçilir; bilinen uzunlukta
 *      bir çizgi çizip "Ölç"e basın (çizgi yoksa pencere açık kalır, satır-içi
 *      uyarı çıkar — yeniden çalıştırma GEREKMEZ). Gerçek uzunluğu (µm) girin →
 *      µm/px = gerçek_µm ÷ çizgi_uzunluğu_px.
 *
 * KAPSAM: Açık görüntü (her zaman). Mod A'da isteğe bağlı: projedeki tüm
 *         KALİBRE EDİLMEMİŞ görüntülere de uygula (kalibre olanlara dokunmaz).
 *
 * ⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.
 */

import qupath.fx.dialogs.Dialogs
import qupath.lib.scripting.QP
import qupath.lib.images.servers.ImageServerMetadata

def isHeadless = qupath.lib.gui.QuPathGUI.getInstance() == null

// ── UI yardımcıları (modül 6/7 sihirbazlarıyla aynı) ───────────────────────
def faIcon = { String glyphName ->
    try {
        def node = org.controlsfx.glyphfont.Glyph.create('FontAwesome|' + glyphName)
        node.setStyle('-fx-text-fill: -fx-text-base-color;')
        return node
    } catch (Throwable ignored) { return null }
}
def navButton = { String text, Closure action, String tooltip = null, String icon = null ->
    def b = new javafx.scene.control.Button(text); b.setOnAction({ action() })
    if (tooltip) b.setTooltip(new javafx.scene.control.Tooltip(tooltip))
    if (icon) { def g = faIcon(icon); if (g != null) b.setGraphic(g) }
    return b
}
def busyBar = { ->
    def pb = new javafx.scene.control.ProgressBar(); pb.setProgress(-1.0); pb.setMaxWidth(Double.MAX_VALUE); return pb
}

// ── İş mantığı (arka planda çağrılır) ──────────────────────────────────────
def applyMeta = { imgData, double px ->
    def srv = imgData.getServer()
    def newMeta = new ImageServerMetadata.Builder(srv.getMetadata())
        .pixelSizeMicrons(px, px)
        .build()
    imgData.updateServerMetadata(newMeta)
}

// Açık görüntüye uygula (bellekte) + projedeyse diske yaz (best-effort).
def runApply = { double px ->
    try {
        def imageData = QP.getCurrentImageData()
        if (imageData == null) return [ok:false, error:workshopText('script.da80fab350d1', 'Görüntü açık değil.')]
        applyMeta(imageData, px)
        boolean persisted = false
        def project = QP.getProject()
        def currentEntry = (project != null) ? QP.getProjectEntry() : null
        if (currentEntry != null) {
            try { currentEntry.saveImageData(imageData); persisted = true }
            catch (Throwable t) { println "Uyarı: açık görüntü diske yazılamadı (${t.getClass().getSimpleName()})." }
        }
        return [ok:true, persisted:persisted, hasProject:(project != null)]
    } catch (Throwable t) {
        return [ok:false, error: t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: workshopText('script.5c099e44e889', '(mesaj yok)'))]
    }
}

// Proje genelinde kalibre edilmemişlere uygula (yalnız Mod A).
def runBatch = { double px ->
    int updated = 0, skipped = 0
    try {
        def project = QP.getProject()
        if (project == null) return [ok:false, error:workshopText('script.68f3ac6e4037', 'Proje yok.')]
        def currentEntry = QP.getProjectEntry()
        for (entry in project.getImageList()) {
            try {
                if (currentEntry != null && entry == currentEntry) continue
                entry.readImageData().withCloseable { ed ->
                    if (!ed.getServer().getPixelCalibration().hasPixelSizeMicrons()) {
                        applyMeta(ed, px); entry.saveImageData(ed); updated++
                    } else { skipped++ }
                }
            } catch (Throwable t) {
                println "Uyarı: ${entry.getImageName()} güncellenemedi (${t.getClass().getSimpleName()})."
            }
        }
        return [ok:true, updated:updated, skipped:skipped]
    } catch (Throwable t) {
        return [ok:false, error: t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: workshopText('script.5c099e44e889', '(mesaj yok)'))]
    }
}

// Her render'da görüntü/proje/kalibrasyon durumunu tazeler.
def computeState = { ->
    def st = [image:false, project:false, calibrated:false, curPx:0.0d, curStr:workshopText('script.9975ef479ae0', 'tanımsız (NaN)')]
    def imageData = QP.getCurrentImageData()
    st.image = imageData != null
    if (imageData != null) {
        def cal = imageData.getServer().getPixelCalibration()
        double px = cal.getPixelWidthMicrons()
        st.calibrated = cal.hasPixelSizeMicrons()
        st.curPx = px
        st.curStr = st.calibrated ? String.format(java.util.Locale.US, "%.4f µm/px", px) : workshopText('script.9975ef479ae0', 'tanımsız (NaN)')
    }
    st.project = QP.getProject() != null
    return st
}

// ── Headless (GUI yok): etkileşimsiz çalışılamaz, durumu yaz ve çık ─────────
if (isHeadless) {
    def s = computeState()
    println "Kalibrasyon (headless): görüntü=${s.image} kalibre=${s.calibrated} (${s.curStr}) proje=${s.project}"
    println "GUI olmadan kalibrasyon etkileşimi yok — µm/px değerini bir insanın girmesi gerekir."
    return
}

// ── Tek pencere, adım adım render ──────────────────────────────────────────
// Stage/Scene YALNIZ FX uygulama iş parçacığında oluşturulabilir; betik arka
// planda çalıştığından stage aşağıdaki Platform.runLater içinde oluşturulur.
def stage = null

// CHOICE | DIRECT | RULER_DRAW | RULER_LEN | APPLYING | BATCH_ASK | BATCHING | RESULT
def step = new java.util.concurrent.atomic.AtomicReference('CHOICE')
def modeRef = new java.util.concurrent.atomic.AtomicReference(null)     // 'direct' | 'ruler'
def newPxRef = new java.util.concurrent.atomic.AtomicReference(null)    // Double
def methodNoteRef = new java.util.concurrent.atomic.AtomicReference('') // String
def prevStrRef = new java.util.concurrent.atomic.AtomicReference('')    // önceki kalibrasyon (özet için)
def lineRef = new java.util.concurrent.atomic.AtomicReference(null)     // PathObject (çizgi)
def lenPxRef = new java.util.concurrent.atomic.AtomicReference(null)    // Double (piksel)
def applyResultRef = new java.util.concurrent.atomic.AtomicReference(null) // Map
def batchResultRef = new java.util.concurrent.atomic.AtomicReference(null) // Map | null
def directWarnedRef = new java.util.concurrent.atomic.AtomicBoolean(false) // sıra-dışı değer iki-adımlı onayı
def render  // ileri bildirim

// Seçili/var olan tek çizgiyi bul: önce seçili çizgi, yoksa tam bir çizgi anotasyonu.
def findLine = { ->
    def sel = QP.getSelectedObject()
    if (sel != null && sel.getROI()?.isLine()) return sel
    def lines = QP.getAnnotationObjects().findAll { it.getROI()?.isLine() }
    if (lines.size() == 1) return lines[0]
    return null
}

// Sonuç özet metni (RESULT TextArea'sında gösterilir).
def buildSummary = { ->
    def b = new StringBuilder()
    b << workshopText('script.46227bd8a0d2', 'Kalibrasyon güncellendi.\n\n')
    b << String.format(java.util.Locale.US, workshopText('script.df8f23a4f294', '  Yöntem        : %s\n'), methodNoteRef.get())
    b << String.format(java.util.Locale.US, workshopText('script.80a1ffc08367', '  Önceki        : %s\n'), prevStrRef.get())
    b << String.format(java.util.Locale.US, workshopText('script.bd29cac2241e', '  Yeni          : %.4f µm/px\n'), (double) newPxRef.get())
    def ar = applyResultRef.get()
    boolean persisted = (ar != null && ar.persisted)
    boolean hasProject = (ar != null && ar.hasProject)
    b << workshopText('script.596f90c0462a', '  Diske yazıldı : ') + (persisted ? workshopText('script.b4dc4a6fdf54', 'evet (proje)') : (hasProject ? workshopText('script.5935eed908c4', 'hayır') : workshopText('script.df6e3427c119', 'proje yok — yalnız bellek'))) + "\n"
    def br = batchResultRef.get()
    if (br != null && br.ok) {
        b << String.format(java.util.Locale.US, workshopText('script.d6515821cda5', '  Proje geneli  : %d güncellendi, %d zaten kalibre\n'), (int) br.updated, (int) br.skipped)
    }
    b << workshopText('script.0b2a4fc0b1cf', '\nDoğrulama: Line (çizgi, L) aracıyla tipik bir tümör çekirdeği çapı ~8–12 µm görünmeli.\n')
    b << workshopText('script.0a96d0aa4dbc', '\n⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
    return b.toString()
}

// ── Arka plan: açık görüntüye uygula → busy → sonraki adım ──────────────────
def startApply = { ->
    step.set('APPLYING'); render()
    def worker = new Thread({
        def r = runApply((double) newPxRef.get())
        javafx.application.Platform.runLater {
            applyResultRef.set(r)
            // Ölçek çubuğu/ruler tazelensin (mevcut idiomu koruyor).
            try { qupath.lib.gui.QuPathGUI.getInstance()?.getViewer()?.repaintEntireImage() } catch (Throwable ignored) {}
            if (!r.ok) { step.set('RESULT'); render(); return }
            if (modeRef.get() == 'direct' && r.hasProject) { step.set('BATCH_ASK'); render() }
            else { batchResultRef.set(null); step.set('RESULT'); render() }
        }
    }, 'AtolyeCalApply'); worker.setDaemon(true); worker.start()
}

// ── Arka plan: proje-geneli batch → busy → sonuç ────────────────────────────
def startBatch = { ->
    step.set('BATCHING'); render()
    def worker = new Thread({
        def r = runBatch((double) newPxRef.get())
        javafx.application.Platform.runLater { batchResultRef.set(r); step.set('RESULT'); render() }
    }, 'AtolyeCalBatch'); worker.setDaemon(true); worker.start()
}

render = { ->
    if (stage != null) stage.setAlwaysOnTop(true)   // her render'da üstte-kal yeniden uygulanır
    def s = computeState()
    def content = new javafx.scene.layout.VBox(10)
    content.setPadding(new javafx.geometry.Insets(14))
    def buttons = new javafx.scene.layout.HBox(8)
    buttons.setAlignment(javafx.geometry.Pos.CENTER_RIGHT)

    def title = new javafx.scene.control.Label()
    title.setStyle('-fx-font-size: 14px; -fx-font-weight: bold;')
    def bodyLbl = new javafx.scene.control.Label()
    bodyLbl.setWrapText(true)
    content.getChildren().addAll(title, bodyLbl)

    def cur = step.get()
    if (cur == 'CHOICE') {
        if (!s.image) {
            title.setText(workshopText('script.b4c901dc184b', 'Görüntü açık değil'))
            bodyLbl.setText(workshopText('script.5bcdb273e5dc', 'Önce bir lam açın, sonra "⟳ Yenile"ye basın.'))
            buttons.getChildren().addAll(
                navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }),
                navButton(workshopText('script.e8e5dcb69dea', '⟳ Yenile'), { render() }))
        } else {
            title.setText(workshopText('script.188fc7ddbdb3', 'Kalibrasyon — yöntem seçin'))
            bodyLbl.setText(
                (s.calibrated
                    ? "${workshopText('script.6e1140671c95', 'ℹ Bu görüntü ZATEN kalibre: ')}${s.curStr}.\n\n"
                    : workshopText('script.1450ce95668b', "⚠ Bu görüntüde kalibrasyon YOK (µm/px tanımsız).\n\n")) +
                workshopText('script.147d0fd7af74', "Piksel boyutunu (µm/px) nasıl ayarlamak istersiniz?\n\n") +
                workshopText('script.07108762f72e', "• Doğrudan değer: tarayıcı değerini elle girin\n") +
                "    (GT450 40× ≈ 0.26 · AT2 40× ≈ 0.25 / 20× ≈ 0.50)\n" +
                workshopText('script.02d8abdd21b7', "• Cetvelden ölç: bilinen uzunlukta bir çizgi çizip ölçün"))
            buttons.getChildren().addAll(
                navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }),
                navButton(workshopText('script.dae97decd57b', 'Cetvelden ölç'), {
                    modeRef.set('ruler')
                    // En-iyi-çaba: Çizgi (Line) aracına geç (FX thread; sürüm farklarına karşı iki deneme).
                    try { qupath.lib.gui.QuPathGUI.getInstance()?.getToolManager()?.setSelectedTool(qupath.lib.gui.viewer.tools.PathTools.LINE) }
                    catch (Throwable t1) {
                        try { qupath.lib.gui.QuPathGUI.getInstance()?.setSelectedTool(qupath.lib.gui.viewer.tools.PathTools.LINE) } catch (Throwable t2) {}
                    }
                    def existing = findLine()
                    double existingLenPx = existing == null ? 0d : existing.getROI().getLength()
                    if (Double.isFinite(existingLenPx) && existingLenPx > 0) {
                        lineRef.set(existing); lenPxRef.set(existingLenPx); step.set('RULER_LEN')
                    } else { step.set('RULER_DRAW') }
                    render()
                }, workshopText('script.6dd5c9b203f8', 'Bilinen uzunlukta bir çizgi çizip ölçerek µm/px hesaplar'), 'PENCIL'),
                navButton(workshopText('script.d11fb0ed94ac', 'Doğrudan değer ▶'), {
                    modeRef.set('direct'); directWarnedRef.set(false); step.set('DIRECT'); render()
                }, workshopText('script.2be7ccff4052', 'Tarayıcı µm/px değerini elle girin'), 'KEYBOARD_ALT'))
        }
    } else if (cur == 'DIRECT') {
        title.setText(workshopText('script.e0887aca6277', 'Doğrudan değer gir'))
        bodyLbl.setText(
            "${workshopText('script.515d63239a65', 'Şu anki piksel boyutu: ')}${s.curStr}\n\n" +
            workshopText('script.c518340d0e14', "Yeni piksel boyutu (µm/px):\n") +
            "  • Leica Aperio GT450 (40×) ≈ 0.26\n" +
            "  • Leica Aperio AT2 (40×) ≈ 0.25  (20× ≈ 0.50)\n\n" +
            workshopText('script.b7891dcf685c', "Not: Yerel .svs dosyaları bu değeri zaten içerir; bu araç meta verisi\n") +
            workshopText('script.9cb9a37957ac', "eksik (ör. dışa aktarılmış TIFF) dosyalar içindir."))
        def field = new javafx.scene.control.TextField('0.26'); field.setPrefColumnCount(10)
        field.textProperty().addListener({ obs, o, n -> directWarnedRef.set(false) } as javafx.beans.value.ChangeListener)
        def errLbl = new javafx.scene.control.Label(); errLbl.setWrapText(true)
        content.getChildren().addAll(
            new javafx.scene.layout.HBox(8, new javafx.scene.control.Label('µm/px:'), field), errLbl)
        def applyDirect = {
            double px
            try { px = Double.parseDouble(field.getText().toString().trim().replace(',' as char, '.' as char)) }
            catch (Exception e) {
                errLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                errLbl.setText(workshopText('script.2c9572cb5c23', '⚠ Sayısal bir µm/px değeri girin (ör. 0.26).')); return
            }
            if (!Double.isFinite(px) || px <= 0) {
                errLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                errLbl.setText(workshopText('script.f14cafe989d7', '⚠ Piksel boyutu sonlu ve pozitif olmalı.')); return
            }
            if ((px < 0.05 || px > 2.0) && !directWarnedRef.get()) {
                directWarnedRef.set(true)
                errLbl.setStyle('-fx-text-fill: #cc7a00;')   // amber: sıra-dışı değer onayı
                errLbl.setText(String.format(java.util.Locale.US,
                    workshopText('script.b21d18036299', '⚠ %.4f µm/px tipik patoloji aralığının (0.05–2.0) dışında. Yine de uygulamak için "Uygula"ya tekrar basın.'), px))
                return
            }
            newPxRef.set((Double) px); methodNoteRef.set(workshopText('script.bdcbc4a8cef1', 'Doğrudan giriş')); prevStrRef.set(s.curStr)
            startApply()
        }
        field.setOnAction({ applyDirect() })
        buttons.getChildren().addAll(
            navButton(workshopText('script.7dfd804d8334', '◀ Geri'), { step.set('CHOICE'); render() }),
            navButton(workshopText('script.e952a28ff5bc', 'Uygula ▶'), { applyDirect() }, workshopText('script.c4cafe8aa6a5', 'Bu değeri açık görüntüye uygular')))
    } else if (cur == 'RULER_DRAW') {
        title.setText(workshopText('script.cd700d7a6086', 'Cetvel — çizgi çizin'))
        bodyLbl.setText(
            workshopText('script.5310d6be54dc', "Çizgi (Line) aracı seçili olmalı — değilse araç çubuğundan seçin.\n\n" +
            '1. Bilinen uzunlukta bir yapının üzerine bir çizgi çizin\n' +
            '   (ör. gömülü ölçek çubuğu ya da bilinen çaplı bir yapı)\n' +
            '2. Aşağıdan \'Ölç ▶\'e basın\n\n' +
            'Çizgiyi yeniden çizebilirsiniz; en son/seçili çizgi kullanılır.'))
        def statusLbl = new javafx.scene.control.Label(); statusLbl.setWrapText(true)
        content.getChildren().add(statusLbl)
        buttons.getChildren().addAll(
            navButton(workshopText('script.7dfd804d8334', '◀ Geri'), { step.set('CHOICE'); render() }),
            navButton(workshopText('script.f513f120ec21', 'Ölç ▶'), {
                def line = findLine()
                if (line == null) {
                    int n = QP.getAnnotationObjects().findAll { it.getROI()?.isLine() }.size()
                    statusLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                    statusLbl.setText(n > 1
                        ? workshopText('script.dd85f50e67f6', '⚠ Birden fazla çizgi var — ölçmek istediğinizi SEÇİN, sonra tekrar "Ölç".')
                        : workshopText('script.c9728617b026', '⚠ Henüz çizgi yok — bir çizgi çizip tekrar "Ölç"e basın.'))
                    return
                }
                double lenPx = line.getROI().getLength()
                if (!Double.isFinite(lenPx) || lenPx <= 0) {
                    statusLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                    statusLbl.setText(workshopText('script.746d02e261f4', '⚠ Çizginin uzunluğu sıfır görünüyor; daha uzun bir çizgi çizin.'))
                    return
                }
                lineRef.set(line); lenPxRef.set((Double) lenPx); step.set('RULER_LEN'); render()
            }, workshopText('script.51d6f6e979fd', 'Çizdiğiniz/seçtiğiniz çizgiyi ölçer')))
    } else if (cur == 'RULER_LEN') {
        double lenPx = (double) lenPxRef.get()
        String defaultLen = '100'
        String bodyTxt
        if (s.calibrated) {
            double measuredUm = lenPx * (s.curPx as double)
            defaultLen = String.format(java.util.Locale.US, '%.1f', measuredUm)
            bodyTxt = String.format(java.util.Locale.US,
                workshopText('script.ca997f0d2e51', 'Çizgi uzunluğu: %.1f piksel.\n') +
                workshopText('script.b2e6f7736fbc', 'Bu görüntü zaten kalibre (%s), bu da bu çizgi için yaklaşık %.1f µm demek.\n\n') +
                workshopText('script.ccb04c250eb2', 'Mevcut kalibrasyon doğruysa değeri olduğu gibi bırakıp \'Uygula\'ya basın (değişmez).\n') +
                workshopText('script.ea143aec2514', 'Düzeltmek isterseniz çizginin gerçek uzunluğunu (µm) girin.'),
                lenPx, s.curStr, measuredUm)
        } else {
            bodyTxt = String.format(java.util.Locale.US,
                workshopText('script.9b7137af1566', 'Çizgi uzunluğu: %.1f piksel.\n\nBu çizginin gerçek uzunluğu kaç µm?\n') +
                workshopText('script.696ce1aff51e', '(ör. 100 µm\'lik bir ölçek çubuğu için 100)'), lenPx)
        }
        title.setText(workshopText('script.df12f33c5acf', 'Cetvel — gerçek uzunluk'))
        bodyLbl.setText(bodyTxt)
        def field = new javafx.scene.control.TextField(defaultLen); field.setPrefColumnCount(10)
        def errLbl = new javafx.scene.control.Label(); errLbl.setWrapText(true)
        content.getChildren().addAll(
            new javafx.scene.layout.HBox(8, new javafx.scene.control.Label(workshopText('script.331e5618c329', 'Gerçek uzunluk (µm):')), field), errLbl)
        def applyRuler = {
            double realUm
            try { realUm = Double.parseDouble(field.getText().toString().trim().replace(',' as char, '.' as char)) }
            catch (Exception e) {
                errLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                errLbl.setText(workshopText('script.5d59e28e32fd', '⚠ Sayısal bir uzunluk (µm) girin.')); return
            }
            if (!Double.isFinite(realUm) || realUm <= 0) {
                errLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                errLbl.setText(workshopText('script.1a8b3e6dff9f', '⚠ Uzunluk sonlu ve pozitif olmalı.')); return
            }
            double newPx = realUm / lenPx
            if (!Double.isFinite(newPx) || newPx <= 0) {
                errLbl.setStyle('-fx-text-fill: -qp-script-error-color;')
                errLbl.setText(workshopText('script.f14cafe989d7', '⚠ Piksel boyutu sonlu ve pozitif olmalı.')); return
            }
            newPxRef.set((Double) newPx)
            methodNoteRef.set(String.format(java.util.Locale.US, 'Cetvel: %.1f µm ÷ %.1f px', realUm, lenPx))
            prevStrRef.set(s.curStr)
            startApply()
        }
        field.setOnAction({ applyRuler() })
        buttons.getChildren().addAll(
            navButton(workshopText('script.7dfd804d8334', '◀ Geri'), { step.set('RULER_DRAW'); render() }),
            navButton(workshopText('script.e952a28ff5bc', 'Uygula ▶'), { applyRuler() }, workshopText('script.fce072b8dc88', 'Bu uzunluktan µm/px hesaplayıp uygular')))
    } else if (cur == 'APPLYING') {
        title.setText(workshopText('script.f0c0b29a21bb', 'Kalibrasyon uygulanıyor…'))
        bodyLbl.setText(workshopText('script.e6e7fe8a4d9e', 'Piksel boyutu açık görüntüye uygulanıyor ve (projede ise) diske yazılıyor. Lütfen bekleyin…'))
        content.getChildren().add(busyBar())
    } else if (cur == 'BATCH_ASK') {
        title.setText(workshopText('script.006cab19f832', 'Proje geneli uygula?'))
        bodyLbl.setText(String.format(java.util.Locale.US,
            workshopText('script.2973df0b6a24', "Açık görüntü %.4f µm/px olarak ayarlandı.\n\n" +
            "Projedeki TÜM kalibre edilmemiş görüntülere de aynı değeri uygulamak ister misiniz?\n" +
            "(Zaten kalibre olan görüntülere dokunulmaz.)"), (double) newPxRef.get()))
        buttons.getChildren().addAll(
            navButton(workshopText('script.5799358a5c55', 'Hayır, atla'), { batchResultRef.set(null); step.set('RESULT'); render() }),
            navButton(workshopText('script.4d0de283f4c9', 'Evet, uygula ▶'), { startBatch() },
                workshopText('script.15030c4294bb', 'Projedeki kalibre edilmemiş görüntülere de uygular')))
    } else if (cur == 'BATCHING') {
        title.setText(workshopText('script.d13fe5e22cd3', 'Proje geneli uygulanıyor…'))
        bodyLbl.setText(workshopText('script.ce74b10a32f2', 'Kalibre edilmemiş görüntüler güncelleniyor ve diske yazılıyor. Lütfen bekleyin…'))
        content.getChildren().add(busyBar())
    } else if (cur == 'RESULT') {
        def ar = applyResultRef.get()
        if (ar != null && ar.ok) {
            title.setText(workshopText('script.4f87454ce1fb', 'Kalibrasyon tamam ✅'))
            def resultArea = new javafx.scene.control.TextArea(buildSummary())
            resultArea.setEditable(false); resultArea.setWrapText(false); resultArea.setPrefRowCount(10)
            resultArea.setStyle("-fx-font-family: 'Consolas','Menlo','Courier New',monospace; -fx-font-size: 12px;")
            content.getChildren().add(resultArea)
            javafx.scene.layout.VBox.setVgrow(resultArea, javafx.scene.layout.Priority.ALWAYS)
            def copyBtn = new javafx.scene.control.Button(workshopText('script.a8bcca42d9ce', 'Kopyala'))
            copyBtn.setOnAction({
                def cb = javafx.scene.input.Clipboard.getSystemClipboard()
                def cc = new javafx.scene.input.ClipboardContent(); cc.putString(resultArea.getText()); cb.setContent(cc)
            })
            // Konsola da yaz (kayıt için).
            println String.format(java.util.Locale.US, "Kalibrasyon: %s → %.4f µm/px (%s)",
                prevStrRef.get(), (double) newPxRef.get(), methodNoteRef.get())
            buttons.getChildren().addAll(
                navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }),
                copyBtn,
                navButton(workshopText('script.210e312cc5f8', '↻ Yeniden kalibre et'), { step.set('CHOICE'); render() }, workshopText('script.6fe3456ed397', 'Baştan kalibrasyon yapar')))
        } else {
            title.setText(workshopText('script.76d5c0fa2635', 'Kalibrasyon yapılamadı'))
            bodyLbl.setText((ar?.error ?: workshopText('script.334b848286b9', 'Bilinmeyen hata.')).toString())
            buttons.getChildren().addAll(
                navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }),
                navButton(workshopText('script.11e805a92450', '↻ Tekrar dene'), { step.set('CHOICE'); render() }))
        }
    }

    def root = new javafx.scene.layout.BorderPane()
    root.setCenter(content)
    // Kalıcı sorumluluk reddi notu — tema-duyarlı (açık/koyu tema).
    def disclaimer = new javafx.scene.control.Label(workshopText('script.04e70fc651a3', 'Yalnızca araştırma/eğitim amaçlı ölçüm üretir; klinik karar üretmez.'))
    disclaimer.setWrapText(true); disclaimer.setMaxWidth(Double.MAX_VALUE)
    disclaimer.setStyle('-fx-text-fill: -fx-text-base-color; -fx-opacity: 0.6; ' +
        '-fx-font-style: italic; -fx-padding: 4 2 4 2; -fx-font-size: 11px;')
    def bottom = new javafx.scene.layout.VBox(8, disclaimer, buttons)
    bottom.setPadding(new javafx.geometry.Insets(10))
    root.setBottom(bottom)
    stage.setScene(new javafx.scene.Scene(root, 600, 500))
}

javafx.application.Platform.runLater {
    try {
        stage = new javafx.stage.Stage()
        stage.initModality(javafx.stage.Modality.NONE)
        stage.setTitle(workshopText('script.45bb7d226338', 'Kalibrasyon (piksel boyutu)'))
        stage.setAlwaysOnTop(true)
        render()
        stage.show()
    } catch (Throwable t) {
        Dialogs.showErrorMessage(workshopText('script.1ae8b103217c', 'Kalibrasyon penceresi açılamadı'), t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: ''))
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
