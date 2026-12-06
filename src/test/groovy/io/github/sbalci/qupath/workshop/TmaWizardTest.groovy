package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import qupath.lib.objects.PathObjects
import qupath.lib.objects.hierarchy.DefaultTMAGrid
import qupath.lib.objects.hierarchy.PathObjectHierarchy
import qupath.lib.regions.ImagePlane

/** TMA analysis wizard (yardimci-tma-sihirbaz.groovy, 2026-12-05). Runs the production closures against
 * QuPath core objects; no GUI, no image server, no slide.
 *
 * Pins the owner rule "nothing is deleted or replaced without asking": an own measurement set is matched by
 * exact name or "name (N)", never by prefix; "add" keeps every earlier value; "replace" removes only this
 * wizard's own keys; existing case IDs are kept unless overwrite is chosen; and every destructive call sits
 * behind its question in the source.
 */
class TmaWizardTest extends GroovyTestCase {
    static final String FILE = 'yardimci-tma-sihirbaz.groovy'

    static final String CONSTANTS = '''
def MEAS_TISSUE = 'TMA: doku alanı mm²'
def MEAS_POS    = 'TMA: DAB+ alan mm²'
def MEAS_PCT    = 'TMA: DAB+ alan %'
def MEAS_MEAN   = 'TMA: ortalama DAB OD (doku)'
def MEAS_TDAB   = 'TMA: DAB eşiği (OD)'
def MEAS_TTIS   = 'TMA: doku eşiği (OD toplamı)'
def MEAS_EDGE   = 'TMA: kenar halkası µm'
def MEAS_RES    = 'TMA: çözünürlük µm/piksel'
def MEAS_BASES  = [MEAS_TISSUE, MEAS_POS, MEAS_PCT, MEAS_MEAN, MEAS_TDAB, MEAS_TTIS, MEAS_EDGE, MEAS_RES]
def HIST_BIN = 0.002d
def HIST_N   = 1500
'''
    static final List PURE = ['measSetIndex', 'measName', 'existingSets', 'rowLabelList', 'gridFromPoints',
                              'percentileUpper', 'planCaseIds', 'gridCores']

    static def run(Map vars, List names, String tail) {
        def all = [workshopText: { String k, String f -> f }] + vars
        String code = CONSTANTS + names.collect { SafetyRegressionTest.closure(FILE, it) }.join('\n')
        SafetyRegressionTest.shell(all).evaluate(code + '\n' + tail)
    }
    static def pure(Map vars = [:], String tail) { run(vars, PURE, tail) }

    // The constants copied above must match production, or every test here is void.
    void testConstantsMatchProduction() {
        String s = SafetyRegressionTest.source(FILE)
        CONSTANTS.readLines().findAll { it.trim() }.each { assert s.contains(it) : "drifted: $it" }
    }

    void testMeasurementSetMatchingIsExactOrNumberedNeverPrefix() {
        def r = pure('''
def b = 'TMA: DAB+ alan %'
[measSetIndex(b, b), measSetIndex(b + ' (2)', b), measSetIndex(b + ' (17)', b),
 measSetIndex(b + ' (1)', b), measSetIndex(b + ' (0)', b), measSetIndex(b + ' (x)', b),
 measSetIndex(b + ' kendi notum', b), measSetIndex(b + ' (2) notlarım', b), measSetIndex('TMA: DAB+ alan mm²', b),
 measSetIndex(null, b), measName(b, 1), measName(b, 3)]
''')
        assert r[0..2] == [1, 2, 17]
        assert r[3..9] == [-1, -1, -1, -1, -1, -1, -1]   // "(1)", "(0)", non-numbers, renamed and other keys never match
        assert r[10] == 'TMA: DAB+ alan %' && r[11] == 'TMA: DAB+ alan % (3)'
    }

    void testRowLabels() {
        def r = pure('[rowLabelList(4), rowLabelList(26)[-1], rowLabelList(27)[0], rowLabelList(27)[-1]]')
        assert r[0] == ['A', 'B', 'C', 'D'] && r[1] == 'Z' && r[2] == '1' && r[3] == '27'
    }

    void testGridFromStaggeredPointsPadsShortRowsWithMissing() {
        // 3 rows, d = 100 px; row B is offset by 30 px in y per core (staggered) and is one core short.
        def pts = [[100, 100], [210, 95], [320, 108],
                   [90, 230], [205, 245],
                   [100, 400], [200, 395], [310, 410]]
        def r = pure([pts: pts], 'gridFromPoints(pts, 100d)')
        assert r.width == 3 && r.height == 3 && r.perRow == [3, 2, 3]
        assert r.cells*.name == ['A-1', 'A-2', 'A-3', 'B-1', 'B-2', 'B-3', 'C-1', 'C-2', 'C-3']
        assert r.cells.findAll { it.missing }*.name == ['B-3']
        def b3 = r.cells.find { it.name == 'B-3' }
        assert b3.x == 305d                                 // one diameter right of the last real core in row B
        assert r.cells.find { it.name == 'A-2' }.x == 210d  // real cores keep their own centre
        assert pts.size() == 8 && pts[0] == [100, 100]       // the input point list is not reordered
    }

