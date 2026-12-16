/**
 * Yardımcı - TMA analiz sihirbazı (ızgara · harita · DAB alanı · dışa aktarım)
 * ---------------------------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir; 0.7.0 ile de denendi).
 *
 * Tek pencerede dört adım:
 *   1. Izgara   — düzenli dizilerde QuPath'in TMA dearrayer'ı; düzensiz dizilerde her korun
 *                 beklenen yuvasına konan noktalardan (Points aracı) kor ızgarası. Boş yuvalar
 *                 için ayrı "TMA missing" adlı bir nokta anotasyonu kullanılır.
 *   2. Harita   — kor adı → olgu kimliği (Case ID) eşlemesini bir CSV/TSV dosyasından okur.
 *   3. DAB alanı — her kor için doku alanı, DAB-pozitif alan, DAB-pozitif % ve ortalama DAB OD.
 *                 İsteğe bağlı kenar halkası ve negatif kontrol korlarından eşik ÖNERİSİ.
 *   4. Dışa aktar — kor başına ve olgu başına TSV + parametre JSON, her seferinde yeni klasör.
 *
 * NE ÖLÇER (ve ne ÖLÇMEZ):
 *   • Alan ve optik yoğunluk ölçer. Eşikler kullanıcının ayarladığı ÖLÇÜM parametreleridir;
 *     klinik eşik, skor veya yorum DEĞİLDİR.
 *
 * ÖNCEKİ SONUÇLAR SORULMADAN SİLİNMEZ (ev kuralı):
 *   • Izgara varsa: koru (varsayılan) / değiştir (ikinci onay) / iptal.
 *   • Korlarda olgu kimliği varsa: yalnız boş olanları doldur (varsayılan) / üzerine yaz / iptal.
 *   • Korlarda bu sihirbazın ölçümleri varsa: yeni set olarak ekle "… (2)" (varsayılan) /
 *     değiştir (ikinci onay) / iptal.
 *
 * Başsız kip (QuPath console):
 *   -a adim=izgara,harita,olcum,aktar  (sırayla çalışır)
 *   -a yontem=dearray|nokta  -a cap=<mm>  -a satir=A-D  -a sutun=1-7  -a sira=satir|sutun
 *   Nokta yönteminde -a satir ve -a sutun zorunlu; boş yuvaları "TMA missing" ile işaretleyin.
 *   -a yogunluk=5  -a olcek=105  -a izgara=koru|degistir
 *   -a harita=<dosya>  -a olgu=bos|ustune
 *   -a cozunurluk=2.0  -a doku=0.10  -a dab=0.20  -a kenar=0  -a mevcut=ekle|degistir
 *   -a kontrol=A-1;B-2  -a hata=1.0  -a esik=oner  -a kopyalar=enyeni|hepsi
 *   Bilinmeyen anahtar ya da değer: hiçbir şey yazılmaz (fail closed).
 *
 * YÖNTEM REFERANSLARI:
 *   • Bankhead P et al. (2017), Sci Rep 7:16878 — QuPath, TMA dearraying. doi:10.1038/s41598-017-17204-5
 *   • Ruifrok AC, Johnston DA (2001), Anal Quant Cytol Histol 23(4):291–299 — renk ayrıştırma.
 *   • Schweiggert J, Schweiggert F (2026), DABquantifier v1.5 — kontrol dokusundan eşik ve kenar
 *     dışlama fikri (kod KOPYALANMADI; GPL-3.0-or-later). doi:10.5281/zenodo.24697114
 *
 * ⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.
 */

import qupath.fx.dialogs.FileChoosers
import qupath.lib.color.ColorTransformer
import qupath.lib.objects.PathObjectTools
import qupath.lib.objects.PathObjects
import qupath.lib.objects.TMACoreObject
import qupath.lib.objects.hierarchy.DefaultTMAGrid
import qupath.lib.regions.RegionRequest
import qupath.lib.roi.GeometryTools
import qupath.lib.scripting.QP

import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

def isHeadless = qupath.lib.gui.QuPathGUI.getInstance() == null

// ── Sabitler ────────────────────────────────────────────────────────
def MEAS_TISSUE = 'TMA: doku alanı mm²'
def MEAS_POS    = 'TMA: DAB+ alan mm²'
def MEAS_PCT    = 'TMA: DAB+ alan %'
def MEAS_MEAN   = 'TMA: ortalama DAB OD (doku)'
def MEAS_TDAB   = 'TMA: DAB eşiği (OD)'
def MEAS_TTIS   = 'TMA: doku eşiği (OD toplamı)'
def MEAS_EDGE   = 'TMA: kenar halkası µm'
def MEAS_RES    = 'TMA: çözünürlük µm/piksel'
def MEAS_BASES  = [MEAS_TISSUE, MEAS_POS, MEAS_PCT, MEAS_MEAN, MEAS_TDAB, MEAS_TTIS, MEAS_EDGE, MEAS_RES]
def HIST_BIN = 0.002d      // DAB OD histogram aralığı
def HIST_N   = 1500        // 0 … 3.0 OD
def NO_CASE  = '(olgu yok)'

// ── Saf yardımcılar (testler bu kapanışları kopyalar) ────────────────
// Ölçüm seti: temel ad ya da "temel ad (N)" (N ≥ 2). Önek eşleşmesi YOK.
def measSetIndex = { String name, String base ->
    if (name == null) return -1
    if (name == base) return 1
    if (!(name.startsWith(base + ' (') && name.endsWith(')'))) return -1
    String mid = name.substring(base.length() + 2, name.length() - 1)
    if (!mid.isInteger()) return -1
    int n = mid as int
    return n >= 2 ? n : -1
}
def measName = { String base, int set -> set <= 1 ? base : base + ' (' + set + ')' }
// Bu korlarda hangi ölçüm setleri var? (DAB+ alan % adıyla belirlenir)
def existingSets = { List cores ->
    def sets = new TreeSet()
    cores.each { c -> c.getMeasurementList().getNames().each { n -> int i = measSetIndex(n, MEAS_PCT); if (i > 0) sets << i } }
    return sets
}
// Expected labels come from the physical layout. Never infer missing slots from spacing.
def gridFromPoints = { List pts, double dPx, List rowLabels, List colLabels, boolean rowFirst ->
    if (pts.isEmpty()) return [error: 'empty']
    if (!Double.isFinite(dPx) || dPx <= 0d ||
            pts.any { !Double.isFinite((double) it[0]) || !Double.isFinite((double) it[1]) })
        return [error: 'coordinates']
    def dups = []
    for (int i = 0; i < pts.size(); i++) for (int j = i + 1; j < pts.size(); j++) {
        if (Math.hypot((double) pts[i][0] - (double) pts[j][0], (double) pts[i][1] - (double) pts[j][1]) < 0.5d * dPx) dups << [pts[i], pts[j]]
    }
    if (!dups.isEmpty()) return [error: 'duplicate', pairs: dups]
    def byY = pts.sort(false) { (double) it[1] }
    def rows = []
    def cur = []
    double sumY = 0d
    byY.each { p ->
        if (!cur.isEmpty() && ((double) p[1] - sumY / cur.size()) > 0.5d * dPx) { rows << cur; cur = []; sumY = 0d }
        cur << p; sumY += (double) p[1]
    }
    if (!cur.isEmpty()) rows << cur
    int width = colLabels.size()
    def counts = rows.collect { it.size() }
    if (rows.size() != rowLabels.size() || counts.any { it != width })
        return [error: 'layout', perRow: counts]
    def sortedRows = rows.collect { r -> r.sort(false) { (double) it[0] } }
    if (sortedRows.any { r -> r.indices.drop(1).any { i -> (double) r[i][0] <= (double) r[i - 1][0] } })
        return [error: 'coordinates']
    def cells = []
    sortedRows.eachWithIndex { r, ri ->
        r.eachWithIndex { p, ci ->
            String name = rowFirst ? rowLabels[ri] + '-' + colLabels[ci] : colLabels[ci] + '-' + rowLabels[ri]
            cells << [name: name, x: (double) p[0], y: (double) p[1], missing: p[2] == true]
        }
    }
    return [cells: cells, width: width, height: rows.size(), perRow: counts]
}
// Yüzdelik: histogramda (100 − e). yüzdeliğin ÜST sınırı → bu eşikte pozitif oran ≤ e.
def percentileUpper = { long[] hist, double pct ->
    long n = 0L
    for (long v : hist) n += v
    if (n == 0L) return Double.NaN
    double target = n * pct / 100.0d
    long cum = 0L
    for (int b = 0; b < hist.length; b++) { cum += hist[b]; if (cum >= target) return (b + 1) * HIST_BIN }
    return hist.length * HIST_BIN
}
// Olgu kimliği eşleşme kararı: hangi korlara yazılacak? mode = 'bos' | 'ustune'
def planCaseIds = { Map coreToCase, Map existing, String mode ->
    def write = [:]
    def conflicts = []
    def fileOnly = []
    coreToCase.each { k, v ->
        if (!existing.containsKey(k)) { fileOnly << k; return }
        String old = existing[k]
        if (old == null || old.trim().isEmpty() || old == v) { if (old != v) write[k] = v }
        else { conflicts << k; if (mode == 'ustune') write[k] = v }
    }
    def gridOnly = existing.keySet().findAll { !coreToCase.containsKey(it) } as List
    return [write: write, conflicts: conflicts, total: coreToCase.size(),
            matched: coreToCase.size() - fileOnly.size(), fileOnly: fileOnly, gridOnly: gridOnly]
}
def mapDifferences = { Map plan ->
    String.format(java.util.Locale.US, workshopText('script.b2e3ef04636b', 'Yalnız dosyada (%d) · %s\nYalnız ızgarada (%d) · %s'),
        plan.fileOnly.size(), plan.fileOnly.join(', ') ?: '-', plan.gridOnly.size(), plan.gridOnly.join(', ') ?: '-')
}
def mapSummary = { Map plan ->
    String.format(java.util.Locale.US, workshopText('script.d3571a96c659', 'Haritada %d satır var. %d kor eşleşti. %d kora yazıldı. Çakışma sayısı %d.'),
        plan.total, plan.matched, plan.write.size(), plan.conflicts.size())
}

