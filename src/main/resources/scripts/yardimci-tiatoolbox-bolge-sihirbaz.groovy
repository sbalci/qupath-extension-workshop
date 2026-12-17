/**
 * Yardımcı - TIA Toolbox bölgede çekirdek/mitoz tespiti (tek pencere köprü)
 * ------------------------------------------------------------------------
 * Hedef QuPath sürümü: 0.6.0+ (atölye eklentisi ile paketlenir).
 *
 * NE YAPAR:
 *   Warwick TIA Centre'ın **TIA Toolbox** model motorlarını (KongNet MIDOG mitoz,
 *   PanNuke / CoNIC / MONKEY / PUMA çekirdek, MapDe) bir WSI üzerinde çalıştırır.
 *   Üç KAPSAM seçilebilir:
 *     • Anotasyon bölgesi — yalnız QuPath'te çizdiğiniz alan içinde (tek bölge),
 *     • Tüm görüntü       — açık lamın tamamında (tüm-görüntü maskesi),
 *     • Tüm proje         — projedeki her görüntüde tek tek (sonuç her girdiye kaydedilir).
 *   Kapsam ikili (binary) bir maske PNG'sine rasterlenir → Python köprüsü
 *   (region_runner.py) `engine.run(masks=[...], auto_get_mask=False)` ile yalnız maske
 *   bölgesinde çıkarım yapar → sonuç GeoJSON olarak QuPath'e geri alınır, kapsam içinde
 *   filtrelenip sınıf başına sayılır.
 *
 * NEDEN BU SİHİRBAZ:
 *   Resmî TIA Toolbox QuPath eklentisinin erken sürümleri (v0.5.0) çıkarımı bir BÖLGEYE
 *   kısıtlayamıyordu; v0.7.0 (QuPath 0.7.0+ hedefli, TIAToolbox 2.2.1) açık görüntüde
 *   "Selected annotations" seçeneğini ekledi. Bu sihirbaz atölyenin QuPath 0.6.0+
 *   tabanında çalışır ve patoloğun beklediği "bir alan seç, modeli yalnız orada çalıştır"
 *   akışını (ör. 10 BBA yoğun odağında mitoz say) sınıf başına özetlerle sağlar.
 *   Boya-normalizasyonu sihirbazından (yardimci-tiatoolbox-sihirbaz)
 *   farkı: o PNG'leri işler ve torch GEREKMEZ; bu, WSI'yi doğrudan açan TIA Toolbox
 *   MODEL motorlarını çalıştırır (tiatoolbox + torch ortamı gerekir).
 *
 * ÇALIŞMA ZAMANI:
 *   Resmî eklentinin kurduğu ortam yeniden kullanılır:
 *     <kullanıcı>/QuPath/v<sürüm>/tiatoolbox-runtime/.venv/Scripts/python.exe
 *   Sihirbaz bunu otomatik bulur; bulamazsa "Gözat" ile seçin. Köprü betiği:
 *     handson/python/tiatoolbox/region_runner.py
 *
 * NE ÜRETİR (ve ne ÜRETMEZ):
 *   Bölge içi tespitleri sınıf başına nokta-anotasyonu + sayı olarak üretir. Hiçbir
 *   klinik eşik/alt-tip/grade/yorum üretmez. Tahminleri görsel doğrulayın (Yapay Zekâ Araçlarını
 *   Değerlendirme eki / Manuel Düzeltme eki).
 *
 * KULLANIM:
 *   1. Resmî TIA Toolbox eklentisini bir kez kurup çalışma zamanını yükleyin
 *      (Extensions → TIAToolbox → Install Python runtime…) — venv'i paylaşırız.
 *   2. Bir lam açın (tercihen OpenSlide ile); ilgi BÖLGESİNİ çizip seçin.
 *   3. [Extensions → Atölye → Yardımcılar → Python köprüleri ve temel modeller → TIA Toolbox bölgede çekirdek/mitoz tespiti]
 *   4. İlk açılışta python.exe + region_runner.py otomatik bulunur (gerekirse Gözat).
 *   5. Model seçip "Çalıştır" → bölge maskesi yazılır, çıkarım çalışır, sonuç içe alınır.
 *
 * API: ROIs.createPointsROI + PathObjects.createAnnotationObject (QuPath 0.6.0+);
 *      GeoJSON ayrıştırma com.google.gson.JsonParser (QuPath 0.7 groovy.json içermez).
 *
 * ⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.
 */

import qupath.fx.dialogs.Dialogs
import qupath.lib.scripting.QP
import qupath.lib.objects.PathObjects
import qupath.lib.roi.ROIs
import qupath.lib.geom.Point2
import qupath.lib.regions.ImagePlane
import com.google.gson.JsonParser
import java.io.File

def gui = qupath.lib.gui.QuPathGUI.getInstance()
def isHeadless = gui == null

// ── Sabitler ───────────────────────────────────────────────────────────────
long PYTHON_TIMEOUT_SECONDS = 3600L
def MONO = "-fx-font-family: 'Consolas', 'Menlo', 'Courier New', monospace; -fx-font-size: 12px;"
def SENTINEL_PREFIX = 'TIA bölge tespiti · '
// "Önceki sonuç ne olsun?" kipleri — varsayılan HİÇBİR ŞEY SİLMEZ (ev kuralı: sonuç yazan her
// sihirbaz önce sorar). Ekle: yeni set adın sonuna "(2)", "(3)" … numarası alır.
def MODE_ADD     = 'add'
def MODE_REPLACE = 'replace'

// Atölye model kataloğu (TIA Toolbox nucleus_detector — patoloji nokta-tespiti).
def MODELS = [
    [name:'KongNet_Det_MIDOG_1', engine:'nucleus_detector', task:workshopText('script.0fedefd1dd9a', 'Mitoz tespiti'),
     classes:['Mitotic figure'], desc:workshopText('script.d633afbe3d39', 'MIDOG mitotik figür dedektörü (H&E, 0.5 µm/px — registry ioconfig).')],
    [name:'KongNet_PanNuke_1', engine:'nucleus_detector', task:workshopText('script.e7ed70216be7', 'Çekirdek tespiti'),
     classes:['Neoplastic','Inflammatory','Connective','Dead','Epithelial'],
     desc:workshopText('script.8eddae1142bf', 'PanNuke 5-sınıf çekirdek (19 doku tipi, 0.25 µm/px).')],
    [name:'KongNet_CoNIC_1', engine:'nucleus_detector', task:workshopText('script.e7ed70216be7', 'Çekirdek tespiti'),
     classes:['Neutrophil','Epithelial','Lymphocyte','Plasma','Eosinophil','Connective'],
     desc:workshopText('script.5936ee54cbbe', 'CoNIC 6-sınıf kolorektal H&E (0.5 µm/px).')],
    [name:'KongNet_MONKEY_1', engine:'nucleus_detector', task:workshopText('script.7009c6cfdebe', 'İmmün hücre tespiti'),
     classes:['Inflammatory','Lymphocyte','Monocyte'],
     desc:workshopText('script.fb4458b7322e', 'MONKEY immün-hücre (PAS böbrek biyopsisi, 0.25 µm/px).')],
    [name:'KongNet_PUMA_T1_3', engine:'nucleus_detector', task:workshopText('script.96593bf73c67', 'Çekirdek (melanom)'),
     classes:['Tumour cell','Lymphocyte','Other cell'],
     desc:workshopText('script.93dc1765dc98', 'PUMA Track 1 melanom H&E 3-sınıf.')],
    [name:'KongNet_PUMA_T2_3', engine:'nucleus_detector', task:workshopText('script.96593bf73c67', 'Çekirdek (melanom)'),
     classes:['Tumour cell','Lymphocyte','Plasma cell','Histiocyte','Melanophage','Neutrophil',
              'Stroma cell','Epithelial cell','Endothelial cell','Apoptotic cell'],
     desc:workshopText('script.b9be3e164832', 'PUMA Track 2 melanom H&E 10-sınıf.')],
    [name:'mapde-conic', engine:'nucleus_detector', task:workshopText('script.e7ed70216be7', 'Çekirdek tespiti'),
     classes:['Nucleus'], desc:workshopText('script.35db0f6a4cfd', 'MapDe CoNIC tek-sınıf nokta dedektörü.')],
    [name:'mapde-crchisto', engine:'nucleus_detector', task:workshopText('script.e7ed70216be7', 'Çekirdek tespiti'),
     classes:['Nucleus'], desc:workshopText('script.d39da8782bf6', 'MapDe CRCHisto tek-sınıf nokta dedektörü.')],
]
def MODEL_LABELS = MODELS.collect { it.name + '  —  ' + it.task }
def modelByLabel = { String lbl -> def i = MODEL_LABELS.indexOf(lbl); return (i >= 0) ? MODELS[i] : MODELS[0] }
def modelByName  = { String nm -> MODELS.find { it.name == nm } ?: MODELS[0] }

// ── Kalıcı yapılandırma: java.util.prefs ────────────────────────────────────
def prefs = java.util.prefs.Preferences.userRoot().node('/qupath/atolye/tiatoolbox-bolge')
def PREF_PYTHON = 'python'
def PREF_RUNNER = 'runner'
def PREF_WORK   = 'workDir'
def PREF_MODEL  = 'model'
def PREF_DEVICE = 'device'
def PREF_MDS    = 'maskDownsample'
def PREF_BATCH  = 'batchSize'
def PREF_SCOPE  = 'scope'          // annotation | image | project