    void testGridFromPointsRefusesDuplicatesAndEmpty() {
        def dup = pure([pts: [[100, 100], [130, 110], [300, 100]]], 'gridFromPoints(pts, 100d)')
        assert dup.error == 'duplicate' && dup.pairs.size() == 1
        assert pure([pts: []], 'gridFromPoints(pts, 100d)').error == 'empty'
    }

    void testPercentileUpperGivesThresholdWithAtMostEPercentAbove() {
        // 1000 pixels: 990 at bin 10 (OD 0.020-0.022), 10 at bin 400 (OD 0.800-0.802).
        long[] h = new long[1500]; h[10] = 990L; h[400] = 10L
        def r = pure([h: h, z: new long[1500]], '[percentileUpper(h, 99.0d), percentileUpper(h, 99.5d), percentileUpper(z, 99d)]')
        assert Math.abs((double) r[0] - 0.022d) < 1e-9     // 1 % above → threshold just over the bulk
        assert Math.abs((double) r[1] - 0.802d) < 1e-9     // 0.5 % above → must include the bright tail
        assert Double.isNaN((double) r[2])                 // no tissue → no suggestion
    }

    void testCaseIdPlanKeepsExistingUnlessOverwrite() {
        def map = ['A-1': 'OLGU-01', 'A-2': 'OLGU-01', 'B-1': 'OLGU-03', 'C-1': 'OLGU-04']
        def existing = ['A-1': null, 'A-2': 'OLGU-01', 'B-1': 'ESKI-9', 'C-1': '  ']
        def empty = pure([m: map, e: existing], "planCaseIds(m, e, 'bos')")
        assert empty.write == ['A-1': 'OLGU-01', 'C-1': 'OLGU-04']   // same value is not rewritten; blank counts as empty
        assert empty.conflicts == ['B-1']                           // different value: kept, reported
        def over = pure([m: map, e: existing], "planCaseIds(m, e, 'ustune')")
        assert over.write == ['A-1': 'OLGU-01', 'B-1': 'OLGU-03', 'C-1': 'OLGU-04'] && over.conflicts == ['B-1']
    }

    static PathObjectHierarchy gridHierarchy() {
        def plane = ImagePlane.getDefaultPlane()
        def cores = [PathObjects.createTMACoreObject(0, 0, 100, 100, false, plane),
                     PathObjects.createTMACoreObject(150, 0, 100, 100, false, plane),
                     PathObjects.createTMACoreObject(300, 0, 100, 100, true, plane)]
        ['A-1', 'A-2', 'A-3'].eachWithIndex { n, i -> cores[i].setName(n) }
        def h = new PathObjectHierarchy()
        h.setTMAGrid(DefaultTMAGrid.create(cores, 3))
        h
    }

    static def measure(PathObjectHierarchy h, String mode) {
        def imageData = new Expando(getHierarchy: { h }, getServer: { null }, getColorDeconvolutionStains: { null })
        def vars = [imageData: imageData,
                    measureCore: { a, b, c, d, e, f, g -> [ds: 1d, tissuePx: 200L, posPx: 50L, sumDab: 40d] },
                    pxAreaMm2: { s, ds -> 1e-6d }]
        run(vars, PURE + ['measureAll'], "measureAll(imageData, 2d, 0.1d, 0.2d, 0d, '$mode', null)")
    }

    void testMeasureAddKeepsEarlierSetAndUserKeys() {
        def h = gridHierarchy()
        def a1 = h.getTMAGrid().getTMACore('A-1')
        a1.getMeasurementList().put('TMA: DAB+ alan % kendi', 7d)    // user's own key that shares the prefix
        a1.getMeasurementList().put('Num Detections', 12d)
        def r1 = measure(h, 'add')
        assert r1.set == 1 && a1.getMeasurementList().get('TMA: DAB+ alan %') == 25d
        def r2 = measure(h, 'add')
        assert r2.set == 2
        def ml = a1.getMeasurementList()
        assert ml.get('TMA: DAB+ alan %') == 25d && ml.get('TMA: DAB+ alan % (2)') == 25d
        assert ml.get('TMA: DAB+ alan % kendi') == 7d && ml.get('Num Detections') == 12d
        assert h.getTMAGrid().getTMACore('A-3').getMeasurementList().size() == 0   // missing core: nothing written
    }