// ── Görüntü ve ızgara erişimi ─────────────────────────────────────────
def gridCores = { hierarchy -> hierarchy?.getTMAGrid()?.getTMACoreList() ?: [] }
def gridStatus = { hierarchy ->
    def g = hierarchy?.getTMAGrid()
    if (g == null || g.nCores() == 0) return workshopText('script.f1ac86805e04', 'Izgara yok.')
    int miss = g.getTMACoreList().count { it.isMissing() } as int
    int withCase = g.getTMACoreList().count { (it.getCaseID() ?: '').trim() } as int
    return String.format(java.util.Locale.US, workshopText('script.ceba70c7747b', 'Izgara: %d × %d = %d kor (%d eksik), %d korda olgu kimliği.'), g.getGridWidth(), g.getGridHeight(), g.nCores(), miss, withCase)
}

def pointsOf = { hierarchy ->
    def pts = []
    hierarchy.getAnnotationObjects().findAll { it.getROI() != null && it.getROI().isPoint() }.each { a ->
        boolean missing = (a.getName() ?: '').trim().equalsIgnoreCase('TMA missing')
        a.getROI().getAllPoints().each { p -> pts << [p.getX(), p.getY(), missing] }
    }
    return pts
}

def coresFromCells = { List cells, double dPx, def plane ->
    return cells.collect { c ->
        def core = PathObjects.createTMACoreObject((double) c.x - dPx / 2d, (double) c.y - dPx / 2d, dPx, dPx, (boolean) c.missing, plane)
        core.setName((String) c.name)
        core
    }
}

// QuPath etiket aralıklarını açmadan önce iki ucu da denetle.
def labelsOk = { String spec ->
    if (!spec?.trim()) return false
    def labels = spec.trim().split(/ +/) as List
    if (labels.every { it ==~ /[a-zA-Z0-9]+/ }) return labels.toSet().size() == labels.size()
    if (labels.size() != 1) return false
    if (labels[0] ==~ /[A-Z]-[A-Z]|[a-z]-[a-z]/) return true
    if (!(labels[0] ==~ /[0-9]+-[0-9]+/)) return false
    def ends = labels[0].split('-')
    if (!ends.every { it.isInteger() }) return false
    // Avoid unbounded expansion in PathObjectTools.parseTMALabelString.
    return Math.abs(ends[1].toLong() - ends[0].toLong()) < 10000
}
def gridParamsOk = { int density, int bounds -> density >= 0 && density <= 100 && bounds >= 50 && bounds <= 150 }

// A range is one token with exactly two compatible endpoints. QuPath otherwise
// ignores extra dash tokens and falls back to the first character of invalid endpoints.
def pointLabels = { String spec ->
    String value = spec?.trim()
    if (!value) return []
    if (!value.contains('-')) {
        def list = value.split(/\s+/) as List
        return list.every { it ==~ /[A-Za-z0-9]+/ } && list.toSet().size() == list.size() ? list : []
    }
    boolean numeric = value ==~ /[0-9]{1,10}-[0-9]{1,10}/
    boolean letters = value ==~ /(?:[A-Z]-[A-Z]|[a-z]-[a-z])/
    if (!numeric && !letters) return []
    if (numeric) {
        def ends = value.split('-').collect { it.toLong() }
        // Bound the call before QuPath allocates an array or parses an int.
        if (ends.any { it > Integer.MAX_VALUE } || Math.abs(ends[0] - ends[1]) >= 10000) return []
    }
    def list = PathObjectTools.parseTMALabelString(value) as List
    return list.every { it ==~ /[A-Za-z0-9]+/ } && list.toSet().size() == list.size() ? list : []
}

// Izgara oluşturma — çağıran ÖNCE izgara kararını almış olmalı (koru → buraya gelinmez).
def buildGridFromPoints = { imageData, double diamMm, String rowsLbl, String colsLbl, boolean rowFirst ->
    def rows = pointLabels(rowsLbl)
    def cols = pointLabels(colsLbl)
    if (!rows || !cols)
        return [ok: false, msg: workshopText('script.701cbe8c0a01', 'Geçersiz satır veya sütun etiketi. Tek bir aralık (A-B, 01-03) ya da boşlukla ayrılmış etiketler (01 03 05) kullanın. Hiçbir şey yazılmadı.')]
    def h = imageData.getHierarchy()
    double pxUm = imageData.getServer().getPixelCalibration().getAveragedPixelSizeMicrons()
    double dPx = diamMm * 1000d / pxUm
    def pts = pointsOf(h)
    def res = gridFromPoints(pts, dPx, rows, cols, rowFirst)
    if (res.error == 'coordinates')
        return [ok: false, msg: workshopText('script.701cbe8c0a02', 'Kor çapını ve noktaların konumlarını kontrol edin; sütun sırası belirlenemedi. Hiçbir şey yazılmadı.')]
    if (res.error == 'layout')
        return [ok: false, msg: String.format(java.util.Locale.US, workshopText('script.701cbe8c0a03', 'Beklenen %d satır × %d sütun; bulunan satır başına nokta: %s. Boş yuvalar da dahil her yuvaya bir nokta koyun; boş yuvaların anotasyon adı TMA missing olmalı. Hiçbir şey yazılmadı.'), rows.size(), cols.size(), res.perRow.join(', '))]
    if (res.error == 'empty') return [ok: false, msg: workshopText('script.00bb7ea82fb1', 'Görüntüde nokta yok. Points aracıyla her korun ortasına bir nokta koyun, sonra yeniden deneyin.')]
    if (res.error == 'duplicate') {
        def p = res.pairs[0]
        return [ok: false, msg: String.format(java.util.Locale.US, workshopText('script.5b932356737d', '%d nokta çifti yarım kor çapından yakın (ilk çift: x=%.0f, y=%.0f ve x=%.0f, y=%.0f piksel). Her kora tek nokta koyun ya da kor çapını kontrol edin. Hiçbir şey yazılmadı.'), res.pairs.size(), (double) p[0][0], (double) p[0][1], (double) p[1][0], (double) p[1][1])]
    }
    def cores = coresFromCells(res.cells, dPx, qupath.lib.regions.ImagePlane.getDefaultPlane())
    h.setTMAGrid(DefaultTMAGrid.create(cores, (int) res.width))
    int miss = res.cells.count { it.missing } as int
    return [ok: true, msg: String.format(java.util.Locale.US, workshopText('script.f83ef9f33892', 'Noktalardan ızgara kuruldu: %d nokta → %d satır × %d sütun (%d eksik yer tutucu). Satır başına kor: %s. Etiketleri TMA haritanızla karşılaştırın.'), pts.size(), (int) res.height, (int) res.width, miss, res.perRow.join(', '))]
}