// Atölye veri kökü (env yöneticisiyle PAYLAŞILAN; öntanımlı ~/.atolye — C:).
def atolyeDataRoot = { ->
    def p = ''
    try { p = java.util.prefs.Preferences.userRoot().node('/qupath/atolye/common').get('dataRoot', '') } catch (Throwable ignore) {}
    return (p?.trim()) ? new File(p.trim()) : new File(System.getProperty('user.home'), '.atolye')
}
// Model önbelleğini (TIA/torch/HF) de veri köküne yönlendir — tiatoolbox model
// ağırlıklarını ~/.tiatoolbox (C:) altına, encoder'ları torch/HF hub'a indirir.
def applyCacheEnv = { pb ->
    try {
        def cache = new File(atolyeDataRoot(), 'cache'); cache.mkdirs()
        def hf = new File(cache, 'huggingface'); def env = pb.environment()
        env.put('HF_HOME', hf.getAbsolutePath()); env.put('HF_HUB_CACHE', new File(hf, 'hub').getAbsolutePath())
        env.put('TORCH_HOME', new File(cache, 'torch').getAbsolutePath())
        env.put('PYTHONIOENCODING', 'utf-8')   // boru stdin/stdout ANSI kod sayfasına düşmesin (Türkçe sınıf adları/yollar)
        env.put('TIATOOLBOX_HOME', new File(cache, 'tiatoolbox').getAbsolutePath())
    } catch (Throwable ignore) {}
}

// ── Otomatik tespit: (1) resmî tiatoolbox-runtime, (2) atölye ortam yöneticisi venv ─
def detectPython = { ->
    // (1) Resmî TIAToolbox eklenti ortamı: <kullanıcı>/QuPath/v*/tiatoolbox-runtime/.venv
    def base = new File(System.getProperty('user.home'), 'QuPath')
    if (base.isDirectory()) {
        def vdirs = base.listFiles({ f -> f.isDirectory() && f.getName().startsWith('v') } as java.io.FileFilter)
        if (vdirs != null) {
            def cands = []
            vdirs.sort { it.getName() }.each { vd ->
                def rt = new File(vd, 'tiatoolbox-runtime/.venv')
                def win = new File(rt, 'Scripts/python.exe'); def nix = new File(rt, 'bin/python')
                if (win.isFile()) cands << win else if (nix.isFile()) cands << nix
            }
            if (!cands.isEmpty()) return cands.last().getAbsolutePath()   // en yeni v* sürümü
        }
    }
    // (2) Env yöneticisinin kaydettiği KESİN yol (veri kökü değişse bile doğru).
    try {
        def rec = java.util.prefs.Preferences.userRoot().node('/qupath/atolye/common').get('py.tiatoolbox-region', '')
        if (rec?.trim() && new File(rec.trim()).isFile()) return rec.trim()
    } catch (Throwable ignore) {}
    // (3) Yedek: Atölye ortam yöneticisi venv'ini veri kökünden tahmin et.
    def at = new File(new File(atolyeDataRoot(), 'runtimes'), 'tiatoolbox-region/.venv')
    def aw = new File(at, 'Scripts/python.exe'); def an = new File(at, 'bin/python')
    if (aw.isFile()) return aw.getAbsolutePath()
    if (an.isFile()) return an.getAbsolutePath()
    return ''
}
def extractBundledBridge = { String rel ->
    try {
        def cl = null
        try { cl = this.getClass().getClassLoader() } catch (Throwable ignore) {}
        def cls = null
        try { cls = Class.forName('io.github.sbalci.qupath.workshop.WorkshopResources', true, cl) } catch (Throwable ignore) {}
        if (cls == null) {
            try {
                def extCl = qupath.lib.gui.QuPathGUI.getExtensionCatalogManager()?.getExtensionClassLoader()
                if (extCl != null) cls = Class.forName('io.github.sbalci.qupath.workshop.WorkshopResources', true, extCl)
            } catch (Throwable ignore) {}
        }
        if (cls == null) cls = Class.forName('io.github.sbalci.qupath.workshop.WorkshopResources')
        def p = cls.getMethod('extractBundledPythonBridge', String, java.nio.file.Path).invoke(null, rel, atolyeDataRoot().toPath())
        if (p != null) {
            def f = p.toFile()
            if (f.isFile()) return f.getAbsolutePath()
        }
    } catch (Throwable ignore) {}
    return ''
}
def detectRunner = { ->
    def project = QP.getProject()
    def roots = []
    if (project != null && project.getPath() != null) {
        def handson = project.getPath().getParent().toFile()       // handson/
        roots << handson
        if (handson.getParentFile() != null) roots << new File(handson.getParentFile(), 'handson')
    }
    for (r in roots) {
        def f = new File(r, 'python/tiatoolbox/region_runner.py')
        if (f.isFile()) return f.getAbsolutePath()
    }
    return extractBundledBridge('python/tiatoolbox/region_runner.py')
}

def loadConfig = { ->
    def py = prefs.get(PREF_PYTHON, ''); if (!py?.trim()) py = detectPython()
    def rn = prefs.get(PREF_RUNNER, ''); if (!rn?.trim()) rn = detectRunner()
    [ python         : py,
      runner         : rn,
      workDir        : prefs.get(PREF_WORK,   ''),
      model          : prefs.get(PREF_MODEL,  'KongNet_Det_MIDOG_1'),
      device         : prefs.get(PREF_DEVICE, 'cuda'),
      maskDownsample : prefs.get(PREF_MDS,    '16.0'),
      batchSize      : prefs.get(PREF_BATCH,  '8'),
      scope          : prefs.get(PREF_SCOPE,  'annotation') ]
}

def configMissing = { cfg ->
    def miss = []
    if (!cfg.python?.trim() || !(new File(cfg.python)).isFile())
        miss << workshopText('script.de30363e22be', 'Python yürütülebilir (tiatoolbox-runtime/.venv)')
    if (!cfg.runner?.trim() || !(new File(cfg.runner)).isFile())
        miss << workshopText('script.df608342ad41', 'Köprü betiği (region_runner.py)')
    return miss
}
def configComplete = { cfg -> configMissing(cfg).isEmpty() }

def parseIntOr = { s, int d -> try { return Integer.parseInt((s ?: '').toString().trim()) } catch (Throwable t) { return d } }
def parseDoubleOr = { s, double d -> try { return Double.parseDouble((s ?: '').toString().trim().replace(',', '.')) } catch (Throwable t) { return d } }

def resolveWorkDir = { cfg, imageData ->
    def wd = cfg.workDir?.trim()
    if (wd) return new File(wd)
    def project = QP.getProject()
    if (project != null && project.getPath() != null)
        return new File(project.getPath().getParent().toFile(), 'tiatoolbox_work')
    try {
        def uris = imageData.getServer().getURIs()
        if (uris != null && !uris.isEmpty()) {
            def uri = uris.iterator().next()
            if ('file'.equals(uri.getScheme())) {
                def f = new File(uri); if (f.getParentFile() != null) return new File(f.getParentFile(), 'tiatoolbox_work')
            }
        }
    } catch (Throwable ignore) {}
    return new File(System.getProperty('java.io.tmpdir'), 'tiatoolbox_work')
}

def imageNameOf = { imageData -> (imageData.getServer().getMetadata().getName() ?: 'slide').replaceAll(/\.[^.\/\\]+$/, '') }

// WSI'nin yerel dosya yolu (tiatoolbox doğrudan açar)
def wsiPathOf = { imageData ->
    try {
        def uris = imageData.getServer().getURIs()
        if (uris != null && !uris.isEmpty()) {
            def uri = uris.iterator().next()
            if ('file'.equals(uri.getScheme())) return new File(uri).getAbsolutePath()
        }
    } catch (Throwable ignore) {}
    return null
}

// Seçili (yoksa tüm) alan anotasyonları
def regionRoisOf = { imageData ->
    def h = imageData.getHierarchy()
    def sel = h.getSelectionModel().getSelectedObjects().findAll { it.isAnnotation() && it.hasROI() && it.getROI().isArea() }
    if (!sel.isEmpty()) return sel.collect { it.getROI() }
    return h.getAnnotationObjects().findAll { it.hasROI() && it.getROI().isArea() }.collect { it.getROI() }
}

// Tüm görüntüyü kaplayan tek dikdörtgen ROI (kapsam = tüm görüntü / tüm proje)
def fullImageRois = { imageData ->
    def server = imageData.getServer()
    return [ROIs.createRectangleROI(0, 0, server.getWidth(), server.getHeight(), ImagePlane.getDefaultPlane())]
}

// Kapsama göre çıkarım bölgesi: anotasyon → çizili alanlar; image/project → tüm görüntü
def regionsForScope = { imageData, String scope ->
    (scope == 'image' || scope == 'project') ? fullImageRois(imageData) : regionRoisOf(imageData)
}

