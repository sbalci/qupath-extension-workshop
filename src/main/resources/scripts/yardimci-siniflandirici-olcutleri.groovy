/**
 * Yardımcı - Sınıflandırıcı Başarım Ölçütleri (dengeli doğruluk · makro-F1 · MCC)
 * ------------------------------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 *
 * NE YAPAR (SALT OKUNUR):
 *   Bir sınıflandırıcının tahminlerini gerçek (referans) etiketlerle karşılaştırır.
 *   Sınıf dağılımı dengesizken ham doğruluk tek başına yanıltır; bu yüzden doğruluğun
 *   yanına iki taban çizgisi (baseline) koyar:
 *     • Çoğunluk taban çizgisi: her kayda en sık gerçek sınıfı vermenin doğruluğu.
 *     • Rastgele taban çizgisi: 1/K (K = gerçek etiketlerdeki sınıf sayısı).
 *   Örnek: 90 + 5 + 5 dağılımlı üç sınıflı bir kümede her kayda en sık sınıfı veren
 *   bir model 0.90 doğruluk alır; dengeli doğruluğu 0.33, MCC değeri 0'dır.
 *
 *   Etiket kaynağı (ikisinden biri):
 *     A. CSV/TSV dosyası: bir "gerçek" ve bir "tahmin" sütunu (olgu, slayt ya da karo düzeyi).
 *     B. Açık görüntüdeki sınıflı tespitler: tahmin = tespitin sınıfı; gerçek = tespitin
 *        içinde bulunduğu en yakın SINIFLI anotasyonun sınıfı (ya da bir tespit metadata anahtarı).
 *
 * NE ÖLÇER (ve ne ÖLÇMEZ):
 *   • Doğruluk, dengeli doğruluk, makro-F1, çok sınıflı MCC; sınıf bazında duyarlılık,
 *     kesinlik ve F1; tahminlerin sınıflara dağılımı.
 *   • Dengeli doğruluk ve makro-F1, GERÇEK etiketlerdeki K sınıf üzerinden ortalanır.
 *     Yalnızca tahminlerde görülen bir sınıf ortalamaya girmez; ona düşen her kayıt hatadır.
 *   • Tarama (sezgisel; bir kılavuzdan gelmez): dengeli doğruluk 1/K değerinin en çok 0.02
 *     üstündeyse "şans düzeyi"; buna ek olarak tahminlerin en az 0.95 kadarı tek sınıftaysa
 *     "tek sınıfa çökme". İki koşul birlikte arandığı için 96/4 dağılımlı bir kümede
 *     hatasız çalışan bir sınıflandırıcı işaretlenmez.
 *   • Sınıf adları BİREBİR karşılaştırılır ("Tumor" ile "Tumor: Positive" farklı sınıftır).
 *   • Hiçbir nesne oluşturmaz, silmez, değiştirmez; hiçbir dosya yazmaz.
 *   • Güven aralığı, istatistiksel test, klinik eşik veya yorum ÜRETMEZ.
 *
 * KULLANIM:
 *   1. [Extensions → Atölye → Yardımcılar → Skorlama ve ölçüm →
 *       Sınıflandırıcı başarım ölçütleri (dengeli doğruluk · MCC)]
 *      (ya da [Automate → Project scripts → bu betik])
 *   2. Kaynağı seçin: açık görüntüdeki sınıflı tespitler ya da bir CSV/TSV dosyası.
 *      Sınıflı tespit yoksa doğrudan dosya seçimi açılır; görüntünün açık olması gerekmez.
 *   3. Dosyada gerçek ve tahmin sütunlarını seçin. Ayırıcı (virgül · noktalı virgül · sekme)
 *      başlık satırından anlaşılır; boş ya da "NA" değerli satırlar atlanır ve sayıları raporlanır.
 *   Arayüzsüz (headless):
 *     QuPath script yardimci-siniflandirici-olcutleri.groovy --args "dosya=<etiketler.csv>"
 *       [--args "gercek=truth"] [--args "tahmin=predicted"]
 *     QuPath script yardimci-siniflandirici-olcutleri.groovy -i <görüntü>
 *       [--args "anahtar=<tespit metadata anahtarı>"]
 *     Bilinmeyen anahtar ya da uyumsuz birleşim (dosya + anahtar) hiçbir şey okunmadan durur.
 *
 * ÇIKTI:
 *   • Sonuç penceresi (kopyalanabilir metin); arayüzsüz çalıştırmada aynı rapor konsola yazılır.
 *
 * YÖNTEM REFERANSLARI:
 *   • Brodersen KH et al. (2010), ICPR — dengeli doğruluk. doi:10.1109/ICPR.2010.764
 *   • Gorodkin J (2004), Comput Biol Chem — çok sınıflı MCC.
 *     doi:10.1016/j.compbiolchem.2004.09.006
 *   • Chicco D, Jurman G (2020), BMC Genomics — MCC ile doğruluk ve F1 karşılaştırması.
 *     doi:10.1186/s12864-019-6413-7
 *   • Kang M et al. (2026), arXiv:2612.08448 — ön baskı (hakem değerlendirmesinden geçmemiş);
 *     dengesiz WSI kıyaslama kümelerinde doğruluk ile dengeli doğruluk arasındaki fark.
 *
 * ⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.
 */