def runDearrayer = { imageData, double diamMm, String rowsLbl, String colsLbl, boolean rowFirst, int density, int bounds ->
    if (!labelsOk(rowsLbl) || !labelsOk(colsLbl)) return [ok: false, msg: workshopText('script.0a878dd573f5', 'Satır ve sütun için bir aralık (A-J veya 1-16) ya da boşlukla ayrılmış benzersiz etiketler girin.')]
    if (!gridParamsOk(density, bounds)) return [ok: false, msg: workshopText('script.ec31dc5ce362', 'Yoğunluk için 0–100, sınır ölçeği için 50–150 arasında bir tam sayı girin.')]
    colsLbl = colsLbl.trim().replaceAll(/ +/, ' ')
    rowsLbl = rowsLbl.trim().replaceAll(/ +/, ' ')
    String json = String.format(java.util.Locale.US, '{"coreDiameterMM":%.3f,"labelsHorizontal":"%s","labelsVertical":"%s","labelOrder":"%s","densityThreshold":%d,"boundsScale":%d}',
        diamMm, colsLbl, rowsLbl, rowFirst ? 'Row first' : 'Column first', density, bounds)
    QP.runPlugin('qupath.imagej.detect.dearray.TMADearrayerPluginIJ', imageData, json)
    def g = imageData.getHierarchy().getTMAGrid()
    int wantW = PathObjectTools.parseTMALabelString(colsLbl).length
    int wantH = PathObjectTools.parseTMALabelString(rowsLbl).length
    if (g == null) return [ok: false, msg: workshopText('script.462119f304ad', 'Dearrayer ızgara üretmedi.')]
    String m = String.format(java.util.Locale.US, workshopText('script.059b3d00e4b4', 'Dearrayer: %d × %d istendi, %d × %d bulundu (%d kor, %d eksik).'), wantW, wantH, g.getGridWidth(), g.getGridHeight(), g.nCores(), g.getTMACoreList().count { it.isMissing() } as int)
    if (g.getGridWidth() < wantW || g.getGridHeight() < wantH)
        m += '\n' + workshopText('script.e4dfe90c6abe', 'Izgara istenenden küçük. Düzensiz ya da birbirine değen korlarda dearrayer bulamayabilir: "Noktalardan" yolunu kullanın.')
    return [ok: true, msg: m]
}

// ── Harita (CSV/TSV) ──────────────────────────────────────────────────
def CORE_COLS = ['core', 'kor', 'core id', 'kor id', 'tma core']
def CASE_COLS = ['case id', 'case', 'olgu', 'olgu id', 'hasta', 'hasta id', 'unique id']
def readMap = { File f ->
    def lines
    try { lines = f.readLines('UTF-8').findAll { it.trim() } }
    catch (IOException ignored) { return [error: workshopText('script.17fcaba0d437', 'Harita dosyası okunamadı. Dosya yolunu ve okuma iznini kontrol edin.')] }
    if (lines.isEmpty()) return [error: workshopText('script.36c8cd08c676', 'Dosya boş.')]
    String head = lines[0].replace('﻿', '')
    String sep = head.contains('\t') ? '\t' : (head.contains(';') ? ';' : ',')
    def cols = head.split(java.util.regex.Pattern.quote(sep), -1).collect { it.trim().replaceAll('^"|"$', '').toLowerCase(java.util.Locale.ROOT) }
    int ic = cols.findIndexOf { CORE_COLS.contains(it) }
    int ik = cols.findIndexOf { CASE_COLS.contains(it) }
    if (ic < 0 || ik < 0) return [error: workshopText('script.869d6378b79b', 'Başlık satırında kor sütunu (core / kor) ve olgu sütunu (Case ID / olgu / hasta) bulunamadı.')]
    def map = new LinkedHashMap()
    def dupRows = []
    for (String ln : lines.drop(1)) {
        def parts = ln.split(java.util.regex.Pattern.quote(sep), -1).collect { it.trim().replaceAll('^"|"$', '') }
        if (parts.size() != cols.size() || !parts[ic] || !parts[ik]) return [error: workshopText('script.b836c82f4aac', 'Haritada her satır için geçerli bir kor adı ve olgu kimliği gerekli. Sütun sayısını ve hücreleri kontrol edin.')]
        String k = parts[ic], v = parts[ik]
        if (map.containsKey(k)) dupRows << k
        map[k] = v
    }
    if (!dupRows.isEmpty()) return [error: String.format(java.util.Locale.US, workshopText('script.cbbc3fd36904', 'Aynı kor birden çok satırda: %s. Hiçbir şey yazılmadı.'), dupRows.unique().join(', '))]
    if (map.isEmpty()) return [error: workshopText('script.b836c82f4aac', 'Haritada her satır için geçerli bir kor adı ve olgu kimliği gerekli. Sütun sayısını ve hücreleri kontrol edin.')]
    return [map: map]
}