// ── Bölgeyi TÜM-slayt ikili maskesine rasterle (sınıf gerektirmez) ──────────
def exportRegionMask = { imageData, File workDir, double downsample, List regionRois, Closure appendLine ->
    def server = imageData.getServer()
    int W = server.getWidth(), H = server.getHeight()
    int mw = (int) Math.max(1, Math.ceil(W / downsample))
    int mh = (int) Math.max(1, Math.ceil(H / downsample))
    def img = new java.awt.image.BufferedImage(mw, mh, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
    def g = img.createGraphics()
    try {
        g.setColor(java.awt.Color.BLACK); g.fillRect(0, 0, mw, mh)
        g.setColor(java.awt.Color.WHITE)
        def at = java.awt.geom.AffineTransform.getScaleInstance(1.0d / downsample, 1.0d / downsample)
        regionRois.each { roi -> def s = roi.getShape(); if (s != null) g.fill(at.createTransformedShape(s)) }
    } finally { g.dispose() }
    def f = new File(workDir, 'region_mask.png')
    if (f.getParentFile() != null) f.getParentFile().mkdirs()
    javax.imageio.ImageIO.write(img, 'PNG', f)
    appendLine(workshopText('script.f76889ef649b', 'Bölge maskesi: ') + f.getName() + ' (' + mw + ' × ' + mh + ' px, downsample ' + downsample + ')')
    return [ok: true, file: f, w: mw, h: mh]
}

// ── Bu sihirbazın önceki sonuçları ─────────────────────────────────────────────
// Ad "TIA bölge tespiti · <sınıf> (<nokta sayısı>)" ya da set numarası ≥ 2 ile
// "… (<nokta sayısı>) (N)". Önek eşleşmesi YOK: ad tam bu kalıba uymalı, anotasyon NOKTA
// anotasyonu olmalı, adın içindeki sınıf anotasyonun sınıfı olmalı ve adın içindeki sayı
// gerçek nokta sayısı olmalı. Kullanıcının "TIA bölge tespiti · notlarım" diye adlandırdığı
// ya da elle noktası eklenip çıkarılmış anotasyon süpürülmez.
// Dönüş: 0 = bu sihirbazın değil, 1 = ilk set, N ≥ 2 = numaralı set.
def ownPointSetIndex = { obj ->
    if (obj == null || !obj.isAnnotation() || !obj.hasROI() || !obj.getROI().isPoint()) return 0
    String name = obj.getName()
    if (name == null || !name.startsWith(SENTINEL_PREFIX)) return 0
    def m = (name.substring(SENTINEL_PREFIX.length()) =~ /^(.+?) \((\d+)\)(?: \((\d+)\))?$/)
    if (!m.matches()) return 0
    String cls = m.group(1)
    def pc = obj.getPathClass()
    if (pc == null || !(pc.getName() == cls || pc.toString() == cls)) return 0
    if (m.group(2).length() > 9 || (m.group(2) as int) != obj.getROI().getNumPoints()) return 0
    if (m.group(3) == null) return 1
    if (m.group(3).length() > 9) return 0
    int idx = m.group(3) as int
    return (idx >= 2) ? idx : 0
}
def prevOwnPointSets = { hierarchy ->
    if (hierarchy == null) return []
    return hierarchy.getAnnotationObjects().findAll { ownPointSetIndex(it) > 0 }
}
def nextPointSetIndex = { hierarchy ->
    def used = prevOwnPointSets(hierarchy).collect { ownPointSetIndex(it) }
    return used.isEmpty() ? 1 : ((used.max() as int) + 1)
}
def pointSetName = { String cls, int n, int idx ->
    return SENTINEL_PREFIX + cls + ' (' + n + ')' + ((idx >= 2) ? (' (' + idx + ')') : '')
}

// ── GeoJSON içe al + bölgeye göre filtrele + sınıf başına nokta-anotasyonu ──
def importAndFilter = { File geojson, imageData, List regionRois, String mode = 'add' ->
    if (geojson == null || !geojson.isFile())
        return [ok: false, error: workshopText('script.8798754ae006', 'GeoJSON çıktısı bulunamadı:\n') + (geojson?.getAbsolutePath() ?: workshopText('script.7732453089e4', '(yol yok)'))]
    def root
    try { root = JsonParser.parseString(geojson.getText('UTF-8')).getAsJsonObject() }
    catch (Throwable t) { return [ok: false, error: workshopText('script.7876f6e33e69', 'GeoJSON ayrıştırılamadı: ') + (t.getMessage() ?: t.getClass().getSimpleName())] }
    def feats = root.has('features') ? root.getAsJsonArray('features') : null
    if (feats == null) return [ok: false, error: workshopText('script.9481e4c52092', 'GeoJSON "features" içermiyor.')]
    def plane = ImagePlane.getDefaultPlane()
    def byClass = new LinkedHashMap()
    int total = 0, inside = 0
    for (el in feats) {
        def ft = el.getAsJsonObject()
        if (!ft.has('geometry') || ft.get('geometry').isJsonNull()) continue
        def geom = ft.getAsJsonObject('geometry')
        if (!geom.has('type') || geom.get('type').getAsString() != 'Point') continue
        def c = geom.getAsJsonArray('coordinates')
        double x = c.get(0).getAsDouble(), y = c.get(1).getAsDouble()
        total++
        if (!regionRois.any { it.contains(x, y) }) continue
        inside++
        String cls = 'Detection'
        try {
            def props = ft.has('properties') ? ft.getAsJsonObject('properties') : null
            if (props != null && props.has('classification') && !props.get('classification').isJsonNull()
                    && props.get('classification').isJsonObject()
                    && props.getAsJsonObject('classification').has('name')) {
                cls = props.getAsJsonObject('classification').get('name').getAsString()
            } else if (ft.has('name') && !ft.get('name').isJsonNull()) {
                cls = ft.get('name').getAsString()
            }
        } catch (Throwable ignore) {}
        if (!byClass.containsKey(cls)) byClass.put(cls, new ArrayList())
        byClass.get(cls).add(new Point2(x, y))
    }
    // Verilen imageData'nın kendi hiyerarşisine yaz (proje kapsamı için ZORUNLU:
    // QP.* statikleri AÇIK görüntüye yazar, bu görüntüye değil).
    def hier = imageData.getHierarchy()
    // Önceki sonuç: SORULMADAN SİLİNMEZ. Kip çağırandan gelir (varsayılan: ekle).
    //   ekle     → hiçbir şey silinmez; yeni set sıradaki numarayı alır ("… (2)", "(3)" …).
    //   değiştir → yalnız bu sihirbazın önceki setleri silinir (ownPointSetIndex); içlerindeki
    //              alt nesneler KORUNUR (keepChildren = true).
    def prev = prevOwnPointSets(hier)
    def prevNames = prev.collect { it.getName() }.unique().sort()
    int removed = 0
    int setIdx
    if (mode == 'replace') {
        removed = prev.size()
        if (removed > 0) hier.removeObjects(prev, true)
        setIdx = 1
    } else {
        setIdx = nextPointSetIndex(hier)
    }
    def newAnns = []
    byClass.each { cls, pts ->
        if (pts.isEmpty()) return
        def roi = ROIs.createPointsROI(pts, plane)
        def ann = PathObjects.createAnnotationObject(roi, QP.getPathClass(cls.toString()))
        ann.setName(pointSetName(cls.toString(), pts.size(), setIdx))
        ann.setLocked(true)
        newAnns << ann
    }
    hier.addObjects(newAnns)
    hier.fireHierarchyChangedEvent(hier)
    def counts = new LinkedHashMap(); byClass.each { k, v -> counts.put(k, v.size()) }
    return [ok: true, total: total, inside: inside, counts: counts,
            prevNames: (mode == 'replace' ? [] : prevNames), removed: removed]
}

// ── Sonuç metni ─────────────────────────────────────────────────────────────
def resultText = { imageData, cfg, model, exp, imp, scope = 'annotation' ->
    def scopeLbl = (scope == 'image') ? workshopText('script.9ec6c2aa4413', 'Tüm görüntü') : workshopText('script.3e59e2e8b820', 'Anotasyon bölgesi')
    def sb = new StringBuilder()
    sb << workshopText('script.83b93db17daa', 'TIA TOOLBOX — TESPİT\n')
    sb << "════════════════════\n\n"
    sb << workshopText('script.a0858f037ccf', 'Lam   : ') << imageNameOf(imageData) << "\n"
    sb << workshopText('script.d4f711335665', 'Kapsam  : ') << scopeLbl << "\n"
    sb << "Model   : " << model.name << "  (" << model.task << ")\n"
    sb << workshopText('script.76e969a2aac0', 'Cihaz   : ') << (cfg.device ?: 'cuda') << "\n"
    sb << String.format(java.util.Locale.US, workshopText('script.65b4d49463ba', 'Maske   : %,d × %,d px (downsample %s)%n'), (int)(exp?.w ?: 0), (int)(exp?.h ?: 0), (cfg.maskDownsample ?: '16.0'))
    sb << String.format(java.util.Locale.US, workshopText('script.16b55abf3110', 'Tespit  : toplam %,d   ·   KAPSAM İÇİ %,d%n'), (int)(imp?.total ?: 0), (int)(imp?.inside ?: 0))
    sb << workshopText('script.098504b43fee', '\nSınıf başına (kapsam içi):\n')
    if (imp?.counts && !imp.counts.isEmpty()) imp.counts.each { k, v -> sb << String.format(java.util.Locale.US, "  • %-18s %,d%n", k.toString(), (int) v) }
    else sb << workshopText('script.46591379ca47', '  (kapsam içinde tespit yok)\n')
    sb << workshopText('script.c0d809930708', '\nTespitler sınıf başına kilitli nokta-anotasyonu olarak eklendi\n')
    sb << workshopText('script.2ad1e6dac040', '(Annotations sekmesi: \'') << SENTINEL_PREFIX << workshopText('script.5ed4233e00ea', '…\'). Tahminleri görsel doğrulayın.\n')
    if (imp?.prevNames) {
        sb << "\n" << workshopText('script.661a7459b516', 'DİKKAT — bu lamda önceki sonuç da duruyor: ') << imp.prevNames.join(', ') << "\n"
        sb << workshopText('script.e61302cdacaf', 'Hiçbir şey silinmedi. Eski seti kaldırmak için o addaki anotasyonları seçip silin ya da yeniden çalıştırırken "Öncekini değiştir"i seçin. Dışa aktarım ve kohort özetleri iki seti de görür.') << "\n"
    } else if ((imp?.removed ?: 0) > 0) {
        sb << "\n" << String.format(java.util.Locale.US, workshopText('script.c8839122f795', 'Önceki sonuç değiştirildi: %,d anotasyon silindi (içlerindeki alt nesneler korundu).'), (int) imp.removed) << "\n"
    }
    sb << workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
    return sb.toString()
}

// ── Proje kapsamı sonuç metni ────────────────────────────────────────────────
def projectResultText = { cfg, model, summary ->
    def sb = new StringBuilder()
    sb << workshopText('script.cb1aa7d9c7bf', 'TIA TOOLBOX — TÜM PROJE\n')
    sb << "═══════════════════════\n\n"
    sb << "Model   : " << model.name << "  (" << model.task << ")\n"
    sb << workshopText('script.76e969a2aac0', 'Cihaz   : ') << (cfg.device ?: 'cuda') << "\n"
    sb << String.format(java.util.Locale.US, workshopText('script.7e079ac7b6b9', 'Görüntü : %,d toplam · %,d denendi  (başarılı %,d · atlanan %,d · hata %,d)%n'),
        (int)(summary.total ?: 0), (int)(summary.attempted ?: 0), (int)(summary.ok ?: 0), (int)(summary.skipped ?: 0), (int)(summary.failed ?: 0))
    if (summary.cancelled)
        sb << String.format(java.util.Locale.US, workshopText('script.7b75d12e67e7', 'İPTAL edildi — %,d görüntü hiç işlenmedi.%n'), (int)(summary.notAttempted ?: 0))
    sb << String.format(java.util.Locale.US, workshopText('script.1db119407c8c', 'Toplam tespit: %,d%n'), (long)(summary.grandTotal ?: 0))
    sb << workshopText('script.302e8386d6d2', '\nGörüntü başına (tespit):\n')
    if (summary.perImage && !summary.perImage.isEmpty())
        summary.perImage.each { e -> sb << String.format(java.util.Locale.US, "  • %-34s %,d%s%n", (e.name ?: '?').toString(), (int)(e.count ?: 0), (e.note ? (' ' + e.note) : '')) }
    else sb << workshopText('script.57201cdb9369', '  (kaydedilmiş sonuç yok)\n')
    sb << workshopText('script.8047cee4c027', '\nHer görüntünün sonuçları o girdiye kaydedildi (nokta-anotasyonu \'') << SENTINEL_PREFIX << "…').\n"
    sb << workshopText('script.5834ccda39d7', 'Atlananlar: yerel WSI yolu olmayan görüntüler (tiatoolbox lamı doğrudan açamaz).\n')
    sb << workshopText('script.cf6099f0a005', '⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.')
    return sb.toString()
}

// ── Headless ────────────────────────────────────────────────────────────────
if (isHeadless) {
    def imageData = QP.getCurrentImageData()
    def cfg = loadConfig()
    def miss = configMissing(cfg)
    println "TIA Toolbox bölge sihirbazı: python=${cfg.python ?: '(ayarsız)'} runner=${cfg.runner ?: '(ayarsız)'} model=${cfg.model} cihaz=${cfg.device} kapsam=${cfg.scope}"
    if (!miss.isEmpty()) println "Eksik yapılandırma: ${miss.join(', ')}"
    if (imageData != null) println "Alan anotasyonu: ${regionRoisOf(imageData).size()}"
    else println "Açık görüntü yok."
    // Başsız kipte diyalog yok: önceki sonuç varsa hiçbir şey yazılmaz; `-a mevcut=ekle|degistir`.
    def scriptArgs = []
    try { if (binding.hasVariable('args')) { def a = binding.getVariable('args'); if (a != null) scriptArgs = (a as List) } } catch (Throwable ignore) {}
    def argMap = [:]
    scriptArgs.each { a -> def s = a?.toString() ?: ''; int i = s.indexOf('='); if (i > 0) argMap[s.substring(0, i).trim()] = s.substring(i + 1).trim() }
    if (argMap.containsKey('mevcut')) {
        def mv = (argMap.mevcut ?: '').toLowerCase(java.util.Locale.ROOT)
        if (!['ekle', 'degistir'].contains(mv)) {
            println String.format(java.util.Locale.US, workshopText('script.37ab92155fc9', 'HATA: mevcut yalnızca \'ekle\' ya da \'degistir\' olabilir (verilen: %s). Hiçbir şey yazılmadı.'), argMap.mevcut)
            return
        }
    }
    if (imageData != null) {
        int prevN = prevOwnPointSets(imageData.getHierarchy()).size()
        if (prevN > 0) println String.format(java.util.Locale.US, workshopText('script.aa128578d32a', 'Bu görüntüde bu sihirbazın %,d önceki sonuç anotasyonu var. Hiçbir şey yazılmadı. Yeniden çalıştırırken mevcut=ekle (yeni set olarak ekler, eskiye dokunmaz) ya da mevcut=degistir (eski sonucu siler) verin.'), prevN)
    }
    println "TIA Toolbox bölge sihirbazı için QuPath arayüzü gerekir (headless çalıştırılamaz)."
    println "⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir."
    return
}

// ── Durum makinesi alanları ──────────────────────────────────────────────────
def stage = null
def step          = new java.util.concurrent.atomic.AtomicReference('READY')
def alwaysTop     = new java.util.concurrent.atomic.AtomicBoolean(true)
def cancelledRef  = new java.util.concurrent.atomic.AtomicBoolean(false)
def selftestOkRef = new java.util.concurrent.atomic.AtomicBoolean(true)
def processRef    = new java.util.concurrent.atomic.AtomicReference(null)
def logAreaRef    = new java.util.concurrent.atomic.AtomicReference(null)
def runPhaseRef   = new java.util.concurrent.atomic.AtomicReference('')
def busyLabelRef  = new java.util.concurrent.atomic.AtomicReference('')
def resultTextRef = new java.util.concurrent.atomic.AtomicReference('')
def errorTextRef  = new java.util.concurrent.atomic.AtomicReference('')
def geojsonRef    = new java.util.concurrent.atomic.AtomicReference(null)
// CONFIG alanları
def pyFieldRef     = new java.util.concurrent.atomic.AtomicReference(null)
def runnerFieldRef = new java.util.concurrent.atomic.AtomicReference(null)
def workFieldRef   = new java.util.concurrent.atomic.AtomicReference(null)
def deviceChoiceRef= new java.util.concurrent.atomic.AtomicReference(null)
def mdsFieldRef    = new java.util.concurrent.atomic.AtomicReference(null)
def batchFieldRef  = new java.util.concurrent.atomic.AtomicReference(null)
def scopeChoiceRef = new java.util.concurrent.atomic.AtomicReference(null)   // annotation/image/project
def render

def navButton = { String text, Closure action, String tooltip = null ->
    def b = new javafx.scene.control.Button(text)
    b.setOnAction({ action() })
    if (tooltip) b.setTooltip(new javafx.scene.control.Tooltip(tooltip))
    return b
}
def busyBar = { -> def pb = new javafx.scene.control.ProgressBar(); pb.setProgress(-1.0); pb.setMaxWidth(Double.MAX_VALUE); return pb }
def copyToClipboard = { String txt ->
    def cb = javafx.scene.input.Clipboard.getSystemClipboard()
    def content = new javafx.scene.input.ClipboardContent(); content.putString(txt ?: ""); cb.setContent(content)
}

// ── Alanları prefs'e yaz ─────────────────────────────────────────────────────
def textOf = { ref -> def f = ref.get(); return (f != null ? f.getText() : '').trim() }
def persistFields = {
    prefs.put(PREF_PYTHON, textOf(pyFieldRef))
    prefs.put(PREF_RUNNER, textOf(runnerFieldRef))
    prefs.put(PREF_WORK,   textOf(workFieldRef))
    def dv = deviceChoiceRef.get(); prefs.put(PREF_DEVICE, (dv != null && dv.getValue() != null) ? dv.getValue() : 'cuda')
    def md = textOf(mdsFieldRef);  prefs.put(PREF_MDS,   md ?: '16.0')
    def bs = textOf(batchFieldRef); prefs.put(PREF_BATCH, bs ?: '8')
    try { prefs.flush() } catch (Throwable ignore) {}
}

// ── Önceki sonuç için kullanıcıya SOR (FX iş parçacığında, çıkarımdan ÖNCE çağrılır) ──
//   Dönüş: 'add' | 'replace' | null (İptal → hiçbir şey çalışmaz, hiçbir şey yazılmaz).
//   Önceki sonuç yoksa sormadan 'add' döner.
def askExisting = { imageData ->
    def prev = prevOwnPointSets(imageData?.getHierarchy())
    if (prev.isEmpty()) return MODE_ADD
    String optAdd = workshopText('script.5fcbb9588b11', 'Öncekine dokunma — yeni bir set olarak ekle (varsayılan)')
    String optRep = workshopText('script.4aeb56ddf562', 'Öncekini değiştir (bu sihirbazın önceki nokta-anotasyonları silinir)')
    def pick = Dialogs.showChoiceDialog(workshopText('script.1fb8a9b94699', 'Önceki bölge tespiti sonucu'),
        String.format(java.util.Locale.US, workshopText('script.81b9362b534a', 'Bu lamda bu sihirbazın %,d önceki nokta-anotasyonu var ("TIA bölge tespiti · …").\n\n"Ekle" seçilirse hiçbir şey silinmez; yeni sonuç ayrı bir set olur (adın sonuna "(2)" gibi bir numara eklenir). Lamda iki set birlikte durur.\n\n"Değiştir" seçilirse önceki sonuç anotasyonları silinir. Kendi anotasyonlarınıza dokunulmaz.\n\nİptal: hiçbir şey çalıştırılmaz, hiçbir şey yazılmaz.\n\nÖnceki sonuç ne olsun?'), prev.size()),
        [optAdd, optRep], optAdd)
    if (pick == null) return null
    if (pick == optRep) {
        boolean ok = Dialogs.showConfirmDialog(workshopText('script.0e2a5d553a9f', 'Önceki bölge tespiti sonucu silinecek'),
            String.format(java.util.Locale.US, workshopText('script.6f7505af723c', '%,d önceki nokta-anotasyonu silinecek ve yeni sonuç yazılacak. Bu anotasyonlarda elle yaptığınız değişiklikler KAYBOLUR.\n\nDevam edilsin mi?'), prev.size()))
        return ok ? MODE_REPLACE : null
    }
    return MODE_ADD
}
// Proje kapsamı: görüntülerde önceki sonuç olup olmadığı tek tek okunmadan BİR kez sorulur;
// seçim önceki sonucu olan her görüntüye uygulanır (olmayanlar sormadan eskisi gibi çalışır).
def askProjectMode = { int nImages ->
    String optAdd = workshopText('script.7cbf0c8d2999', 'Önceki sonuçlara dokunma — her görüntüde yeni bir set olarak ekle (varsayılan)')
    String optRep = workshopText('script.76eabac9f122', 'Önceki sonuçları değiştir (her görüntüde bu sihirbazın önceki nokta-anotasyonları silinir)')
    def pick = Dialogs.showChoiceDialog(workshopText('script.6fa94af07aed', 'Proje geneli tespit'),
        String.format(java.util.Locale.US, workshopText('script.ca63d66f5544', 'Projedeki %,d görüntünün her biri için tespit çalıştırılacak ve sonuç her girdiye diske KAYDEDİLECEK.\n\nBu sihirbazın önceki sonucu olan görüntülerde ne yapılacağını seçin. "Ekle" hiçbir şey silmez; yeni sonuç "… (2)" gibi ayrı bir set olur. Önceki sonucu olmayan görüntüler sormadan eskisi gibi işlenir.\n\nİptal: hiçbir şey çalıştırılmaz.\n\nÖnceki sonuçlar ne olsun?'), nImages),
        [optAdd, optRep], optAdd)
    if (pick == null) return null
    if (pick == optRep) {
        boolean ok = Dialogs.showConfirmDialog(workshopText('script.6fede02d4565', 'Önceki sonuçlar silinecek'), workshopText('script.d5b504eb0223', 'Önceki sonucu olan HER görüntüde bu sihirbazın önceki nokta-anotasyonları (elle yaptığınız değişiklikler dahil) silinip yeni sonuç yazılacak ve diske kaydedilecek. Bu işlem geri alınamaz.\n\nDevam edilsin mi?'))
        return ok ? MODE_REPLACE : null
    }
    return MODE_ADD
}

// ── Python süreci → satır akışı ──────────────────────────────────────────────
def runPython = { List cmd, Closure onLine ->
    def pb = new ProcessBuilder(cmd); pb.redirectErrorStream(true)
    applyCacheEnv(pb)
    def proc
    try { proc = pb.start() }
    catch (Throwable e) { return [ok: false, exitCode: -1, error: workshopText('script.f0e1e3289660', 'Python başlatılamadı: ') + (e.getMessage() ?: e.getClass().getSimpleName())] }
    processRef.set(proc)
    def last = new java.util.ArrayDeque()
    try {
        def reader = new java.io.BufferedReader(new java.io.InputStreamReader(proc.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))
        String line
        while ((line = reader.readLine()) != null) {
            last.addLast(line); while (last.size() > 80) last.pollFirst()
            onLine(line)
            if (cancelledRef.get()) break
        }
        reader.close()
    } catch (Throwable ignore) {}
    boolean finished
    try { finished = proc.waitFor(PYTHON_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS) }
    catch (InterruptedException ie) { proc.destroyForcibly(); return [ok: false, exitCode: -3, error: workshopText('script.dbd417da03e1', 'İptal edildi')] }
    if (!finished) { proc.destroyForcibly(); return [ok: false, exitCode: -2, error: workshopText('script.e6b0c32aaae9', 'Zaman aşımı (') + PYTHON_TIMEOUT_SECONDS + workshopText('script.2ccf3f4af0dd', ' sn)')] }
    if (cancelledRef.get()) { proc.destroyForcibly(); return [ok: false, exitCode: -3, error: workshopText('script.dbd417da03e1', 'İptal edildi')] }
    int code = proc.exitValue()
    return [ok: (code == 0), exitCode: code, lastLines: last.join('\n')]
}

// ── Bağımlılık kontrolü (selftest) ──────────────────────────────────────────
def startSelftest = {
    persistFields()
    def cfg = loadConfig()
    def miss = configMissing(cfg)
    if (!miss.isEmpty()) { errorTextRef.set(workshopText('script.59d7792abf1b', 'Önce yapılandırmayı tamamlayın:\n  • ') + miss.join('\n  • ')); step.set('ERROR'); render(); return }
    cancelledRef.set(false)
    def la = new javafx.scene.control.TextArea(); la.setEditable(false); la.setWrapText(false); la.setStyle(MONO)
    logAreaRef.set(la)
    runPhaseRef.set(workshopText('script.8369fe631575', 'Bağımlılık kontrolü')); step.set('CHECK_RUNNING'); render()
    def worker = new Thread({
        def appendLine = { String ln -> javafx.application.Platform.runLater { def a = logAreaRef.get(); if (a != null) a.appendText(ln + '\n') } }
        def r = runPython([cfg.python, cfg.runner, 'selftest'], appendLine)
        javafx.application.Platform.runLater { selftestOkRef.set(r.ok); step.set('CHECK_DONE'); render() }
    }, 'AtolyeTIABolge-Check')
    worker.setDaemon(true); worker.start()
}

// ── Tek görüntü için çıkarım (senkron; bir worker iş parçacığından çağrılır) ──
// Dönüş: [ok, error?, exp?, imp?]. appendLine ile ilerleme yazar; setPhase ile faz.
def runOnImageData = { imageData, cfg, model, List regionRois, Closure appendLine, Closure setPhase, String mode = 'add' ->
    def wsi = wsiPathOf(imageData)
    if (wsi == null) return [ok: false, error: 'Lamın yerel dosya yolu yok (WSI tiatoolbox tarafından açılamaz).']
    if (regionRois == null || regionRois.isEmpty()) return [ok: false, error: workshopText('script.36f9778fc8d6', 'Çıkarım bölgesi yok.')]
    def workDir = resolveWorkDir(cfg, imageData); workDir.mkdirs()
    def base    = imageNameOf(imageData)
    def saveDir = new File(workDir, 'region_out_' + base)
    def outGeo  = new File(workDir, base + '_bolge.geojson')
    double mds = parseDoubleOr(cfg.maskDownsample, 16.0d)
    setPhase(workshopText('script.39b15cb4cff1', 'Bölge maskesi yazılıyor (1/2)…'))
    def exp = exportRegionMask(imageData, workDir, mds, regionRois, appendLine)
    if (!exp.ok) return [ok: false, error: exp.error]
    if (cancelledRef.get()) return [ok: false, error: workshopText('script.fee85e45842b', 'İptal edildi.')]
    def cmd = [cfg.python, cfg.runner, 'detect',
               '--wsi', wsi,
               '--mask', exp.file.getAbsolutePath(),
               '--model', model.name,
               '--engine', model.engine,
               '--out', outGeo.getAbsolutePath(),
               '--save-dir', saveDir.getAbsolutePath(),
               '--device', (cfg.device ?: 'cuda'),
               '--batch-size', String.valueOf(parseIntOr(cfg.batchSize, 8)),
               '--classes', model.classes.join(',')]
    setPhase(workshopText('script.2beccefd96ca', 'Çıkarım çalışıyor (2/2) — ') + model.name + '…')
    def r = runPython(cmd, appendLine)
    if (!r.ok) return [ok: false, error: workshopText('script.07269218fcb7', 'Çıkarım başarısız (çıkış: ') + r.exitCode + ')\n' + (r.error ?: '') + '\n' + (r.lastLines ?: '')]
    def geo = outGeo
    try { def m = (r.lastLines ?: '') =~ /RESULT geojson=(.+)/; if (m.find()) { def gp = new File(m.group(1).trim()); if (gp.isFile()) geo = gp } } catch (Throwable ignore) {}
    def imp = importAndFilter(geo, imageData, regionRois, mode)
    if (!imp.ok) return [ok: false, error: imp.error]
    return [ok: true, exp: exp, imp: imp, geo: geo]
}

// ── Çalıştırma akışı — açık görüntü (kapsam: annotation | image) ─────────────
def startRun = { String scope ->
    def imageData = QP.getCurrentImageData()
    if (imageData == null) { errorTextRef.set(workshopText('script.da80fab350d1', 'Görüntü açık değil.')); step.set('ERROR'); render(); return }
    def cfg = loadConfig()
    def model = modelByName(cfg.model)
    def regionRois = regionsForScope(imageData, scope)
    if (scope == 'annotation' && regionRois.isEmpty()) {
        errorTextRef.set(workshopText('script.5a73a41403f9', 'Bölge yok.\nÖnce bir alan anotasyonu çizin/seçin (ya da kapsamı "Tüm görüntü" yapın).')); step.set('ERROR'); render(); return
    }
    // Önceki sonuç varsa Python hattından ÖNCE sor: İptal'de hiçbir şey çalışmaz, hiçbir şey yazılmaz.
    final String importMode = askExisting(imageData)
    if (importMode == null) return
    cancelledRef.set(false); geojsonRef.set(null)
    def la = new javafx.scene.control.TextArea(); la.setEditable(false); la.setWrapText(false); la.setStyle(MONO)
    logAreaRef.set(la)
    runPhaseRef.set(workshopText('script.074e464dc790', 'Hazırlanıyor…')); step.set('RUN_RUNNING'); render()

    def worker = new Thread({
        def appendLine = { String ln -> javafx.application.Platform.runLater { def a = logAreaRef.get(); if (a != null) a.appendText(ln + '\n') } }
        def setPhase   = { String ph -> javafx.application.Platform.runLater { runPhaseRef.set(ph); render() } }
        appendLine(workshopText('script.34a6f5b20d09', 'Kapsam: ') + (scope == 'image' ? workshopText('script.9ec6c2aa4413', 'Tüm görüntü') : workshopText('script.3e59e2e8b820', 'Anotasyon bölgesi')))
        try {
            def res = runOnImageData(imageData, cfg, model, regionRois, appendLine, setPhase, importMode)
            javafx.application.Platform.runLater {
                if (!res.ok) { errorTextRef.set(res.error); step.set('ERROR'); render() }
                else {
                    geojsonRef.set(res.geo)
                    try { gui.getViewer()?.repaintEntireImage() } catch (Throwable ignore) {}
                    resultTextRef.set(resultText(QP.getCurrentImageData(), cfg, model, res.exp, res.imp, scope)); step.set('RESULT'); render()
                }
            }
        } catch (Throwable t) {
            javafx.application.Platform.runLater { errorTextRef.set(workshopText('script.6af403a9fc32', 'Beklenmeyen hata:\n') + (t.getMessage() ?: t.getClass().getSimpleName())); step.set('ERROR'); render() }
        }
    }, 'AtolyeTIABolge-Run')
    worker.setDaemon(true); worker.start()
}

// ── Çalıştırma akışı — tüm proje (her görüntüde tüm-görüntü kapsamı) ─────────
def startProjectRun = {
    def project = QP.getProject()
    if (project == null) { errorTextRef.set(workshopText('script.4902260836f8', 'Açık proje yok. "Tüm proje" kapsamı için bir QuPath projesi gerekir.')); step.set('ERROR'); render(); return }
    def entries = new ArrayList(project.getImageList())
    if (entries.isEmpty()) { errorTextRef.set(workshopText('script.4e709de3731a', 'Projede görüntü yok.')); step.set('ERROR'); render(); return }
    def cfg = loadConfig()
    def model = modelByName(cfg.model)
    // Önceki sonuçlar SORULMADAN silinmez: kip burada seçilir, İptal hiçbir şey çalıştırmaz.
    final String importMode = askProjectMode(entries.size())
    if (importMode == null) return
    cancelledRef.set(false)
    def la = new javafx.scene.control.TextArea(); la.setEditable(false); la.setWrapText(false); la.setStyle(MONO)
    logAreaRef.set(la)
    runPhaseRef.set(workshopText('script.c14f788cda90', 'Proje işleniyor…')); step.set('RUN_RUNNING'); render()

    def worker = new Thread({
        def appendLine = { String ln -> javafx.application.Platform.runLater { def a = logAreaRef.get(); if (a != null) a.appendText(ln + '\n') } }
        int done = 0, ok = 0, skipped = 0, failed = 0
        long grandTotal = 0
        boolean cancelled = false
        def perImage = new ArrayList()
        appendLine(workshopText('script.1908ba27436f', 'Proje kapsamı: ') + entries.size() + workshopText('script.06298ceb64a4', ' görüntü · model ') + model.name + workshopText('script.63d7a9015ab9', ' · cihaz ') + (cfg.device ?: 'cuda'))
        for (entry in entries) {
            if (cancelledRef.get()) { cancelled = true; appendLine(workshopText('script.005af5385744', 'İptal edildi — kalan görüntüler işlenmedi.')); break }
            done++
            def nm = entry.getImageName() ?: (workshopText('script.a9b51fc6b55b', 'görüntü ') + done)
            javafx.application.Platform.runLater { runPhaseRef.set(workshopText('script.134fa363faca', 'Proje ') + done + '/' + entries.size() + ' — ' + nm); render() }
            appendLine('')
            appendLine('── [' + done + '/' + entries.size() + '] ' + nm + ' ──')
            // CANLI veriyi YALNIZ, KULLANIM ANINDA açık görüntü gerçekten bu girdiyse kullan.
            // Pencere kipsiz (Modality.NONE) — kullanıcı çalıştırma sürerken görüntü değiştirebilir;
            // bu yüzden çalıştırma başındaki bir anlık görüntüye GÜVENME. project.getEntry(liveCur)
            // ile, elde ettiğimiz ImageData nesnesinin gerçekten `entry`'ye ait olduğunu doğrula
            // (nesne referansını yakaladıktan sonra kullanıcı değiştirse bile referans sabittir).
            def liveData = null
            try {
                def liveCur = QP.getCurrentImageData()
                if (liveCur != null) {
                    def liveEntry = project.getEntry(liveCur)
                    if (liveEntry != null && liveEntry.getID() != null && liveEntry.getID() == entry.getID()) liveData = liveCur
                }
            } catch (Throwable ignore) {}
            def imgData = null
            boolean opened = false
            try {
                if (liveData != null) { imgData = liveData; appendLine(workshopText('script.fb01881f55ff', '   (açık görüntü — canlı veri kullanılıyor)')) }
                else { imgData = entry.readImageData(); opened = true }
                def regionRois = fullImageRois(imgData)
                def res = runOnImageData(imgData, cfg, model, regionRois, appendLine, { String ph -> appendLine('   ' + ph) }, importMode)
                if (!res.ok) {
                    if ((res.error ?: '').contains('yerel dosya yolu yok')) { skipped++; appendLine(workshopText('script.2b2d78473c2c', '   ⏭ atlandı: yerel WSI yolu yok')) }
                    else { failed++; appendLine(workshopText('script.02bcb6f5e3a3', '   ✗ hata: ') + (res.error ?: '').readLines().take(2).join(' ')) }
                } else {
                    int inside = (int)(res.imp?.inside ?: 0)
                    // Sayaçları YALNIZ başarılı kayıttan sonra artır (kaydedilemeyen = başarısız).
                    boolean saved = true
                    try { entry.saveImageData(imgData) }
                    catch (Throwable se) { saved = false; appendLine(workshopText('script.11358a97abd9', '   ✗ KAYDEDİLEMEDİ: ') + (se.getMessage() ?: se.getClass().getSimpleName())) }
                    if (saved) {
                        String prevNote = res.imp?.prevNames ? ('[' + workshopText('script.19827e4eab38', 'önceki sonuç duruyor') + ': ' + res.imp.prevNames.join(', ') + ']') :
                            (((res.imp?.removed ?: 0) > 0) ? ('[' + String.format(java.util.Locale.US, workshopText('script.be8d521b4f49', 'önceki %,d anotasyon silindi'), (int) res.imp.removed) + ']') : '')
                        ok++; grandTotal += inside; perImage << [name: nm, count: inside, note: prevNote]
                        appendLine(workshopText('script.96fb7b1a1e50', '   ✓ tespit: ') + inside + workshopText('script.82cb9b99efcf', ' (kaydedildi) ') + prevNote)
                    } else {
                        failed++
                        appendLine('   ✗ ' + inside + workshopText('script.1c52c97491c4', ' tespit yapıldı ama girdiye yazılamadı'))
                    }
                }
            } catch (Throwable t) {
                failed++; appendLine(workshopText('script.02bcb6f5e3a3', '   ✗ hata: ') + (t.getMessage() ?: t.getClass().getSimpleName()))
            } finally {
                // Yalnız BİZİM açtığımız kopyanın sunucusunu kapat; açık görüntününkini ASLA.
                try { if (opened && imgData != null) imgData.getServer()?.close() } catch (Throwable ignore) {}
            }
        }
        int attempted = done
        int notAttempted = Math.max(0, entries.size() - attempted)
        def summary = [total: entries.size(), attempted: attempted, notAttempted: notAttempted, cancelled: cancelled,
                       ok: ok, skipped: skipped, failed: failed, grandTotal: grandTotal, perImage: perImage]
        javafx.application.Platform.runLater {
            try { gui.getViewer()?.repaintEntireImage() } catch (Throwable ignore) {}
            resultTextRef.set(projectResultText(cfg, model, summary)); step.set('RESULT'); render()
        }
    }, 'AtolyeTIABolge-Project')
    worker.setDaemon(true); worker.start()
}

// ── Render ───────────────────────────────────────────────────────────────────
render = { ->
    if (stage == null) return
    stage.setAlwaysOnTop(alwaysTop.get())
    def cur = step.get()
    def imageData = QP.getCurrentImageData()
    def cfg = loadConfig()

    def title = new javafx.scene.control.Label(); title.setStyle('-fx-font-size: 14px; -fx-font-weight: bold;')
    def center = new javafx.scene.layout.VBox(10); center.setPadding(new javafx.geometry.Insets(14))
    center.getChildren().add(title)
    def actions = new ArrayList()

    def addGuidance = { String txt -> def lbl = new javafx.scene.control.Label(txt); lbl.setWrapText(true); lbl.setMaxWidth(Double.MAX_VALUE); center.getChildren().add(lbl) }
    def addMonoArea = { String txt ->
        def ta = new javafx.scene.control.TextArea(txt ?: ''); ta.setEditable(false); ta.setWrapText(false); ta.setStyle(MONO)
        javafx.scene.layout.VBox.setVgrow(ta, javafx.scene.layout.Priority.ALWAYS); center.getChildren().add(ta)
    }
    def addWarnLabel = { String txt ->
        def lbl = new javafx.scene.control.Label(txt); lbl.setWrapText(true); lbl.setMaxWidth(Double.MAX_VALUE)
        lbl.setStyle('-fx-text-fill: #b8860b; -fx-font-weight: bold;'); center.getChildren().add(lbl)
    }
    def addLiveLog = { -> def la = logAreaRef.get(); if (la != null) { javafx.scene.layout.VBox.setVgrow(la, javafx.scene.layout.Priority.ALWAYS); center.getChildren().add(la) } }

    if (cur == 'CONFIG_INCOMPLETE') {
        title.setText(workshopText('script.2fbb28af23d9', 'TIA Toolbox yapılandırması gerekli'))
        def miss = configMissing(cfg)
        addGuidance(workshopText('script.1f115f1ba353', 'Bu sihirbaz TIA Toolbox çalışma zamanını (tiatoolbox + torch) gerektirir.\nEksik/geçersiz:\n  • ') +
            (miss.isEmpty() ? workshopText('script.715392eca0f8', '(yok)') : miss.join('\n  • ')) +
            workshopText('script.296ec99a9e29', '\n\nÇalışma zamanı resmî eklentiyle kurulur: Extensions → TIAToolbox → Install Python runtime…\n') +
            workshopText('script.a8291bc65bb3', 'Köprü betiği: handson/python/tiatoolbox/region_runner.py'))
        actions.add(navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }))
        actions.add(navButton(workshopText('script.3efe57ecbec5', 'Yapılandır ▶'), { step.set('CONFIG'); render() }))
    } else if (cur == 'CONFIG') {
        title.setText(workshopText('script.fe2f256d0c01', 'TIA Toolbox bölge sihirbazı — yapılandırma'))
        def grid = new javafx.scene.layout.GridPane(); grid.setHgap(8); grid.setVgap(8)
        def pyField = new javafx.scene.control.TextField(cfg.python ?: '')
        def rnField = new javafx.scene.control.TextField(cfg.runner ?: '')
        def wdField = new javafx.scene.control.TextField(cfg.workDir ?: '')
        def mdsField = new javafx.scene.control.TextField(cfg.maskDownsample ?: '16.0')
        def batchField = new javafx.scene.control.TextField(cfg.batchSize ?: '8')
        [pyField, rnField, wdField].each { it.setPrefColumnCount(36) }
        [mdsField, batchField].each { it.setPrefColumnCount(8) }
        def deviceChoice = new javafx.scene.control.ChoiceBox(); ['cuda', 'cpu'].each { deviceChoice.getItems().add(it) }
        deviceChoice.setValue((cfg.device == 'cpu') ? 'cpu' : 'cuda')
        pyFieldRef.set(pyField); runnerFieldRef.set(rnField); workFieldRef.set(wdField)
        deviceChoiceRef.set(deviceChoice); mdsFieldRef.set(mdsField); batchFieldRef.set(batchField)
        def browseFile = { f -> def x = qupath.fx.dialogs.FileChoosers.promptForFile(stage, workshopText('script.8622b674942a', 'Dosya seç')); if (x != null) f.setText(x.getAbsolutePath()) }
        def browseDir  = { f -> def x = qupath.fx.dialogs.FileChoosers.promptForDirectory(stage, workshopText('script.15f8cfe83dc9', 'Dizin seç'), null); if (x != null) f.setText(x.getAbsolutePath()) }
        int row = 0
        qupath.fx.utils.GridPaneUtils.addGridRow(grid, row++, 0, null, new javafx.scene.control.Label('Python (.venv/python.exe):'), pyField, navButton('…', { browseFile(pyField) }))
        qupath.fx.utils.GridPaneUtils.addGridRow(grid, row++, 0, null, new javafx.scene.control.Label(workshopText('script.a192e5990ac1', 'Köprü (region_runner.py):')), rnField, navButton('…', { browseFile(rnField) }))
        qupath.fx.utils.GridPaneUtils.addGridRow(grid, row++, 0, null, new javafx.scene.control.Label(workshopText('script.2719ca64ba94', 'Çalışma dizini (ops.):')), wdField, navButton('…', { browseDir(wdField) }))
        qupath.fx.utils.GridPaneUtils.addGridRow(grid, row++, 0, null, new javafx.scene.control.Label(workshopText('script.d4336c3867bc', 'Cihaz:')), deviceChoice)
        qupath.fx.utils.GridPaneUtils.addGridRow(grid, row++, 0, null, new javafx.scene.control.Label(workshopText('script.bd1a1253a793', 'Maske downsample:')), mdsField)
        qupath.fx.utils.GridPaneUtils.addGridRow(grid, row++, 0, null, new javafx.scene.control.Label('Batch size:'), batchField)
        center.getChildren().add(grid)
        addGuidance(workshopText('script.67a0b903d7cb', 'Python + köprü otomatik bulunur (tiatoolbox-runtime/.venv ve handson/python/tiatoolbox/). ' +
            'Maske downsample: büyük = küçük maske dosyası, kaba bölge sınırı (16–32 önerilir; tiatoolbox karo düzeyinde maskeler). ' +
            'Cihaz: GPU için cuda (RTX A4000 uyumlu).'))
        actions.add(navButton(workshopText('script.72278748133a', 'İptal'), { step.set(configComplete(cfg) ? 'READY' : 'CONFIG_INCOMPLETE'); render() }))
        actions.add(navButton(workshopText('script.8369fe631575', 'Bağımlılık kontrolü'), { startSelftest() }, 'region_runner.py selftest'))
        actions.add(navButton(workshopText('script.96f6bd4b06cc', 'Kaydet ▶'), { persistFields(); step.set(configComplete(loadConfig()) ? 'READY' : 'CONFIG_INCOMPLETE'); render() }))
    } else if (cur == 'CHECK_RUNNING') {
        title.setText(workshopText('script.8e84f306c3c6', 'Bağımlılık kontrolü çalışıyor…'))
        center.getChildren().add(busyBar()); addLiveLog()
        actions.add(navButton(workshopText('script.3f6920a9ead3', 'İptal et'), { cancelledRef.set(true); try { processRef.get()?.destroyForcibly() } catch (Throwable ignore) {} }))
    } else if (cur == 'CHECK_DONE') {
        title.setText(selftestOkRef.get() ? workshopText('script.93f447fe25d4', 'Bağımlılık kontrolü tamam ✅')
            : workshopText('script.228c923a71ee', '⚠ Bağımlılık kontrolü BAŞARISIZ — yukarıdaki günlüğe bakın (Python / bağımlılık)')); addLiveLog()
        actions.add(navButton(workshopText('script.c8b5f18cded5', '◀ Yapılandırmaya dön'), { step.set('CONFIG'); render() }))
    } else if (cur == 'READY') {
        if (imageData == null) {
            title.setText(workshopText('script.b4c901dc184b', 'Görüntü açık değil'))
            addGuidance(workshopText('script.2cc0a8c631ef', 'Önce bir lam açın (tercihen OpenSlide), ilgi BÖLGESİNİ çizip seçin, sonra "⟳ Yenile".'))
            actions.add(navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }))
            actions.add(navButton(workshopText('script.b528a2cc114e', 'Yapılandır'), { step.set('CONFIG'); render() }))
            actions.add(navButton(workshopText('script.e8e5dcb69dea', '⟳ Yenile'), { render() }))
        } else {
            def rois = regionRoisOf(imageData)
            def scope = cfg.scope ?: 'annotation'
            def project = QP.getProject()
            title.setText(workshopText('script.76da4893501d', 'TIA Toolbox — tespit'))
            def sb = new StringBuilder()
            sb << workshopText('script.c482c0d5e596', 'Lam          : ') << imageNameOf(imageData) << "\n"
            sb << "Python         : " << (cfg.python ?: workshopText('script.a2bfafb27517', '(ayarsız)')) << "\n"
            sb << String.format(java.util.Locale.US, workshopText('script.24feb8c02003', 'Bölge anotasyonu: %,d   (seçili → seçili kullanılır)%n'), rois.size())
            sb << workshopText('script.be5becb8c1b9', 'Projedeki görüntü: ') << ((project != null) ? project.getImageList().size().toString() : workshopText('script.bce246eec0f7', '(proje yok)')) << "\n"
            addMonoArea(sb.toString())

            // ── Kapsam seçici: anotasyon bölgesi / tüm görüntü / tüm proje ──
            def SCOPE_LABELS = [workshopText('script.3e59e2e8b820', 'Anotasyon bölgesi'), workshopText('script.9ec6c2aa4413', 'Tüm görüntü'), workshopText('script.3080d2dc7199', 'Tüm proje')]
            def SCOPE_KEYS   = ['annotation', 'image', 'project']
            def scopeChoice = new javafx.scene.control.ChoiceBox()
            SCOPE_LABELS.each { scopeChoice.getItems().add(it) }
            int si = SCOPE_KEYS.indexOf(scope); if (si < 0) si = 0
            scopeChoice.setValue(SCOPE_LABELS[si])
            scopeChoiceRef.set(scopeChoice)
            scopeChoice.valueProperty().addListener({ obs, o, n ->
                if (n != null) {
                    int k = SCOPE_LABELS.indexOf(n.toString()); def key = (k >= 0) ? SCOPE_KEYS[k] : 'annotation'
                    prefs.put(PREF_SCOPE, key); try { prefs.flush() } catch (Throwable ig) {}
                    render()
                }
            } as javafx.beans.value.ChangeListener)
            def scopeRow = new javafx.scene.layout.HBox(8); scopeRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT)
            scopeRow.getChildren().addAll(new javafx.scene.control.Label(workshopText('script.832662034af3', 'Kapsam:')), scopeChoice)
            center.getChildren().add(scopeRow)
            def scopeHint = (scope == 'annotation') ? workshopText('script.d78fa406f9e5', 'Yalnız çizili/seçili alan(lar) içinde çalışır (tek bölge tespiti).')
                          : (scope == 'image')      ? workshopText('script.b0b46b7aab5a', 'Açık lamın TAMAMINDA çalışır (tüm-görüntü maskesi).')
                          :                            workshopText('script.756b44e6f987', 'Projedeki TÜM görüntülerde tek tek çalışır; sonuç her girdiye kaydedilir.')
            addGuidance(workshopText('script.fa44c5666154', 'Kapsam — ') + scopeHint)

            // ── Aranabilir model seçici (TIA Toolbox model-arama penceresi taklidi) ──
            def curModel = modelByName(cfg.model)
            def infoLbl = new javafx.scene.control.Label()
            infoLbl.setWrapText(true); infoLbl.setStyle('-fx-opacity: 0.85;')
            def labelOf = { m -> m.name + '  —  ' + m.task }
            def setInfo = { m -> if (m != null) infoLbl.setText(workshopText('script.10e57629c47a', '• Görev: ') + m.task + workshopText('script.7859d53b2438', '\n• Çıktı sınıfları (') + m.classes.size() + '): ' + m.classes.join(', ') + '\n• ' + m.desc) }
            def matchModels = { String q ->
                def words = (q ?: '').toLowerCase(java.util.Locale.ROOT).trim().split(/\s+/).findAll { it }
                if (words.isEmpty()) return MODELS
                MODELS.findAll { m ->
                    def hay = (m.name + ' ' + m.task + ' ' + m.desc + ' ' + m.classes.join(' ')).toLowerCase(java.util.Locale.ROOT)
                    words.every { hay.contains(it) }
                }
            }
            def modelCombo = new javafx.scene.control.ComboBox(); modelCombo.setPrefWidth(440)
            def filterField = new javafx.scene.control.TextField()
            filterField.setPromptText(workshopText('script.77787de14200', 'Model ara… (ad / görev / sınıf)')); filterField.setPrefColumnCount(24)
            def fillCombo = { List ms, String selectName ->
                modelCombo.getItems().setAll(ms.collect { labelOf(it) })
                def want = ms.find { it.name == selectName } ?: (ms.isEmpty() ? null : ms[0])
                if (want != null) modelCombo.setValue(labelOf(want))
            }
            fillCombo(MODELS, curModel.name); setInfo(curModel)
            filterField.textProperty().addListener({ obs, o, n ->
                def keepName = modelByLabel(modelCombo.getValue()?.toString() ?: '')?.name
                def ms = matchModels(n)
                fillCombo(ms, keepName)
                if (ms.isEmpty()) infoLbl.setText(workshopText('script.53867cc4048d', '(arama eşleşmedi — ') + MODELS.size() + workshopText('script.4b4883b2a9ab', ' modelden filtreyi daraltın)'))
            } as javafx.beans.value.ChangeListener)
            modelCombo.valueProperty().addListener({ obs, o, n ->
                if (n != null) { def m = modelByLabel(n.toString()); prefs.put(PREF_MODEL, m.name); try { prefs.flush() } catch (Throwable ig) {}; setInfo(m) }
            } as javafx.beans.value.ChangeListener)
            def clearBtn = navButton('✕', { filterField.clear() }, workshopText('script.5a3f99c5c09d', 'Aramayı temizle'))
            javafx.scene.layout.HBox.setHgrow(filterField, javafx.scene.layout.Priority.ALWAYS)
            def filterRow = new javafx.scene.layout.HBox(8); filterRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT)
            filterRow.getChildren().addAll(new javafx.scene.control.Label('Model:'), filterField, clearBtn)
            def comboRow = new javafx.scene.layout.HBox(8); comboRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT)
            comboRow.getChildren().addAll(modelCombo, new javafx.scene.control.Label(workshopText('script.5858f14350aa', '   cihaz: ') + (cfg.device ?: 'cuda')))
            center.getChildren().addAll(filterRow, comboRow, infoLbl)
            addGuidance(workshopText('script.a60c1377bc14', 'Modeli ad/görev/sınıf yazarak filtreleyin (') + MODELS.size() + workshopText('script.49b7fe84b407', ' model). Sonuç sınıf başına kilitli nokta-anotasyonu olarak içe alınır.'))

            boolean needsAnn  = (scope == 'annotation')
            boolean needsProj = (scope == 'project')
            boolean canRun = configComplete(cfg) &&
                             (!needsAnn  || rois.size() >= 1) &&
                             (!needsProj || (project != null && !project.getImageList().isEmpty()))
            actions.add(navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }))
            actions.add(navButton(workshopText('script.b528a2cc114e', 'Yapılandır'), { step.set('CONFIG'); render() }))
            actions.add(navButton(workshopText('script.e8e5dcb69dea', '⟳ Yenile'), { render() }))
            def runLabel = needsProj ? workshopText('script.83c7fd14eeba', 'Projede çalıştır ▶') : (scope == 'image' ? workshopText('script.ffa79cdd0660', 'Görüntüde çalıştır ▶') : workshopText('script.8d97dafbbbd9', 'Bölgede çalıştır ▶'))
            def runBtn = navButton(runLabel, { needsProj ? startProjectRun() : startRun(scope) }, workshopText('script.d52b5dec4771', 'Seçili modeli seçilen kapsamda çalıştırır'))
            runBtn.setDisable(!canRun)
            if (needsAnn  && rois.size() < 1) addWarnLabel(workshopText('script.ef2fa8733bca', '⚠ "Anotasyon bölgesi" kapsamı için önce en az 1 alan anotasyonu çizin/seçin (ya da kapsamı değiştirin).'))
            if (needsProj && (project == null || project.getImageList().isEmpty())) addWarnLabel(workshopText('script.d6b7d2b46279', '⚠ "Tüm proje" kapsamı için görüntü içeren bir QuPath projesi gerekir.'))
            actions.add(runBtn)
        }
    } else if (cur == 'RUN_RUNNING') {
        title.setText(runPhaseRef.get())
        addGuidance(workshopText('script.d8ca076c7b84', 'TIA Toolbox köprüsü çalışıyor (ilk çalıştırmada model ağırlıkları indirilebilir). Zaman aşımı: ') + PYTHON_TIMEOUT_SECONDS + workshopText('script.9d84a2f3efc0', ' sn.'))
        center.getChildren().add(busyBar()); addLiveLog()
        actions.add(navButton(workshopText('script.3f6920a9ead3', 'İptal et'), { cancelledRef.set(true); try { processRef.get()?.destroyForcibly() } catch (Throwable ignore) {} }))
    } else if (cur == 'BUSY') {
        title.setText(busyLabelRef.get()); addGuidance(workshopText('script.245c572ec2ea', 'Lütfen bekleyin…')); center.getChildren().add(busyBar())
    } else if (cur == 'RESULT') {
        title.setText(workshopText('script.92c17020894f', 'Tamamlandı ✅')); addMonoArea(resultTextRef.get())
        actions.add(navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }))
        actions.add(navButton(workshopText('script.a8bcca42d9ce', 'Kopyala'), { copyToClipboard(resultTextRef.get()) }))
        actions.add(navButton(workshopText('script.c94499b243e4', '↻ Yeniden çalıştır'), { step.set('READY'); render() }))
    } else { // ERROR
        title.setText(workshopText('script.307b9dc7912d', 'Hata')); addMonoArea(errorTextRef.get())
        actions.add(navButton(workshopText('script.7dfd804d8334', '◀ Geri'), { step.set('READY'); render() }))
        actions.add(navButton(workshopText('script.7b31a9fc4816', 'Kapat'), { stage.close() }))
    }

    def topChk = new javafx.scene.control.CheckBox(workshopText('script.70ca64c0c43a', 'Üstte tut')); topChk.setSelected(alwaysTop.get())
    topChk.selectedProperty().addListener({ obs, o, n -> alwaysTop.set(n); if (stage != null) stage.setAlwaysOnTop(n) } as javafx.beans.value.ChangeListener)
    def spacer = new javafx.scene.layout.Region(); javafx.scene.layout.HBox.setHgrow(spacer, javafx.scene.layout.Priority.ALWAYS)
    def bar = new javafx.scene.layout.HBox(8); bar.setAlignment(javafx.geometry.Pos.CENTER_LEFT)
    bar.getChildren().add(topChk); bar.getChildren().add(spacer); bar.getChildren().addAll(actions)
    def disclaimer = new javafx.scene.control.Label(workshopText('script.04e70fc651a3', 'Yalnızca araştırma/eğitim amaçlı ölçüm üretir; klinik karar üretmez.'))
    disclaimer.setWrapText(true); disclaimer.setMaxWidth(Double.MAX_VALUE)
    disclaimer.setStyle('-fx-text-fill: -fx-text-base-color; -fx-opacity: 0.6; -fx-font-style: italic; -fx-padding: 4 2 4 2; -fx-font-size: 11px;')
    def bottom = new javafx.scene.layout.VBox(8, disclaimer, bar); bottom.setPadding(new javafx.geometry.Insets(10))
    def root = new javafx.scene.layout.BorderPane(); root.setCenter(center); root.setBottom(bottom)
    stage.setScene(new javafx.scene.Scene(root, 900, 660))
}