import qupath.fx.dialogs.Dialogs
import qupath.fx.dialogs.FileChoosers
import qupath.lib.scripting.QP

def isHeadless = qupath.lib.gui.QuPathGUI.getInstance() == null

// Tarama eşikleri: WorkshopClassifierMetrics.java ile aynıdır (ClassifierMetricsTest ikisini eşitler).
def COLLAPSE_SHARE = 0.95d
def CHANCE_MARGIN  = 0.02d
def MAX_CLASSES    = 200
def MAX_FILE_MB    = 200

// ── showResultWindow (lint Check 8; yardimci-kesisim-alani ile aynı, yalnızca pencere daha geniş) ───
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

            stage.setScene(new javafx.scene.Scene(root, 860, 640))
            stage.show()
        } catch (Throwable t) {
            qupath.fx.dialogs.Dialogs.showMessageDialog(windowTitle, windowBody)
        }
    }
}

// ── Etiket tablosu: kodlama ─────────────────────────────────────────
// Önce katı UTF-8; geçerli UTF-8 değilse windows-1254 (Türkçe Windows'ta Excel'in "CSV" kaydı).
// UTF-16 yalnızca BOM ile tanınır (Excel "Unicode Metin").
def decodeManifest = { byte[] bytes ->
    if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE)
        return [text: new String(bytes, 2, bytes.length - 2, 'UTF-16LE'), charset: 'UTF-16LE']
    if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF)
        return [text: new String(bytes, 2, bytes.length - 2, 'UTF-16BE'), charset: 'UTF-16BE']
    try {
        def decoder = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return [text: decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString(), charset: 'UTF-8']
    } catch (java.nio.charset.CharacterCodingException notUtf8) {
        String fallback = java.nio.charset.Charset.isSupported('windows-1254') ? 'windows-1254' : 'ISO-8859-1'
        return [text: new String(bytes, fallback), charset: fallback]
    }
}

// ── Etiket tablosu: tırnak duyarlı ayrıştırma ───────────────────────
// Tırnak içindeki ayırıcı ve satır sonu alanın parçasıdır; "" bir tırnak işaretidir.
// maxRecords > 0 ise o kadar kayıttan sonra durur (yalnızca başlık okumak için).
def splitDelimited = { String text, String separator, int maxRecords ->
    char sep = separator.charAt(0)
    char quote = (char) '"'
    char lf = (char) '\n'
    char cr = (char) '\r'
    List records = new ArrayList()
    List fields = new ArrayList()
    StringBuilder cur = new StringBuilder()
    boolean inQuotes = false
    boolean wasQuoted = false
    int line = 1
    int quoteLine = 0
    int n = text.length()
    int i = 0
    while (i < n) {
        char c = text.charAt(i)
        if (inQuotes) {
            if (c == quote) {
                if (i + 1 < n && text.charAt(i + 1) == quote) {
                    cur.append(quote)
                    i++
                } else {
                    inQuotes = false
                }
            } else {
                if (c == lf) line++
                cur.append(c)
            }
        } else if (c == quote && !wasQuoted && cur.toString().trim().isEmpty()) {
            inQuotes = true
            wasQuoted = true
            quoteLine = line
            cur.setLength(0)
        } else if (c == sep) {
            fields.add(cur.toString().trim())
            cur.setLength(0)
            wasQuoted = false
        } else if (c == lf) {
            fields.add(cur.toString().trim())
            cur.setLength(0)
            if (fields.size() > 1 || wasQuoted || !fields.get(0).isEmpty()) records.add(fields)
            fields = new ArrayList()
            wasQuoted = false
            line++
            if (maxRecords > 0 && records.size() >= maxRecords) return [records: records, quoteLine: 0]
        } else if (c != cr && !(wasQuoted && Character.isWhitespace(c))) {
            cur.append(c)
        }
        i++
    }
    if (inQuotes) return [records: records, quoteLine: quoteLine]
    fields.add(cur.toString().trim())
    if (fields.size() > 1 || wasQuoted || !fields.get(0).isEmpty()) records.add(fields)
    return [records: records, quoteLine: 0]
}