    void testMeasureReplaceRemovesOnlyOwnKeys() {
        def h = gridHierarchy()
        def a1 = h.getTMAGrid().getTMACore('A-1')
        measure(h, 'add'); measure(h, 'add')
        a1.getMeasurementList().put('TMA: DAB+ alan % kendi', 7d)
        a1.getMeasurementList().put('Num Detections', 12d)
        def r = measure(h, 'replace')
        def ml = a1.getMeasurementList()
        assert r.set == 1
        assert !ml.getNames().any { it.endsWith(' (2)') }                       // set 2 removed
        assert ml.get('TMA: DAB+ alan %') == 25d
        assert ml.get('TMA: DAB+ alan % kendi') == 7d && ml.get('Num Detections') == 12d
    }

    void testReadMapSeparatorsBomAndDuplicates() {
        def dir = File.createTempDir()
        try {
            def semi = new File(dir, 'a.csv'); semi.setText('﻿Kor;Olgu\nA-1;OLGU-01\n"A-2";"OLGU-02"\n\n', 'UTF-8')
            def tab = new File(dir, 'b.tsv'); tab.setText('core\tCase ID\nB-1\tX\n', 'UTF-8')
            def dup = new File(dir, 'c.csv'); dup.setText('core,case\nA-1,X\nA-1,Y\n', 'UTF-8')
            def bad = new File(dir, 'd.csv'); bad.setText('name,value\nA-1,X\n', 'UTF-8')
            def r = run([fs: [semi, tab, dup, bad]], [],
                "def CORE_COLS = ['core', 'kor', 'core id', 'kor id', 'tma core']\n" +
                "def CASE_COLS = ['case id', 'case', 'olgu', 'olgu id', 'hasta', 'hasta id', 'unique id']\n" +
                SafetyRegressionTest.closure(FILE, 'readMap') + '\nfs.collect { readMap(it) }')
            assert r[0].map == ['A-1': 'OLGU-01', 'A-2': 'OLGU-02']
            assert r[1].map == ['B-1': 'X']
            assert r[2].error && r[2].error.contains('A-1')
            assert r[3].error
        } finally { dir.deleteDir() }
    }

    // Source order: every destructive call is reached only after its question.
    void testDestructiveCallsSitBehindTheirQuestions() {
        String s = SafetyRegressionTest.source(FILE)
        int headless = s.indexOf('if (isHeadless)')
        int gui = s.indexOf('javafx.application.Platform.runLater {')
        assert headless > 0 && gui > headless
        String hl = s.substring(headless, gui)
        // headless: an existing grid stops unless izgara is given, before any grid is built
        assert hl.indexOf("if (am.izgara == null) { stop(") < hl.indexOf('buildGridFromPoints(imageData, cap)')
        assert hl.indexOf("if (!plan.conflicts.isEmpty() && am.olgu == null) { stop(") < hl.indexOf('c.setCaseID(plan.write')
        assert hl.indexOf("if (am.mevcut == null) { stop(") < hl.indexOf('measureAll(imageData')
        assert hl.indexOf("if (sets.size() > 1 && am.kopyalar == null) { stop(") < hl.indexOf('exportAll(imageData')
        // GUI: grid replace and measurement replace go through askInline with a confirm text (destructive index 1)
        String g = s.substring(gui)
        int askGrid = g.indexOf("'Bu görüntüde zaten %d korlu bir ızgara var.'")
        assert askGrid > 0 && g.indexOf('if (idx == 1) doGrid(d, diam)', askGrid) > askGrid
        assert g.indexOf("'Korlarda bu sihirbazın %d ölçüm seti zaten var.'") > 0
        // the only setTMAGrid call is in buildGridFromPoints (the dearrayer plugin sets its own grid)
        assert s.count('setTMAGrid(') == 1
        // replace removes only names that match an own base exactly or as "(N)"
        assert s.contains('MEAS_BASES.any { b -> measSetIndex(n, b) > 0 }')
        assert !s.contains('startsWith(MEAS_')
    }

    void testHeadlessFailsClosedOnUnknownKeysAndValues() {
        String s = SafetyRegressionTest.source(FILE)
        assert s.contains("def KNOWN = ['adim', 'yontem', 'cap', 'satir', 'sutun', 'sira', 'yogunluk', 'olcek', 'izgara', 'harita', 'olgu', 'cozunurluk', 'doku', 'dab', 'kenar', 'mevcut', 'kontrol', 'hata', 'esik', 'kopyalar']")
        assert s.contains("izgara: ['koru', 'degistir'], olgu: ['bos', 'ustune'], mevcut: ['ekle', 'degistir']")
        assert s.contains("kopyalar: ['enyeni', 'hepsi']")
    }
}