// ── Açılış ────────────────────────────────────────────────────────────────────
step.set(configComplete(loadConfig()) ? 'READY' : 'CONFIG_INCOMPLETE')
javafx.application.Platform.runLater {
    try {
        stage = new javafx.stage.Stage()
        stage.initModality(javafx.stage.Modality.NONE)
        stage.setTitle(workshopText('script.5882615b7ca3', 'TIA Toolbox bölgede çekirdek/mitoz tespiti'))
        stage.setAlwaysOnTop(alwaysTop.get())
        render(); stage.show()
    } catch (Throwable t) {
        Dialogs.showErrorMessage(workshopText('script.7fd583bc0c88', 'Sihirbaz açılamadı'), workshopText('script.9aac4912cb86', 'Bu araç başlatılamadı.\n\nYapabilecekleriniz:\n  1. Araç açık bir lam istiyorsa önce lamı açın.\n  2. QuPath\'i tamamen kapatıp yeniden açın ve tekrar deneyin.\n  3. Sorun sürerse View → Show log penceresinin ekran görüntüsünü atölye düzenleyicisine gönderin.\n\nTeknik ayrıntı: ') + t.getClass().getSimpleName() + ': ' + (t.getMessage() ?: workshopText('script.e136f4a3bb45', '(ileti yok)')))
    }
}
println "✓ TIA Toolbox bölgede çekirdek/mitoz tespiti sihirbazı açıldı."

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