// Ayırıcı başlık satırından: sekme varsa sekme; yoksa noktalı virgül virgülden çoksa o; yoksa virgül.
// Değerler kırpılır; boş ya da tam olarak "NA" olan satır atlanır ve sayılır. Hiçbir şey tahmin edilmez:
// sütun yoksa ya da bir tırnak kapanmamışsa hata döner.
def parseManifest = { String text, String truthColumn, String predictedColumn ->
    Map out = [headers: [], truth: [], predicted: [], rows: 0, skippedMissing: 0, skippedShort: 0,
               error: null, errorLine: 0, separator: null]
    String body = (text != null && text.startsWith('﻿')) ? text.substring(1) : text
    if (body == null || body.trim().isEmpty()) {
        out.error = 'empty'
        return out
    }
    String headerLine = ''
    int from = 0
    while (from < body.length()) {
        int to = body.indexOf('\n', from)
        if (to < 0) to = body.length()
        headerLine = body.substring(from, to)
        if (!headerLine.trim().isEmpty()) break
        from = to + 1
    }
    String sep = headerLine.contains('\t') ? '\t' : (headerLine.count(';') > headerLine.count(',') ? ';' : ',')
    out.separator = sep
    Map head = splitDelimited(body, sep, 1)
    if (head.quoteLine > 0) {
        out.error = 'quote'
        out.errorLine = head.quoteLine
        return out
    }
    List headers = head.records.isEmpty() ? [] : (head.records.get(0) as List)
    out.headers = headers
    int truthIndex = headers.indexOf(truthColumn)
    int predictedIndex = headers.indexOf(predictedColumn)
    if (truthIndex < 0 || predictedIndex < 0) {
        out.error = 'columns'
        return out
    }
    Map all = splitDelimited(body, sep, 0)
    if (all.quoteLine > 0) {
        out.error = 'quote'
        out.errorLine = all.quoteLine
        return out
    }
    int need = Math.max(truthIndex, predictedIndex)
    int rows = 0
    int missing = 0
    int tooShort = 0
    List truth = new ArrayList()
    List predicted = new ArrayList()
    List records = all.records as List
    for (int r = 1; r < records.size(); r++) {
        List rec = records.get(r) as List
        rows++
        if (rec.size() <= need) {
            tooShort++
            continue
        }
        String t = rec.get(truthIndex)
        String p = rec.get(predictedIndex)
        if (t.isEmpty() || p.isEmpty() || t == 'NA' || p == 'NA') {
            missing++
            continue
        }
        truth.add(t)
        predicted.add(p)
    }
    out.truth = truth
    out.predicted = predicted
    out.rows = rows
    out.skippedMissing = missing
    out.skippedShort = tooShort
    return out
}

// ── Tespitlerden etiket ─────────────────────────────────────────────
// Gerçek etiket: tespitin üstündeki en yakın SINIFLI anotasyon. Sınıfsız anotasyonlar ve
// başka tespitler (ör. hücre içindeki alt nesne) atlanarak yukarı çıkılır.
def truthFromAncestors = { def pathObject ->
    def parent = pathObject.getParent()
    while (parent != null) {
        if (parent.isAnnotation() && parent.getPathClass() != null) return parent.getPathClass().toString()
        parent = parent.getParent()
    }
    return null
}

def detectionLabels = { Collection detections, String metadataKey ->
    List truth = new ArrayList()
    List predicted = new ArrayList()
    int noPrediction = 0
    int noTruth = 0
    for (def detection : detections) {
        def predictedClass = detection.getPathClass()
        if (predictedClass == null) {
            noPrediction++
            continue
        }
        String t = null
        if (metadataKey != null) {
            def value = detection.hasMetadata() ? detection.getMetadata().get(metadataKey) : null
            if (value != null && !value.toString().trim().isEmpty()) t = value.toString().trim()
        } else {
            t = truthFromAncestors(detection)
        }
        if (t == null) {
            noTruth++
            continue
        }
        truth.add(t)
        predicted.add(predictedClass.toString())
    }
    return [truth: truth, predicted: predicted, skippedNoPrediction: noPrediction, skippedNoTruth: noTruth]
}