// ── Ölçüm ─────────────────────────────────────────────────────────────
def measureCore = { server, stains, TMACoreObject core, double resUm, double thrTis, double thrDab, double edgeUm ->
    double pxUm = server.getPixelCalibration().getAveragedPixelSizeMicrons()
    double ds = Math.max(1.0d, resUm / pxUm)
    def roi = core.getROI()
    def geom = roi.getGeometry()
    if (edgeUm > 0d) geom = geom.buffer(-edgeUm / pxUm)
    def hist = new long[HIST_N]
    if (geom.isEmpty()) return [tissuePx: 0L, posPx: 0L, sumDab: 0d, hist: hist, ds: ds]
    def env = geom.getEnvelopeInternal()
    int x0 = Math.max(0, (int) Math.floor(env.getMinX())), y0 = Math.max(0, (int) Math.floor(env.getMinY()))
    int x1 = Math.min(server.getWidth(), (int) Math.ceil(env.getMaxX())), y1 = Math.min(server.getHeight(), (int) Math.ceil(env.getMaxY()))
    if (x1 <= x0 || y1 <= y0) return [tissuePx: 0L, posPx: 0L, sumDab: 0d, hist: hist, ds: ds]
    def req = RegionRequest.createInstance(server.getPath(), ds, x0, y0, x1 - x0, y1 - y0, roi.getZ(), roi.getT())
    def img = server.readRegion(req)
    int w = img.getWidth(), hh = img.getHeight()
    int[] rgb = img.getRGB(0, 0, w, hh, null, 0, w)
    float[] dab = ColorTransformer.getTransformedPixels(rgb, ColorTransformer.ColorTransformMethod.Stain_2, null, stains)
    float[] ods = ColorTransformer.getTransformedPixels(rgb, ColorTransformer.ColorTransformMethod.Optical_density_sum, null, stains)
    def mask = new java.awt.image.BufferedImage(w, hh, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
    def g2 = mask.createGraphics()
    g2.scale(w / (double) (x1 - x0), hh / (double) (y1 - y0))
    g2.translate(-x0, -y0)
    g2.setColor(java.awt.Color.WHITE)
    g2.fill(GeometryTools.geometryToROI(geom, roi.getImagePlane()).getShape())
    g2.dispose()
    byte[] m = ((java.awt.image.DataBufferByte) mask.getRaster().getDataBuffer()).getData()
    long nT = 0L, nP = 0L
    double sum = 0d
    for (int i = 0; i < m.length; i++) {
        if (m[i] == 0) continue
        if (ods[i] < thrTis) continue
        float v = dab[i]
        nT++; sum += v
        if (v >= thrDab) nP++
        int b = (int) Math.floor(v / HIST_BIN)
        hist[Math.max(0, Math.min(HIST_N - 1, b))]++
    }
    return [tissuePx: nT, posPx: nP, sumDab: sum, hist: hist, ds: ds]
}
def pxAreaMm2 = { server, double ds ->
    double pxUm = server.getPixelCalibration().getAveragedPixelSizeMicrons()
    return Math.pow(pxUm * ds, 2) / 1.0e6d
}

def parseCoreList = { String s -> (s ?: '').split('[,;\\s]+').collect { it.trim() }.findAll { it } }

// Kontrol korlarından eşik önerisi: her kontrolün dokusundaki DAB OD'nin (100 − e). yüzdeliği; en büyüğü.
def invalidControl = { Map byName, List names ->
    def unknown = names.findAll { !byName.containsKey(it) }
    if (!unknown.isEmpty()) return [ok: false, msg: String.format(java.util.Locale.US, workshopText('script.31f873ec7d50', 'Izgarada olmayan kor adı: %s.'), unknown.join(', '))]
    def missing = names.findAll { byName[it].isMissing() }
    if (!missing.isEmpty()) return [ok: false, msg: String.format(java.util.Locale.US, workshopText('script.68f008ffdc64', 'Eksik işaretli kor kontrol olamaz: %s.'), missing.join(', '))]
    return null
}
def suggestFromControls = { imageData, List names, double errPct, double resUm, double thrTis, double edgeUm, double curDab ->
    def h = imageData.getHierarchy()
    def server = imageData.getServer()
    def stains = imageData.getColorDeconvolutionStains()
    def byName = gridCores(h).collectEntries { [(it.getName()): it] }
    def invalid = invalidControl(byName, names)
    if (invalid) return invalid
    def rows = []
    double best = Double.NaN
    names.each { n ->
        def r = measureCore(server, stains, byName[n], resUm, thrTis, curDab, edgeUm)
        double p = percentileUpper((long[]) r.hist, 100.0d - errPct)
        double area = r.tissuePx * pxAreaMm2(server, (double) r.ds)
        double curPct = r.tissuePx > 0 ? 100.0d * r.posPx / r.tissuePx : Double.NaN
        rows << String.format(java.util.Locale.US, workshopText('script.4192a7791fde', '  %s: doku %.2f mm², %%%.1f yüzdelik DAB OD = %.3f; şimdiki eşikte (%.3f) DAB+ %%%.2f'), n, area, 100.0d - errPct, p, curDab, curPct)
        if (Double.isFinite(p) && (Double.isNaN(best) || p > best)) best = p
        if (r.tissuePx == 0L) rows << '    ' + workshopText('script.10031e211acd', '(dokusuz: doku eşiğini düşürün)')
    }
    if (!Double.isFinite(best)) return [ok: false, msg: workshopText('script.466d41f861ba', 'Kontrol korlarında doku bulunamadı.') + '\n' + rows.join('\n')]
    String msg = String.format(java.util.Locale.US, workshopText('script.ed66637417a9', 'Önerilen DAB eşiği: %.3f OD — bu eşikte hiçbir kontrol korunda DAB+ alan %%%.1f\'i aşmaz.'), best, errPct) + '\n' + rows.join('\n') +
        '\n' + workshopText('script.dbe039e4ee0f', 'Bu bir ölçüm parametresi önerisidir; kontrol seçimi ve kabul edilen oran sizin kararınızdır.')
    return [ok: true, value: best, msg: msg]
}

// Ölçüm kararı alındıktan SONRA çağrılır. mode: 'add' | 'replace'
def measureAll = { imageData, double resUm, double thrTis, double thrDab, double edgeUm, String mode, def progress ->
    def h = imageData.getHierarchy()
    def server = imageData.getServer()
    def stains = imageData.getColorDeconvolutionStains()
    def cores = gridCores(h)
    def sets = existingSets(cores)
    int set = 1
    if (mode == 'add' && !sets.isEmpty()) set = ((int) sets.max()) + 1
    if (mode == 'replace') {
        cores.each { c ->
            def ml = c.getMeasurementList()
            def drop = ml.getNames().findAll { n -> MEAS_BASES.any { b -> measSetIndex(n, b) > 0 } }
            if (!drop.isEmpty()) ml.removeAll(drop as String[])
        }
    }
    def todo = cores.findAll { !it.isMissing() }
    int done = 0
    todo.each { c ->
        def r = measureCore(server, stains, c, resUm, thrTis, thrDab, edgeUm)
        double a = pxAreaMm2(server, (double) r.ds)
        def ml = c.getMeasurementList()
        ml.put(measName(MEAS_TISSUE, set), r.tissuePx * a)
        ml.put(measName(MEAS_POS, set), r.posPx * a)
        ml.put(measName(MEAS_PCT, set), r.tissuePx > 0 ? 100.0d * r.posPx / r.tissuePx : Double.NaN)
        ml.put(measName(MEAS_MEAN, set), r.tissuePx > 0 ? r.sumDab / r.tissuePx : Double.NaN)
        ml.put(measName(MEAS_TDAB, set), thrDab)
        ml.put(measName(MEAS_TTIS, set), thrTis)
        ml.put(measName(MEAS_EDGE, set), edgeUm)
        ml.put(measName(MEAS_RES, set), resUm)
        done++
        if (progress != null) progress(done, todo.size())
    }
    h.fireObjectMeasurementsChangedEvent(null, todo)
    String setTxt = set == 1 ? '' : String.format(java.util.Locale.US, workshopText('script.c441fde9263c', ' — yeni set "(%d)"; önceki ölçümler duruyor'), set)
    return [ok: true, set: set, msg: String.format(java.util.Locale.US, workshopText('script.c071e0d53610', '%d kor ölçüldü (%d eksik kor atlandı)%s. Boya vektörleri: %s; çözünürlük %.2f µm/piksel; doku eşiği %.3f; DAB eşiği %.3f; kenar halkası %.0f µm.'),
        done, cores.size() - todo.size(), setTxt, stains?.getName() ?: '?', resUm, thrTis, thrDab, edgeUm)]
}

// ── Dışa aktarım ──────────────────────────────────────────────────────
def fmt = { double v, String pat -> Double.isFinite(v) ? String.format(java.util.Locale.US, pat, v) : '' }
def exportAll = { imageData, List setsToWrite, LocalDateTime now = LocalDateTime.now() ->
    def h = imageData.getHierarchy()
    def cores = gridCores(h)
    def project = QP.getProject()
    String stamp = now.format(DateTimeFormatter.ofPattern('yyyy-MM-dd_HHmmss'))
    def parent = project != null ? project.getPath().getParent().resolve('exports') : new File(System.getProperty('java.io.tmpdir')).toPath()
    String prefix = project != null ? stamp : 'qupath_tma_' + stamp
    Files.createDirectories(parent)
    def outDir
    try { outDir = Files.createDirectory(parent.resolve(prefix)) }
    catch (FileAlreadyExistsException collision) { outDir = Files.createTempDirectory(parent, prefix + '-') }
    String img = imageData.getServer().getMetadata().getName()
    def sb = new StringBuilder('Görüntü\tSet\tKor\tOlgu\tEksik\tDoku mm2\tDAB+ mm2\tDAB+ %\tOrtalama DAB OD\tDAB eşiği\tDoku eşiği\tKenar um\tÇözünürlük um/px\n')
    def perCase = new LinkedHashMap()
    setsToWrite.each { int set ->
        cores.each { c ->
            def ml = c.getMeasurementList()
            double t = ml.get(measName(MEAS_TISSUE, set)), p = ml.get(measName(MEAS_POS, set))
            double pc = ml.get(measName(MEAS_PCT, set)), mn = ml.get(measName(MEAS_MEAN, set))
            String cs = (c.getCaseID() ?: '').trim()
            sb << [img, set, c.getName(), cs, c.isMissing() ? 'evet' : 'hayır', fmt(t, '%.4f'), fmt(p, '%.4f'), fmt(pc, '%.2f'), fmt(mn, '%.4f'),
                   fmt(ml.get(measName(MEAS_TDAB, set)), '%.3f'), fmt(ml.get(measName(MEAS_TTIS, set)), '%.3f'), fmt(ml.get(measName(MEAS_EDGE, set)), '%.0f'), fmt(ml.get(measName(MEAS_RES, set)), '%.2f')].join('\t') << '\n'
            String key = set + '\t' + (cs ?: NO_CASE)
            def agg = perCase.computeIfAbsent(key, { k -> [n: 0, valid: 0, t: 0d, p: 0d, pcts: []] })
            agg.n++
            if (!c.isMissing() && Double.isFinite(t) && t > 0d) { agg.valid++; agg.t += t; agg.p += p; agg.pcts << pc }
        }
    }
    Files.writeString(outDir.resolve('tma_kor_olcum.tsv'), sb.toString(), StandardOpenOption.CREATE_NEW)
    def sc = new StringBuilder('Görüntü\tSet\tOlgu\tKor\tGeçerli kor\tToplam doku mm2\tToplam DAB+ mm2\tBirleşik DAB+ %\tKor DAB+ % ortalaması\tKor DAB+ % en düşük\tKor DAB+ % en yüksek\n')
    perCase.each { k, a ->
        def kk = k.split('\t', 2)
        double pooled = a.t > 0d ? 100.0d * a.p / a.t : Double.NaN
        double mean = a.pcts.isEmpty() ? Double.NaN : (double) a.pcts.sum() / a.pcts.size()
        double lo = a.pcts.isEmpty() ? Double.NaN : (double) a.pcts.min(), hi = a.pcts.isEmpty() ? Double.NaN : (double) a.pcts.max()
        sc << [img, kk[0], kk[1], a.n, a.valid, fmt(a.t, '%.4f'), fmt(a.p, '%.4f'), fmt(pooled, '%.2f'), fmt(mean, '%.2f'), fmt(lo, '%.2f'), fmt(hi, '%.2f')].join('\t') << '\n'
    }
    Files.writeString(outDir.resolve('tma_olgu_ozet.tsv'), sc.toString(), StandardOpenOption.CREATE_NEW)
    def meta = new LinkedHashMap()
    meta.image = img
    meta.sets = setsToWrite.collect { int set ->
        def c = cores.find { !it.isMissing() && Double.isFinite(it.getMeasurementList().get(measName(MEAS_TDAB, set))) }
        def ml = c?.getMeasurementList()
        [set: set, dab_od: ml?.get(measName(MEAS_TDAB, set)), tissue_od_sum: ml?.get(measName(MEAS_TTIS, set)),
         edge_um: ml?.get(measName(MEAS_EDGE, set)), resolution_um_per_px: ml?.get(measName(MEAS_RES, set))]
    }
    meta.stains = imageData.getColorDeconvolutionStains()?.toString()
    meta.qupath = qupath.lib.common.GeneralTools.getVersion()
    meta.note = 'Measurement only; research/education use.'
    Files.writeString(outDir.resolve('tma_parametreler.json'), qupath.lib.io.GsonTools.getInstance(true).toJson(meta), StandardOpenOption.CREATE_NEW)
    return [ok: true, dir: outDir.toFile(), msg: String.format(java.util.Locale.US, workshopText('script.7fdf2bcfb8d2', 'Yazıldı: %s\n  tma_kor_olcum.tsv · tma_olgu_ozet.tsv · tma_parametreler.json (set: %s)'), outDir.toAbsolutePath().toString(), setsToWrite.join(', '))]
}

// ── Ortak ön kontrol ─────────────────────────────────────────────────
def imageData = QP.getCurrentImageData()
def preflight = { def d ->
    if (d == null) return workshopText('script.d7d8563a342b', 'Görüntü açık değil. Önce bir TMA slaytı açın.')
    if (!d.getServer().getPixelCalibration().hasPixelSizeMicrons()) return workshopText('script.ab242ba33546', 'Görüntünün piksel boyutu (µm) yok. Kor çapı ve alanlar mikrometre gerektirir: önce kalibrasyonu ayarlayın (Image sekmesi → Pixel width/height).')
    return null
}
def needHdab = { def d -> String.valueOf(d.getImageType()?.name()).contains('H_DAB') }

// ═════════════════════════ BAŞSIZ KİP ═════════════════════════════════
def parseHeadless = { List scriptArgs ->
    def am = [:]
    for (def arg : scriptArgs) {
        def parts = (arg?.toString() ?: '').split('=', 2)
        String key = parts[0].trim().toLowerCase(java.util.Locale.ROOT)
        if (!key || parts.size() != 2 || !parts[1].trim() || am.containsKey(key))
            return [error: workshopText('script.fe926b9e4d06', 'Her parametreyi yalnız bir kez anahtar=değer biçiminde girin.')]
        am[key] = parts[1].trim()
    }
    def KNOWN = ['adim', 'yontem', 'cap', 'satir', 'sutun', 'sira', 'yogunluk', 'olcek', 'izgara', 'harita', 'olgu', 'cozunurluk', 'doku', 'dab', 'kenar', 'mevcut', 'kontrol', 'hata', 'esik', 'kopyalar']
    def bad = am.keySet().findAll { !KNOWN.contains(it) }
    if (bad) return [error: String.format(java.util.Locale.US, workshopText('script.4525116c1c0e', 'HATA: bilinmeyen anahtar: %s.'), bad.join(', '))]
    // Dosya yollarını, kor adlarını ve etiketleri değiştirmeden yalnız seçenekleri normalleştir.
    def checks = [yontem: ['dearray', 'nokta'], sira: ['satir', 'sutun'], izgara: ['koru', 'degistir'], olgu: ['bos', 'ustune'], mevcut: ['ekle', 'degistir'], esik: ['oner'], kopyalar: ['enyeni', 'hepsi']]
    checks.keySet().each { k -> if (am.containsKey(k)) am[k] = am[k].toLowerCase(java.util.Locale.ROOT) }
    def badEnum = checks.findAll { k, v -> am[k] != null && !v.contains(am[k]) }.keySet()
    if (badEnum) return [error: String.format(java.util.Locale.US, workshopText('script.3d214f8b2713', 'HATA: geçersiz değer: %s.'), badEnum.collect { it + '=' + am[it] }.join(', '))]
    def steps = (am.adim ?: '').split(',', -1).collect { it.trim().toLowerCase(java.util.Locale.ROOT) }
    if (steps.toSet().size() != steps.size() || steps.any { !['izgara', 'harita', 'olcum', 'aktar'].contains(it) })
        return [error: workshopText('script.e8a54392c36b', 'HATA: adim=izgara,harita,olcum,aktar (bir ya da birkaçı) verin.')]
    if (['satir', 'sutun'].any { am[it] != null && !labelsOk(am[it]) }) return [error: workshopText('script.0a878dd573f5', 'Satır ve sütun için bir aralık (A-J veya 1-16) ya da boşlukla ayrılmış benzersiz etiketler girin.')]
    if (steps.contains('harita') && !am.harita) return [error: workshopText('script.7ad6f2f5ef89', 'HATA: -a harita=<dosya> gerekli.')]
    if ((am.esik == 'oner' || am.kontrol != null) && parseCoreList(am.kontrol).isEmpty())
        return [error: workshopText('script.c8a237153392', 'HATA: esik=oner için -a kontrol=A-1;B-2 gerekli.')]
    if (['yogunluk', 'olcek'].any { am[it] != null && !am[it].isInteger() }) return [error: workshopText('script.ec31dc5ce362', 'Yoğunluk için 0–100, sınır ölçeği için 50–150 arasında bir tam sayı girin.')]
    int dens = Integer.parseInt(am.yogunluk ?: '5')
    int bnd = Integer.parseInt(am.olcek ?: '105')
    if (!gridParamsOk(dens, bnd)) return [error: workshopText('script.ec31dc5ce362', 'Yoğunluk için 0–100, sınır ölçeği için 50–150 arasında bir tam sayı girin.')]
    def p = [cap: 1.0d, cozunurluk: 2.0d, doku: 0.10d, dab: 0.20d, kenar: 0d, hata: 1.0d]
    for (String key : p.keySet()) {
        if (am[key] == null) continue
        if (!(am[key] ==~ /[+-]?(?:[0-9]+\.?[0-9]*|\.[0-9]+)(?:[eE][+-]?[0-9]+)?/))
            return [error: workshopText('script.9cb61e28cb00', 'HATA: sayısal parametrelerden biri geçersiz.')]
        p[key] = Double.parseDouble(am[key])
    }
    if (p.values().any { !Double.isFinite(it) || it < 0d } || p.cap <= 0d || p.cozunurluk <= 0d || p.hata >= 100d)
        return [error: workshopText('script.9cb61e28cb00', 'HATA: sayısal parametrelerden biri geçersiz.')]
    return [options: am, steps: steps, density: dens, bounds: bnd, params: p]
}

if (isHeadless) {
    def scriptArgs = binding.hasVariable('args') ? (binding.getVariable('args') ?: []) as List : []
    def log = []
    def stop = { String m ->
        if (!log.isEmpty()) println workshopText('script.105a0463cc9a', 'Bu çalıştırmada tamamlanan adımlar (yazılanlar duruyor):') + '\n' + log.join('\n')
        println m
        println workshopText('script.fd751779c7c0', 'Bu adımda hiçbir şey yazılmadı.')
    }
    def request = parseHeadless(scriptArgs)
    if (request.error) { stop(request.error); return }
    def am = request.options, steps = request.steps, p = request.params
    def pf = preflight(imageData)
    if (pf != null) { stop(pf); return }
    def h = imageData.getHierarchy()
    double cap = p.cap, res = p.cozunurluk, tis = p.doku, dabT = p.dab, edge = p.kenar, err = p.hata
    int dens = request.density, bnd = request.bounds
    if (steps.contains('izgara') && am.cap == null && !(h.getTMAGrid()?.nCores() > 0 && am.izgara == 'koru')) {
        stop(workshopText('script.b1c49e930a4d', 'HATA: izgara adımı için -a cap=<kor çapı mm> gerekli.')); return
    }
    if (steps.contains('olcum') && !needHdab(imageData)) { stop(workshopText('script.b60e238fddac', 'Görüntü tipi Brightfield (H-DAB) değil. DAB ölçümü için Image sekmesinden tipi ve boya vektörlerini ayarlayın.')); return }
    // Harita sonraki bir adımda kullanılacak olsa bile ilk değişiklikten önce dosyayı doğrula.
    def rm = steps.contains('harita') ? readMap(new File(am.harita)) : null
    if (rm?.error) { stop(rm.error); return }
    // Kor adları ancak yeni ızgara oluşturulursa çalışma sırasında belli olur.
    def controls = parseCoreList(am.kontrol)
    if (am.esik == 'oner' && steps.contains('olcum') &&
            (!steps.contains('izgara') || (am.izgara == 'koru' && h.getTMAGrid()?.nCores() > 0))) {
        def invalid = invalidControl(gridCores(h).collectEntries { [(it.getName()): it] }, controls)
        if (invalid) { stop(invalid.msg); return }
    }
    for (String st : steps) {
        if (st == 'izgara') {
            if (h.getTMAGrid() != null && h.getTMAGrid().nCores() > 0) {
                if (am.izgara == null) { stop(workshopText('script.3713562dd5eb', 'Görüntüde zaten bir TMA ızgarası var. Korumak için adimdan izgarayı çıkarın; değiştirmek için -a izgara=degistir verin (kor adları, olgu kimlikleri ve kor ölçümleri kaybolur).')); return }
                if (am.izgara == 'koru') { log << workshopText('script.b42b43fe1c91', 'Izgara korundu.'); continue }
            }
            def r = (am.yontem ?: 'nokta') == 'dearray'
                ? runDearrayer(imageData, cap, am.satir ?: 'A-J', am.sutun ?: '1-16', (am.sira ?: 'satir') == 'satir', dens, bnd)
                : buildGridFromPoints(imageData, cap, am.satir, am.sutun, (am.sira ?: 'satir') == 'satir')
            if (!r.ok) { stop(r.msg); return }
            log << r.msg
        } else if (st == 'harita') {
            def cores = gridCores(h)
            if (cores.isEmpty()) { stop(workshopText('script.0c116f574280', 'Önce ızgara gerekli.')); return }
            def plan = planCaseIds(rm.map, cores.collectEntries { [(it.getName()): it.getCaseID()] }, am.olgu ?: 'bos')
            println mapDifferences(plan)
            if (!plan.conflicts.isEmpty() && am.olgu == null) { stop(String.format(java.util.Locale.US, workshopText('script.d3363525de44', '%d korda farklı bir olgu kimliği zaten var (%s). Yalnız boşları doldurmak için -a olgu=bos, üzerine yazmak için -a olgu=ustune verin.'), plan.conflicts.size(), plan.conflicts.take(5).join(', '))); return }
            cores.each { c -> if (plan.write.containsKey(c.getName())) c.setCaseID(plan.write[c.getName()]) }
            log << mapSummary(plan)
        } else if (st == 'olcum') {
            if (gridCores(h).isEmpty()) { stop(workshopText('script.0c116f574280', 'Önce ızgara gerekli.')); return }
            if (am.esik == 'oner') {
                def s = suggestFromControls(imageData, controls, err, res, tis, edge, dabT)
                if (!s.ok) { stop(s.msg); return }
                log << s.msg
                dabT = (double) s.value
            }
            def sets = existingSets(gridCores(h))
            String mode = 'add'
            if (!sets.isEmpty()) {
                if (am.mevcut == null) { stop(workshopText('script.571557df0671', 'Korlarda bu sihirbazın ölçümleri zaten var. Yeni set eklemek için -a mevcut=ekle, öncekileri değiştirmek için -a mevcut=degistir verin.')); return }
                mode = am.mevcut == 'degistir' ? 'replace' : 'add'
            }
            log << measureAll(imageData, res, tis, dabT, edge, mode, null).msg
        } else if (st == 'aktar') {
            def sets = existingSets(gridCores(h)) as List
            if (sets.isEmpty()) { stop(workshopText('script.5d53d3474ef5', 'Dışa aktarılacak ölçüm yok: önce olcum adımını çalıştırın.')); return }
            if (sets.size() > 1 && am.kopyalar == null) { stop(String.format(java.util.Locale.US, workshopText('script.7878276c5a8b', 'Korlarda %d ölçüm seti var. -a kopyalar=enyeni ya da -a kopyalar=hepsi verin.'), sets.size())); return }
            def which = (am.kopyalar == 'hepsi') ? sets : [sets.max()]
            log << exportAll(imageData, which).msg
        }
    }
    println '=== TMA analiz sihirbazı ===\n' + log.join('\n') + '\n' + workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
    return
}

// ═════════════════════════ GUI: tek pencere ═══════════════════════════
javafx.application.Platform.runLater {
    def stage = new javafx.stage.Stage()
    stage.initModality(javafx.stage.Modality.NONE)
    stage.setTitle(workshopText('script.d68d7b89f832', 'TMA analiz sihirbazı'))
    stage.setAlwaysOnTop(true)
    def busy = new java.util.concurrent.atomic.AtomicBoolean(false)
    def actionButtons = []

    def lbl = { String t ->
        def l = new javafx.scene.control.Label(t)
        l.setWrapText(true); l.setMaxWidth(Double.MAX_VALUE)
        l
    }
    def field = { String v, double w -> def f = new javafx.scene.control.TextField(v); f.setPrefColumnCount((int) w); f }
    def statusLbl = lbl(gridStatus(QP.getCurrentImageData()?.getHierarchy()))
    statusLbl.setStyle('-fx-font-weight: bold;')
    def logArea = new javafx.scene.control.TextArea()
    logArea.setEditable(false); logArea.setWrapText(true); logArea.setPrefRowCount(9)
    logArea.setStyle("-fx-font-family: 'Consolas', 'Menlo', 'Courier New', monospace; -fx-font-size: 12px;")
    def say = { String m -> logArea.appendText((logArea.getText().isEmpty() ? '' : '\n\n') + m) }
    def refresh = { statusLbl.setText(gridStatus(QP.getCurrentImageData()?.getHierarchy())) }
    def setBusy = { boolean b -> busy.set(b); actionButtons.each { it.setDisable(b) } }

    // Satır içi soru paneli: seçenekler + Devam / İptal; yıkıcı seçenek ikinci onay ister.
    def askBox = new javafx.scene.layout.VBox(6)
    askBox.setStyle('-fx-padding: 8; -fx-border-color: #b45309; -fx-border-width: 1; -fx-background-color: derive(-fx-base, 8%);')
    askBox.setVisible(false); askBox.setManaged(false)
    def hideAsk = { askBox.getChildren().clear(); askBox.setVisible(false); askBox.setManaged(false); setBusy(false) }
    def askInline
    askInline = { String question, List options, int destructiveIdx, String confirmText, Closure onPick ->
        setBusy(true)
        askBox.getChildren().clear()
        def tg = new javafx.scene.control.ToggleGroup()
        def radios = options.collect { o -> def rb = new javafx.scene.control.RadioButton((String) o); rb.setToggleGroup(tg); rb.setWrapText(true); rb }
        radios[0].setSelected(true)
        def ok = new javafx.scene.control.Button(workshopText('script.b91950d23ded', 'Devam'))
        def cancel = new javafx.scene.control.Button(workshopText('script.12dfabc4d1d6', 'İptal (hiçbir şey yazılmaz)'))
        ok.setDefaultButton(true)
        cancel.setOnAction({ hideAsk(); say(workshopText('script.75861689230c', 'İptal edildi; hiçbir şey yazılmadı.')) })
        ok.setOnAction({
            int idx = radios.findIndexOf { it.isSelected() }
            if (idx == destructiveIdx) {
                askBox.getChildren().clear()
                def yes = new javafx.scene.control.Button(workshopText('script.484bab2aec2b', 'Evet, değiştir'))
                def no = new javafx.scene.control.Button(workshopText('script.39a8d28c1c6b', 'Vazgeç'))
                no.setDefaultButton(true)
                no.setOnAction({ hideAsk(); say(workshopText('script.75861689230c', 'İptal edildi; hiçbir şey yazılmadı.')) })
                yes.setOnAction({ hideAsk(); onPick(idx) })
                askBox.getChildren().addAll(lbl(confirmText), new javafx.scene.layout.HBox(8, yes, no))
            } else { hideAsk(); onPick(idx) }
        })
        askBox.getChildren().addAll(lbl(question))
        askBox.getChildren().addAll(radios)
        askBox.getChildren().add(new javafx.scene.layout.HBox(8, ok, cancel))
        askBox.setVisible(true); askBox.setManaged(true)
    }
    def background = { Closure work, Closure done ->
        setBusy(true)
        new Thread({
            def r
            try { r = work() } catch (Throwable t) { r = [ok: false, msg: workshopText('script.62a13087164b', 'Hata: ') + (t.getMessage() ?: t.getClass().getSimpleName())] }
            javafx.application.Platform.runLater { try { done(r) } finally { setBusy(false); refresh() } }
        } as Runnable).start()
    }
    def current = { ->
        def d = QP.getCurrentImageData()
        def pf = preflight(d)
        if (pf != null) { say(pf); return null }
        return d
    }

    // ── Sekme 1: Izgara ──
    def tgMethod = new javafx.scene.control.ToggleGroup()
    def rbDearray = new javafx.scene.control.RadioButton(workshopText('script.3e5057488154', 'QuPath TMA dearrayer (düzenli dizi)'))
    def rbPoints = new javafx.scene.control.RadioButton(workshopText('script.b2d4c4021266', 'Noktalardan (boş yuvalar dahil her yuvaya bir nokta)'))
    rbDearray.setToggleGroup(tgMethod); rbPoints.setToggleGroup(tgMethod); rbDearray.setSelected(true)
    def fDiam = field('1.0', 6), fRows = field('A-J', 8), fCols = field('1-16', 8), fDens = field('5', 4), fBounds = field('105', 4)
    def cbOrder = new javafx.scene.control.ComboBox(javafx.collections.FXCollections.observableArrayList(workshopText('script.71b097e6176c', 'Önce satır (A-1)'), workshopText('script.e79b7242229b', 'Önce sütun (1-A)')))
    cbOrder.getSelectionModel().select(0)
    def gGrid = new javafx.scene.layout.GridPane(); gGrid.setHgap(8); gGrid.setVgap(6)
    gGrid.addRow(0, lbl(workshopText('script.c880e776b934', 'Kor çapı (mm)')), fDiam)
    gGrid.addRow(1, lbl(workshopText('script.5d468034e61e', 'Satır etiketleri')), fRows)
    gGrid.addRow(2, lbl(workshopText('script.6ded61a454ba', 'Sütun etiketleri')), fCols)
    gGrid.addRow(3, lbl(workshopText('script.abe01747547a', 'Etiket sırası')), cbOrder)
    gGrid.addRow(4, lbl(workshopText('script.cf4a26aacddd', 'Yoğunluk eşiği (%)')), fDens)
    gGrid.addRow(5, lbl(workshopText('script.faaa91fb2e15', 'Sınır ölçeği (%)')), fBounds)
    def syncMethod = { boolean d -> [fDens, fBounds].each { it.setDisable(!d) } }
    rbDearray.setOnAction({ syncMethod(true) }); rbPoints.setOnAction({ syncMethod(false) })
    def btnGrid = new javafx.scene.control.Button(workshopText('script.c172200d72c9', 'Izgarayı oluştur'))
    actionButtons << btnGrid
    def doGrid = { d, double diam ->
        if (rbDearray.isSelected()) {
            int dens, bnd
            try { dens = Integer.parseInt(fDens.getText().trim()); bnd = Integer.parseInt(fBounds.getText().trim()) } catch (Throwable t) { say(workshopText('script.53813e4beb2b', 'Yoğunluk ve sınır ölçeği tam sayı olmalı.')); return }
            String rows = fRows.getText(), cols = fCols.getText()
            boolean rowFirst = cbOrder.getSelectionModel().getSelectedIndex() == 0
            background({ runDearrayer(d, diam, rows, cols, rowFirst, dens, bnd) }, { r -> say(r.msg) })
        } else {
            String rows = fRows.getText(), cols = fCols.getText()
            boolean rowFirst = cbOrder.getSelectionModel().getSelectedIndex() == 0
            background({ buildGridFromPoints(d, diam, rows, cols, rowFirst) }, { r -> say(r.msg) })
        }
    }
    btnGrid.setOnAction({
        def d = current(); if (d == null) return
        double diam
        try { diam = Double.parseDouble(fDiam.getText().trim().replace(',', '.')) } catch (Throwable t) { diam = Double.NaN }
        if (!Double.isFinite(diam) || diam <= 0d) { say(workshopText('script.852467875ddf', 'Kor çapı pozitif bir sayı olmalı (mm).')); return }
        def g = d.getHierarchy().getTMAGrid()
        if (g != null && g.nCores() > 0) {
            askInline(String.format(java.util.Locale.US, workshopText('script.71d5017c7cb8', 'Bu görüntüde zaten %d korlu bir ızgara var.'), g.nCores()),
                [workshopText('script.9d3f6bfc2296', 'Mevcut ızgarayı koru, hiçbir şey yapma (varsayılan)'), workshopText('script.0b24c7eabc9e', 'Izgarayı değiştir')], 1,
                workshopText('script.b54c193e9f2e', 'Eski kor nesneleri silinir: kor adları, olgu kimlikleri, "eksik" işaretleri ve kor ölçümleri kaybolur. Hücre tespitleri ve anotasyonlar silinmez. Devam edilsin mi?'),
                { int idx -> if (idx == 1) doGrid(d, diam) else say(workshopText('script.b42b43fe1c91', 'Izgara korundu.')) })
        } else doGrid(d, diam)
    })
    def tabGrid = new javafx.scene.layout.VBox(8,
        lbl(workshopText('script.ea5367fb6db0', 'Nokta yönteminde fiziksel haritadaki satır ve sütun etiketlerini girin. Points aracıyla her yuvaya bir nokta koyun. Boş yuvaları, anotasyon adı TMA missing olan ayrı bir nokta anotasyonunda işaretleyin. Izgara boşlukları tahmin etmez; noktalar silinmez.')),
        rbDearray, rbPoints, gGrid, btnGrid,
        lbl(workshopText('script.ef4f04726ee1', 'Kurduktan sonra: kayan korları sürükleyin, boş korları sağ tık → TMA → Set core missing ile işaretleyin, etiketleri TMA haritanızla karşılaştırın.')))
    tabGrid.setStyle('-fx-padding: 10;')

    // ── Sekme 2: Harita ──
    def btnMap = new javafx.scene.control.Button(workshopText('script.0db6d1437b3e', 'Harita dosyası seç ve içe aktar…'))
    actionButtons << btnMap
    def applyMap = { d, Map plan ->
        gridCores(d.getHierarchy()).each { c -> if (plan.write.containsKey(c.getName())) c.setCaseID(plan.write[c.getName()]) }
        d.getHierarchy().fireHierarchyChangedEvent(this)
        say(mapSummary(plan))
        refresh()
    }
    btnMap.setOnAction({
        def d = current(); if (d == null) return
        def cores = gridCores(d.getHierarchy())
        if (cores.isEmpty()) { say(workshopText('script.0c116f574280', 'Önce ızgara gerekli.')); return }
        File f = FileChoosers.promptForFile(stage, workshopText('script.135c9e7887e2', 'TMA haritası (CSV/TSV)'), FileChoosers.createExtensionFilter(workshopText('script.63393830d702', 'Tablo'), '*.csv', '*.tsv', '*.txt'))
        if (f == null) return
        def rm = readMap(f)
        if (rm.error) { say(rm.error); return }
        def existing = cores.collectEntries { [(it.getName()): it.getCaseID()] }
        def planEmpty = planCaseIds(rm.map, existing, 'bos')
        say(mapDifferences(planEmpty))
        if (planEmpty.conflicts.isEmpty()) { applyMap(d, planEmpty); return }
        askInline(String.format(java.util.Locale.US, workshopText('script.317dc77b71c5', '%d korda dosyadakinden farklı bir olgu kimliği zaten var (ilkleri: %s).'), planEmpty.conflicts.size(), planEmpty.conflicts.take(5).join(', ')),
            [workshopText('script.2b1689f77323', 'Yalnız boş olanları doldur (varsayılan)'), workshopText('script.983952c4424b', 'Üzerine yaz')], 1,
            String.format(java.util.Locale.US, workshopText('script.a3af6232ac44', '%d korun olgu kimliği dosyadaki değerle değiştirilecek. Devam edilsin mi?'), planEmpty.conflicts.size()),
            { int idx -> applyMap(d, idx == 1 ? planCaseIds(rm.map, existing, 'ustune') : planEmpty) })
    })
    def tabMap = new javafx.scene.layout.VBox(8,
        lbl(workshopText('script.752e74260e83', 'Virgül, noktalı virgül ya da sekmeyle ayrılmış bir tablo seçin. Başlıkta bir kor sütunu (core / kor) ve bir olgu sütunu (Case ID / olgu / hasta) olmalı; kor adları ızgaradaki adlarla birebir aynı olmalı (ör. A-1). Aynı olgunun birden çok koru olabilir.')),
        btnMap)
    tabMap.setStyle('-fx-padding: 10;')

    // ── Sekme 3: DAB alanı ──
    def fRes = field('2.0', 6), fTis = field('0.10', 6), fDab = field('0.20', 6), fEdge = field('0', 6)
    def fCtrl = field('', 18), fErr = field('1.0', 6)
    def gM = new javafx.scene.layout.GridPane(); gM.setHgap(8); gM.setVgap(6)
    gM.addRow(0, lbl(workshopText('script.64b6ad424f04', 'Çözünürlük (µm/piksel)')), fRes)
    gM.addRow(1, lbl(workshopText('script.0d59c4ec8934', 'Doku eşiği (OD toplamı)')), fTis)
    gM.addRow(2, lbl(workshopText('script.df63cef8a626', 'DAB eşiği (DAB OD)')), fDab)
    gM.addRow(3, lbl(workshopText('script.ad5740cdce57', 'Kenar halkası (µm, 0 = yok)')), fEdge)
    gM.addRow(4, lbl(workshopText('script.645170555205', 'Negatif kontrol korları')), fCtrl)
    gM.addRow(5, lbl(workshopText('script.3fbc89c7a9e8', 'Kabul edilen DAB+ alan (%)')), fErr)
    def btnSuggest = new javafx.scene.control.Button(workshopText('script.8506a7c73f12', 'Kontrollerden eşik öner'))
    def btnUse = new javafx.scene.control.Button(workshopText('script.eb0b8a6359e7', 'Önerilen eşiği kullan'))
    btnUse.setDisable(true)
    def suggested = new java.util.concurrent.atomic.AtomicReference(null)
    def btnMeasure = new javafx.scene.control.Button(workshopText('script.a632838df633', 'Korları ölç'))
    actionButtons.addAll([btnSuggest, btnMeasure])
    def readParams = { ->
        try {
            def p = [res: Double.parseDouble(fRes.getText().trim().replace(',', '.')), tis: Double.parseDouble(fTis.getText().trim().replace(',', '.')),
                     dab: Double.parseDouble(fDab.getText().trim().replace(',', '.')), edge: Double.parseDouble(fEdge.getText().trim().replace(',', '.')),
                     err: Double.parseDouble(fErr.getText().trim().replace(',', '.'))]
            if (p.values().any { !Double.isFinite(it) || it < 0d } || p.res <= 0d || p.err >= 100d) return null
            return p
        } catch (Throwable t) { return null }
    }
    def measReady = { ->
        def d = current(); if (d == null) return null
        if (gridCores(d.getHierarchy()).isEmpty()) { say(workshopText('script.0c116f574280', 'Önce ızgara gerekli.')); return null }
        if (!needHdab(d)) { say(workshopText('script.b60e238fddac', 'Görüntü tipi Brightfield (H-DAB) değil. DAB ölçümü için Image sekmesinden tipi ve boya vektörlerini ayarlayın.')); return null }
        return d
    }
    btnSuggest.setOnAction({
        def d = measReady(); if (d == null) return
        def p = readParams(); if (p == null) { say(workshopText('script.356a3236b12b', 'Parametrelerden biri sayı değil ya da aralık dışında.')); return }
        def names = parseCoreList(fCtrl.getText())
        if (names.isEmpty()) { say(workshopText('script.cb75d56e4595', 'Kontrol kor adlarını yazın (ör. A-1, B-3).')); return }
        background({ suggestFromControls(d, names, (double) p.err, (double) p.res, (double) p.tis, (double) p.edge, (double) p.dab) }, { r ->
            say(r.msg)
            if (r.ok) { suggested.set(r.value); btnUse.setDisable(false) }
        })
    })
    btnUse.setOnAction({ def v = suggested.get(); if (v != null) { fDab.setText(String.format(java.util.Locale.US, '%.3f', (double) v)); say(workshopText('script.ae871c2eda56', 'DAB eşiği alanına önerilen değer yazıldı. Ölçüm için "Korları ölç".')) } })
    btnMeasure.setOnAction({
        def d = measReady(); if (d == null) return
        def p = readParams(); if (p == null) { say(workshopText('script.356a3236b12b', 'Parametrelerden biri sayı değil ya da aralık dışında.')); return }
        def go = { String mode ->
            say(workshopText('script.486f28996d55', 'Ölçülüyor…'))
            background({ measureAll(d, (double) p.res, (double) p.tis, (double) p.dab, (double) p.edge, mode, null) }, { r -> say(r.msg) })
        }
        def sets = existingSets(gridCores(d.getHierarchy()))
        if (sets.isEmpty()) { go('add'); return }
        askInline(String.format(java.util.Locale.US, workshopText('script.c99b6e390c28', 'Korlarda bu sihirbazın %d ölçüm seti zaten var.'), sets.size()),
            [workshopText('script.03035c16202a', 'Yeni set olarak ekle, öncekiler kalsın (varsayılan)'), workshopText('script.24ec021373bf', 'Öncekileri değiştir')], 1,
            workshopText('script.612c5443a074', 'Bu sihirbazın korlara yazdığı tüm "TMA: …" ölçümleri silinip yeniden yazılacak. Başka ölçümlere dokunulmaz. Devam edilsin mi?'),
            { int idx -> go(idx == 1 ? 'replace' : 'add') })
    })
    def tabMeas = new javafx.scene.layout.VBox(8,
        lbl(workshopText('script.276979a43e83', 'Her korda doku pikselleri (OD toplamı ≥ doku eşiği) içinde DAB OD ≥ DAB eşiği olan alanın oranı ölçülür. Görüntünün mevcut boya vektörleri kullanılır; önce Boya vektörleri sihirbazıyla kontrol edin. Eşikler ölçüm parametresidir, klinik eşik değildir. Kenar halkası, kor kenarındaki kesim/boyama artefaktını dışarıda bırakmak içindir.')),
        gM, new javafx.scene.layout.HBox(8, btnSuggest, btnUse),
        lbl(workshopText('script.b2845a1338db', 'Eşik önerisi: her kontrol korunda doku içindeki DAB OD dağılımının (100 − kabul edilen %) yüzdeliği alınır; en büyüğü önerilir. Öneri yalnız "Önerilen eşiği kullan" ile alana yazılır.')),
        btnMeasure)
    tabMeas.setStyle('-fx-padding: 10;')

    // ── Sekme 4: Dışa aktar ──
    def btnExport = new javafx.scene.control.Button(workshopText('script.30affc72ba5b', 'TSV ve JSON olarak dışa aktar'))
    actionButtons << btnExport
    btnExport.setOnAction({
        def d = current(); if (d == null) return
        def sets = existingSets(gridCores(d.getHierarchy())) as List
        if (sets.isEmpty()) { say(workshopText('script.5b572e132760', 'Dışa aktarılacak ölçüm yok: önce "Korları ölç".')); return }
        def run = { List which -> background({ exportAll(d, which) }, { r -> say(r.msg) }) }
        if (sets.size() == 1) { run(sets); return }
        askInline(String.format(java.util.Locale.US, workshopText('script.0d306580ba20', 'Korlarda %d ölçüm seti var.'), sets.size()),
            [workshopText('script.16789a2f2dc9', 'Yalnız en yeni seti yaz (varsayılan)'), workshopText('script.608bb2c56b7f', 'Tüm setleri yaz (Set sütunuyla)')], -1, '',
            { int idx -> run(idx == 1 ? sets : [sets.max()]) })
    })
    def tabExport = new javafx.scene.layout.VBox(8,
        lbl(workshopText('script.12b906deabb5', 'Proje klasöründe exports/<tarih_saat>/ altına üç dosya yazılır: kor başına ölçüm, olgu başına özet (birleşik DAB+ % = toplam DAB+ alan / toplam doku alanı) ve parametreler. Her seferinde yeni klasör açılır; hiçbir dosyanın üzerine yazılmaz. Eksik korlar tabloda kalır ama özete girmez.')),
        btnExport)
    tabExport.setStyle('-fx-padding: 10;')

    def tabs = new javafx.scene.control.TabPane()
    [[workshopText('script.81f0d91ca266', '1 · Izgara'), tabGrid], [workshopText('script.57415d1655a8', '2 · Harita'), tabMap], [workshopText('script.31a2cba4fa0e', '3 · DAB alanı'), tabMeas], [workshopText('script.3671f65dc156', '4 · Dışa aktar')]].eachWithIndex { t, i ->
        def node = i == 3 ? tabExport : t[1]
        def tab = new javafx.scene.control.Tab((String) t[0], new javafx.scene.control.ScrollPane(node))
        ((javafx.scene.control.ScrollPane) tab.getContent()).setFitToWidth(true)
        tab.setClosable(false)
        tabs.getTabs().add(tab)
    }

    def alwaysTop = new javafx.scene.control.CheckBox(workshopText('script.70ca64c0c43a', 'Üstte tut'))
    alwaysTop.setSelected(true)
    alwaysTop.selectedProperty().addListener({ obs, o, n -> stage.setAlwaysOnTop(n) } as javafx.beans.value.ChangeListener)
    def btnRefresh = new javafx.scene.control.Button(workshopText('script.ec837e68ad7c', 'Durumu yenile'))
    btnRefresh.setOnAction({ refresh() })
    def btnCopy = new javafx.scene.control.Button(workshopText('script.7fe5eb86c06f', 'Günlüğü kopyala'))
    btnCopy.setOnAction({
        def content = new javafx.scene.input.ClipboardContent(); content.putString(logArea.getText())
        javafx.scene.input.Clipboard.getSystemClipboard().setContent(content)
    })
    def btnClose = new javafx.scene.control.Button(workshopText('script.7b31a9fc4816', 'Kapat'))
    btnClose.setOnAction({ stage.close() })
    def spacer = new javafx.scene.layout.Region(); javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS)
    def bottom = new javafx.scene.layout.HBox(8, alwaysTop, spacer, btnRefresh, btnCopy, btnClose)
    def footer = lbl(workshopText('script.b98bbb3d8268', 'QuPath Atölye Betikleri · yalnızca ölçüm · araştırma/eğitim amaçlı'))
    footer.setStyle('-fx-opacity: 0.6; -fx-font-style: italic; -fx-font-size: 11px;')
    def root = new javafx.scene.layout.VBox(8, statusLbl, tabs, askBox, logArea, footer, bottom)
    root.setStyle('-fx-padding: 10;')
    javafx.scene.layout.VBox.setVgrow(tabs, javafx.scene.layout.Priority.ALWAYS)
    syncMethod(true)
    stage.setScene(new javafx.scene.Scene(root, 640, 760))
    stage.show()
    say(workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.'))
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