// ── Ölçütler ────────────────────────────────────────────────────────
// WorkshopClassifierMetrics.evaluate ile aynı hesap, aynı işlem sırası (betik eklentisiz de çalışsın diye
// burada yinelenir). Tür bildirimleri bilerek açık: Groovy'de int/int BigDecimal verir, int*int taşar.
def classifierMetrics = { List truth, List predicted ->
    if (truth == null || predicted == null || truth.isEmpty() || truth.size() != predicted.size())
        throw new IllegalArgumentException('truth and predicted must be non-empty lists of equal length')
    int n = truth.size()
    TreeSet<String> truthClasses = new TreeSet<String>()
    TreeSet<String> allClasses = new TreeSet<String>()
    for (int i = 0; i < n; i++) {
        def t = truth.get(i)
        def p = predicted.get(i)
        if (t == null || p == null) throw new IllegalArgumentException('labels must not be null (row ' + (i + 1) + ')')
        truthClasses.add(t.toString())
        allClasses.add(t.toString())
        allClasses.add(p.toString())
    }
    List<String> names = new ArrayList<String>(allClasses)
    int m = names.size()
    Map<String, Integer> index = new HashMap<String, Integer>()
    for (int i = 0; i < m; i++) index.put(names.get(i), i)
    long[] truthCount = new long[m]
    long[] predictedCount = new long[m]
    long[] truePositives = new long[m]
    for (int i = 0; i < n; i++) {
        int a = index.get(truth.get(i).toString())
        int b = index.get(predicted.get(i).toString())
        truthCount[a] = truthCount[a] + 1L
        predictedCount[b] = predictedCount[b] + 1L
        if (a == b) truePositives[a] = truePositives[a] + 1L
    }
    long correct = 0L
    long sumTT = 0L
    long sumPP = 0L
    long sumTP = 0L
    long maxTruth = -1L
    long maxPredicted = -1L
    String majorityClass = null
    String dominantClass = null
    double recallSum = 0d
    double f1Sum = 0d
    List perClass = new ArrayList()
    List predictedOnly = new ArrayList()
    for (int i = 0; i < m; i++) {
        long t = truthCount[i]
        long p = predictedCount[i]
        long tp = truePositives[i]
        correct += tp
        sumTT += t * t
        sumPP += p * p
        sumTP += t * p
        if (t > maxTruth) {
            maxTruth = t
            majorityClass = names.get(i)
        }
        if (p > maxPredicted) {
            maxPredicted = p
            dominantClass = names.get(i)
        }
        double recall = t > 0L ? ((double) tp) / ((double) t) : Double.NaN
        double precision = p > 0L ? ((double) tp) / ((double) p) : Double.NaN
        double f1 = (2.0d * tp) / ((double) (t + p))
        if (t > 0L) {
            recallSum += recall
            f1Sum += f1
        } else {
            predictedOnly.add(names.get(i))
        }
        perClass.add([name: names.get(i), truthCount: t, predictedCount: p, truePositives: tp,
                      recall: recall, precision: precision, f1: f1])
    }
    int k = truthClasses.size()
    double total = (double) n
    double accuracy = ((double) correct) / total
    double majorityBaseline = ((double) maxTruth) / total
    double balancedAccuracy = recallSum / ((double) k)
    double randomBaseline = 1.0d / ((double) k)
    double macroF1 = f1Sum / ((double) k)
    long nn = ((long) n) * ((long) n)
    long covariance = correct * ((long) n) - sumTP
    long varPredicted = nn - sumPP
    long varTruth = nn - sumTT
    double mcc = (varPredicted > 0L && varTruth > 0L) ? ((double) covariance) / (Math.sqrt((double) varPredicted) * Math.sqrt((double) varTruth)) : 0d
    double dominantShare = ((double) maxPredicted) / total
    boolean nearChance = k > 1 && (balancedAccuracy - randomBaseline) <= CHANCE_MARGIN
    boolean collapsed = nearChance && dominantShare >= COLLAPSE_SHARE
    return [total: n, numClasses: k, accuracy: accuracy, majorityBaseline: majorityBaseline, majorityClass: majorityClass,
            balancedAccuracy: balancedAccuracy, randomBaseline: randomBaseline, macroF1: macroF1, mcc: mcc,
            dominantPredictedClass: dominantClass, dominantPredictedShare: dominantShare,
            collapsedToSingleClass: collapsed, nearChance: nearChance,
            perClass: perClass, predictedOnlyClasses: predictedOnly]
}

// ── Rapor ───────────────────────────────────────────────────────────
// Dört ondalık, her zaman nokta ile; tanımsız değer "—"; "-0.0000" yazılmaz.
def ratioText = { double v -> Double.isNaN(v) ? '—' : String.format(java.util.Locale.US, '%.4f', v).replaceFirst('^-(0\\.0+)$', '$1') }

def formatReport = { Map m, List sourceLines ->
    def signedText = { double v ->
        String s = String.format(java.util.Locale.US, '%+.4f', v)
        return s == '-0.0000' ? '+0.0000' : s
    }
    def countText = { def v -> String.format(java.util.Locale.US, '%,d', v as long) }
    long n = m.total as long
    int k = m.numClasses as int
    double total = (double) n
    double majorityPercent = (m.majorityBaseline as double) * 100d
    double dominantPercent = (m.dominantPredictedShare as double) * 100d
    def dominantRow = m.perClass.find { it.name == m.dominantPredictedClass }
    double dominantTruthPercent = ((dominantRow.truthCount as long) as double) / total * 100d
    double margin = CHANCE_MARGIN
    double sharePercent = COLLAPSE_SHARE * 100d

    StringBuilder b = new StringBuilder()
    b << workshopText('script.70420bc74beb', 'SINIFLANDIRICI BAŞARIM ÖLÇÜTLERİ (salt okunur)\n')
    b << '══════════════════════════════════════════════\n\n'
    for (def sourceLine : sourceLines) b << sourceLine << '\n'

    b << workshopText('script.8788742df4b9', '\n1) VERİ\n')
    b << '───────\n'
    b << String.format(java.util.Locale.US, workshopText('script.c9192c2c84a7', '   Kayıt sayısı (N)                       : %,d\n'), n)
    b << String.format(java.util.Locale.US, workshopText('script.85ceac25443c', '   Gerçek etiketlerdeki sınıf sayısı (K)  : %d\n'), k)
    b << String.format(java.util.Locale.US, workshopText('script.b15b34665eec', '   En sık gerçek sınıf                    : %s (%%%.1f)\n'), m.majorityClass, majorityPercent)

    b << workshopText('script.4307aaeece77', '\n2) GENEL ÖLÇÜTLER\n')
    b << '─────────────────\n'
    b << String.format(java.util.Locale.US, workshopText('script.863b195ab1e4', '   Doğruluk (accuracy)                    : %s\n'), ratioText(m.accuracy as double))
    b << String.format(java.util.Locale.US, workshopText('script.c7beca1c2474', '     Çoğunluk taban çizgisi (baseline)    : %s   fark %s   (her kayda "%s" demek)\n'), ratioText(m.majorityBaseline as double), signedText((m.accuracy as double) - (m.majorityBaseline as double)), m.majorityClass)
    b << String.format(java.util.Locale.US, workshopText('script.65abb31391f8', '   Dengeli doğruluk (balanced accuracy)   : %s\n'), ratioText(m.balancedAccuracy as double))
    b << String.format(java.util.Locale.US, workshopText('script.6576dbd9029f', '     Rastgele taban çizgisi (1/K)         : %s   fark %s\n'), ratioText(m.randomBaseline as double), signedText((m.balancedAccuracy as double) - (m.randomBaseline as double)))
    b << String.format(java.util.Locale.US, workshopText('script.4c42cb902341', '   Makro-F1                               : %s\n'), ratioText(m.macroF1 as double))
    b << String.format(java.util.Locale.US, workshopText('script.cc1e01b6c966', '   MCC (Matthews korelasyon katsayısı)    : %s\n'), ratioText(m.mcc as double))

    b << workshopText('script.a519983a895a', '\n3) SINIF BAZINDA\n')
    b << '────────────────\n'
    int nameWidth = 12
    boolean anyUndefined = false
    for (def row : m.perClass) {
        nameWidth = Math.max(nameWidth, Math.min(44, (row.name as String).length()))
        if (Double.isNaN(row.recall as double) || Double.isNaN(row.precision as double)) anyUndefined = true
    }
    String rowFormat = '   %-' + nameWidth + 's %10s %10s %11s %10s %8s\n'
    b << String.format(java.util.Locale.US, rowFormat, workshopText('script.75c4ae45637f', 'Sınıf'), workshopText('script.2a113320bec0', 'Gerçek n'), workshopText('script.dcc03238b0d9', 'Tahmin n'), workshopText('script.49fd5270cd53', 'Duyarlılık'), workshopText('script.677d7ceeb570', 'Kesinlik'), 'F1')
    for (def row : m.perClass) {
        b << String.format(java.util.Locale.US, rowFormat, row.name, countText(row.truthCount), countText(row.predictedCount),
            ratioText(row.recall as double), ratioText(row.precision as double), ratioText(row.f1 as double))
    }
    if (anyUndefined) b << workshopText('script.5a290ce1a97e', '   — : tanımsız (payda sıfır: sınıf gerçek etiketlerde ya da tahminlerde hiç yok).\n')
    if (!m.predictedOnlyClasses.isEmpty()) {
        b << String.format(java.util.Locale.US, workshopText('script.902605495044', '\n   Yalnızca tahminlerde görülen sınıflar: %s\n'), m.predictedOnlyClasses.join(', '))
        b << workshopText('script.758c848d118e', '     Bu sınıflara düşen her kayıt hata sayılır; sınıflar K sayısına ve ortalamalara girmez.\n')
        b << workshopText('script.bad87e725569', '     Adlar birebir karşılaştırılır: gerçek "Tumor", tahmin "Tumor: Positive" ise ikisi farklı sınıftır.\n')
    }

    b << workshopText('script.e1f406816d68', '\n4) TAHMİN DAĞILIMI\n')
    b << '──────────────────\n'
    b << String.format(java.util.Locale.US, workshopText('script.0c3eb7b5a347', '   En çok tahmin edilen sınıf             : %s\n'), m.dominantPredictedClass)
    b << String.format(java.util.Locale.US, workshopText('script.4a68d65fbd0a', '   Tahminlerdeki payı                     : %%%.1f\n'), dominantPercent)
    b << String.format(java.util.Locale.US, workshopText('script.3a1b3d64583e', '   Gerçek etiketlerdeki payı              : %%%.1f\n'), dominantTruthPercent)

    b << workshopText('script.feb4c538b780', '\n5) TARAMA (sezgisel)\n')
    b << '────────────────────\n'
    if (k < 2) {
        b << workshopText('script.4abf3db14641', '   Tarama uygulanmadı: gerçek etiketlerde tek sınıf var.\n')
        b << workshopText('script.a3abc5179ff6', '     Dengeli doğruluk, makro-F1 ve MCC bu durumda sınıflar arasındaki ayrımı ölçemez.\n')
    } else {
        if (m.collapsedToSingleClass) {
            b << String.format(java.util.Locale.US, workshopText('script.b0b32fb9e4b5', '   ⚠ TEK SINIFA ÇÖKME: tahminlerin %%%.1f kadarı "%s" sınıfında ve dengeli doğruluk\n     rastgele taban çizgisinin (1/K) en çok %.2f üstünde.\n'), dominantPercent, m.dominantPredictedClass, margin)
            b << workshopText('script.0221c19104fd', '     Bu durumda doğruluk, o sınıfın gerçek etiketlerdeki payına yaklaşır; sınıfların\n     birbirinden ayrıldığını göstermez.\n')
        } else if (m.nearChance) {
            b << String.format(java.util.Locale.US, workshopText('script.92f3a54159ca', '   ⚠ ŞANS DÜZEYİ: dengeli doğruluk rastgele taban çizgisinin (1/K) en çok %.2f üstünde.\n'), margin)
            b << String.format(java.util.Locale.US, workshopText('script.e26ba33d0669', '     Tahminler tek sınıfta toplanmamış: en çok tahmin edilen sınıfın payı %%%.1f.\n'), dominantPercent)
        } else {
            b << workshopText('script.e785f69bcc47', '   Tarama işareti yok: aşağıdaki iki örüntü de görülmedi.\n')
            b << workshopText('script.0597b296196b', '     Bu, sınıflandırıcının yeterli olduğu anlamına gelmez; yalnızca bu iki örüntünün görülmediğini bildirir.\n')
        }
        b << String.format(java.util.Locale.US, workshopText('script.7c4a354dfcbc', '\n   Tarama kuralı: dengeli doğruluk − 1/K ≤ %.2f ise "şans düzeyi"; buna ek olarak tahminlerin\n   en az %%%.0f kadarı tek sınıftaysa "tek sınıfa çökme".\n'), margin, sharePercent)
        b << workshopText('script.04b1b919e62d', '   Eşikler sezgiseldir; bir kılavuzdan ya da yayından alınmamıştır.\n')
    }

    b << workshopText('script.2681b49779cf', '\nÖLÇÜTLER\n')
    b << '────────\n'
    b << workshopText('script.fba8f8d5187f', '   • Dengeli doğruluk: sınıf duyarlılıklarının ortalaması (Brodersen 2010).\n')
    b << workshopText('script.90223deaeb69', '   • Makro-F1: sınıf F1 değerlerinin ağırlıksız ortalaması.\n')
    b << workshopText('script.52e7791c9c1b', '   • MCC: çok sınıflı Matthews korelasyon katsayısı (Gorodkin 2004); −1 ile +1 arasındadır,\n     0 tahmin ile gerçek arasında ilişki olmadığını gösterir.\n')
    b << workshopText('script.caf566161b08', '   • Ortalamalar gerçek etiketlerdeki K sınıf üzerinden alınır.\n')
    b << workshopText('script.3586325b688a', '   • Doğruluk ile dengeli doğruluk arasındaki fark: Kang ve ark. 2026, arXiv:2612.08448 (ön baskı).\n')
    b << workshopText('script.88cf667cefe9', '\nBu bir ÖLÇÜM raporudur: nesne oluşturmaz, değiştirmez ve kaydetmez; dosya yazmaz.\n')
    b << workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
    return b.toString()
}

def TITLE = workshopText('script.d017a77c26a6', 'Sınıflandırıcı başarım ölçütleri')
def fail = { String message ->
    if (isHeadless) println message
    else Dialogs.showErrorMessage(TITLE, message)
}
def separatorName = { String s ->
    if (s == '\t') return workshopText('script.1bf688ca8f70', 'sekme')
    if (s == ';') return workshopText('script.594c9465ab30', 'noktalı virgül')
    return workshopText('script.51f7c5e383ef', 'virgül')
}
def manifestProblem = { Map parsed, String truthColumn, String predictedColumn ->
    if (parsed.error == 'empty') return workshopText('script.36c8cd08c676', 'Dosya boş.')
    if (parsed.error == 'quote') return String.format(java.util.Locale.US, workshopText('script.c970c4ed1de5', 'Dosyanın %d. satırında açılan çift tırnak kapatılmamış. Dosya okunmadı.'), parsed.errorLine)
    if (parsed.error == 'columns') return String.format(java.util.Locale.US, workshopText('script.6636dece9b16', 'Sütun bulunamadı. Aranan: gerçek = "%s", tahmin = "%s".\nDosyadaki sütunlar (ayırıcı: %s): %s'), truthColumn, predictedColumn, separatorName(parsed.separator as String), parsed.headers.join(' | '))
    return null
}

// ── Arayüzsüz kip: argümanlar hiçbir şey okunmadan önce denetlenir ──
def KNOWN = ['dosya', 'gercek', 'tahmin', 'anahtar']
def am = [:]
if (isHeadless) {
    def scriptArgs = []
    try { if (binding.hasVariable('args')) { def a = binding.getVariable('args'); if (a != null) scriptArgs = (a as List) } } catch (Throwable ignore) {}
    def stray = []
    scriptArgs.each { a ->
        def sa = a?.toString() ?: ''
        int ia = sa.indexOf('=')
        if (ia > 0) am[sa.substring(0, ia).trim().toLowerCase(java.util.Locale.ROOT)] = sa.substring(ia + 1).trim()
        else if (!sa.trim().isEmpty()) stray << sa
    }
    def bad = am.keySet().findAll { !KNOWN.contains(it) }
    if (!bad.isEmpty()) { println String.format(java.util.Locale.US, workshopText('script.4525116c1c0e', 'HATA: bilinmeyen anahtar: %s.'), bad.join(', ')); return }
    if (!stray.isEmpty()) { println String.format(java.util.Locale.US, workshopText('script.0c45a5159e68', 'HATA: anahtar=değer biçiminde olmayan argüman: %s.'), stray.join(', ')); return }
    def blank = am.findAll { key, value -> value.isEmpty() }.keySet()
    if (!blank.isEmpty()) { println String.format(java.util.Locale.US, workshopText('script.3d214f8b2713', 'HATA: geçersiz değer: %s.'), blank.collect { it + '=' }.join(', ')); return }
    if (am.dosya != null && am.anahtar != null) { println workshopText('script.e0e0c5263c8b', 'HATA: dosya ve anahtar birlikte verilemez; anahtar yalnızca tespit kipinde geçerlidir.'); return }
    if (am.dosya == null && (am.gercek != null || am.tahmin != null)) { println workshopText('script.f3c1e2c1c414', 'HATA: gercek ve tahmin yalnızca dosya ile birlikte geçerlidir.'); return }
}

def imageData = QP.getCurrentImageData()
def dets = imageData == null ? [] : (imageData.getHierarchy().getDetectionObjects() as List)

// ── Kaynak seçimi ───────────────────────────────────────────────────
String mode = 'dosya'
String filePath = null
String metadataKey = null
String truthColumn = 'truth'
String predictedColumn = 'predicted'
if (isHeadless) {
    mode = am.dosya != null ? 'dosya' : 'tespit'
    filePath = am.dosya
    if (am.gercek != null) truthColumn = am.gercek
    if (am.tahmin != null) predictedColumn = am.tahmin
    metadataKey = am.anahtar
    if (mode == 'tespit' && imageData == null) { println workshopText('script.c412658f089b', 'HATA: açık görüntü yok. Etiket dosyası için --args "dosya=<csv/tsv yolu>" verin ya da betiği -i <görüntü> ile çalıştırın.'); return }
    if (mode == 'dosya' && truthColumn == predictedColumn) { println workshopText('script.1630e76bfb59', 'HATA: gercek ve tahmin aynı sütun olamaz.'); return }
} else if (dets.any { it.getPathClass() != null }) {
    String optDetections = workshopText('script.4558b1559f77', 'Açık görüntüdeki sınıflı tespitler')
    String optFile = workshopText('script.3f2d88c22341', 'CSV/TSV dosyası (gerçek ve tahmin sütunları)')
    def choice = Dialogs.showChoiceDialog(TITLE, workshopText('script.f510d256a545', 'Etiketler nereden okunsun?'), [optDetections, optFile], optDetections)
    if (choice == null) return
    mode = (choice == optFile) ? 'dosya' : 'tespit'
}

List sourceLines = []
List truth = []
List predicted = []

if (mode == 'dosya') {
    if (!isHeadless) {
        def chosen = FileChoosers.promptForFile(workshopText('script.aa53860bcbcc', 'Etiket dosyasını seçin (CSV/TSV: gerçek ve tahmin sütunları)'),
            FileChoosers.createExtensionFilter(workshopText('script.4fb1c0a42c8d', 'Etiket tablosu (*.csv, *.tsv, *.txt)'), '*.csv', '*.tsv', '*.txt'))
        if (chosen == null) return
        filePath = chosen.getAbsolutePath()
    }
    def manifestFile = new File(filePath)
    if (!manifestFile.isFile()) { fail(String.format(java.util.Locale.US, workshopText('script.252f785739e3', 'Dosya bulunamadı: %s'), filePath)); return }
    long sizeMb = manifestFile.length().intdiv(1024L * 1024L)
    if (sizeMb >= MAX_FILE_MB) { fail(String.format(java.util.Locale.US, workshopText('script.f89a9f7a2df8', 'Dosya çok büyük (%,d MB; sınır %d MB). Yalnızca gerçek ve tahmin sütunlarını içeren daha küçük bir tablo verin.'), sizeMb, MAX_FILE_MB)); return }
    def decoded = decodeManifest(manifestFile.bytes)
    String manifestText = decoded.text
    if (!isHeadless) {
        def probe = parseManifest(manifestText, null, null)
        if (probe.error != 'columns') { fail(manifestProblem(probe, '', '') ?: workshopText('script.27c734778cff', 'Dosya okunamadı.')); return }
        def headers = new ArrayList(new LinkedHashSet(probe.headers.findAll { !it.isEmpty() }))
        if (headers.size() < 2) { fail(String.format(java.util.Locale.US, workshopText('script.e65f15c1ff19', 'Dosyada en az iki adlandırılmış sütun olmalı.\nAlgılanan ayırıcı: %s\nBaşlık satırı: %s'), separatorName(probe.separator as String), probe.headers.join(' | '))); return }
        def preferred = { List wanted -> headers.find { h -> wanted.contains(h.toLowerCase(java.util.Locale.ROOT)) } }
        def truthDefault = preferred(['truth', 'gercek', 'gerçek']) ?: headers[0]
        def truthPick = Dialogs.showChoiceDialog(TITLE, workshopText('script.f4bf40ae63f1', 'GERÇEK (referans) etiket sütunu:'), headers, truthDefault)
        if (truthPick == null) return
        truthColumn = truthPick
        def others = headers.findAll { it != truthColumn }
        def predictedDefault = preferred(['predicted', 'prediction', 'tahmin'])
        if (predictedDefault == null || predictedDefault == truthColumn) predictedDefault = others[0]
        def predictedPick = Dialogs.showChoiceDialog(TITLE, workshopText('script.0bc55cdfde5b', 'TAHMİN (sınıflandırıcı çıktısı) sütunu:'), others, predictedDefault)
        if (predictedPick == null) return
        predictedColumn = predictedPick
    }
    def parsed = parseManifest(manifestText, truthColumn, predictedColumn)
    def problem = manifestProblem(parsed, truthColumn, predictedColumn)
    if (problem != null) { fail(problem); return }
    truth = parsed.truth
    predicted = parsed.predicted
    sourceLines << String.format(java.util.Locale.US, workshopText('script.6303b9dc4348', 'Kaynak: dosya — %s'), manifestFile.getAbsolutePath())
    sourceLines << String.format(java.util.Locale.US, workshopText('script.a72117adc243', 'Sütunlar: gerçek = "%s" · tahmin = "%s" · ayırıcı: %s · kodlama: %s'), truthColumn, predictedColumn, separatorName(parsed.separator as String), decoded.charset)
    sourceLines << String.format(java.util.Locale.US, workshopText('script.c226feab5f7e', 'Veri satırı: %,d · kullanılan: %,d · boş ya da NA olduğu için atlanan: %,d · eksik sütunlu olduğu için atlanan: %,d'), parsed.rows, truth.size(), parsed.skippedMissing, parsed.skippedShort)
    if (decoded.charset != 'UTF-8' && !decoded.charset.startsWith('UTF-16')) sourceLines << workshopText('script.2edd55f72281', 'Not: dosya geçerli UTF-8 değil; yukarıdaki kodlamayla okundu. Sınıf adları bozuk görünüyorsa dosyayı "CSV UTF-8" olarak kaydedin.')
} else {
    if (!isHeadless) {
        def metadataKeys = new TreeSet<String>()
        for (def detection : dets) { if (detection.hasMetadata()) metadataKeys.addAll(detection.getMetadata().keySet()) }
        if (!metadataKeys.isEmpty()) {
            String optAnnotation = workshopText('script.e55f2037f030', 'İçinde bulunduğu en yakın sınıflı anotasyonun sınıfı')
            def keyByLabel = new LinkedHashMap()
            metadataKeys.each { key -> keyByLabel[String.format(java.util.Locale.US, workshopText('script.1c8a92e67fc5', 'Tespit metadata anahtarı: %s'), key)] = key }
            def truthSource = Dialogs.showChoiceDialog(TITLE, workshopText('script.954c72a6b8db', 'GERÇEK (referans) etiket nereden alınsın?'), [optAnnotation] + (keyByLabel.keySet() as List), optAnnotation)
            if (truthSource == null) return
            metadataKey = keyByLabel[truthSource]
        }
    }
    def labels = detectionLabels(dets, metadataKey)
    truth = labels.truth
    predicted = labels.predicted
    sourceLines << String.format(java.util.Locale.US, workshopText('script.8f055abc8115', 'Kaynak: açık görüntüdeki tespitler — %s'), imageData.getServer().getMetadata().getName())
    if (metadataKey == null) sourceLines << workshopText('script.c53cada5fde5', 'Tahmin: tespitin sınıfı · Gerçek: içinde bulunduğu en yakın sınıflı anotasyonun sınıfı')
    else sourceLines << String.format(java.util.Locale.US, workshopText('script.74315066ae08', 'Tahmin: tespitin sınıfı · Gerçek: tespit metadata anahtarı "%s"'), metadataKey)
    sourceLines << String.format(java.util.Locale.US, workshopText('script.0460367be3a0', 'Tespit: %,d · kullanılan: %,d · sınıfsız olduğu için atlanan: %,d · gerçek etiketi bulunamadığı için atlanan: %,d'), dets.size(), truth.size(), labels.skippedNoPrediction, labels.skippedNoTruth)
}

// ── Hesap ve rapor ──────────────────────────────────────────────────
if (truth.isEmpty()) {
    fail(workshopText('script.13197cb745fb', 'Kullanılabilir kayıt yok: gerçek ve tahmin etiketi birlikte bulunan hiçbir kayıt okunamadı.') + '\n\n' + sourceLines.join('\n'))
    return
}
def distinctLabels = new HashSet(truth)
distinctLabels.addAll(predicted)
if (distinctLabels.size() > MAX_CLASSES) {
    fail(String.format(java.util.Locale.US, workshopText('script.31cacfcef126', '%,d farklı etiket bulundu (sınır %d). Seçilen kaynak sınıf etiketi yerine kimlik, sayı ya da serbest metin içeriyor olabilir.'), distinctLabels.size(), MAX_CLASSES) + '\n\n' + sourceLines.join('\n'))
    return
}
def metrics = classifierMetrics(truth, predicted)
showResultWindow(TITLE, formatReport(metrics, sourceLines))
if (!isHeadless) println workshopText('script.9ceb36e42161', '✓ Sınıflandırıcı başarım ölçütleri hesaplandı (salt okunur).')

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
