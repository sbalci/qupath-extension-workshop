package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import qupath.lib.objects.PathObjects
import qupath.lib.objects.hierarchy.DefaultTMAGrid
import qupath.lib.objects.hierarchy.PathObjectHierarchy
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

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
    static final List PURE = ['measSetIndex', 'measName', 'existingSets', 'gridFromPoints',
                              'percentileUpper', 'planCaseIds', 'gridCores']

    static def run(Map vars, List names, String tail) {
        def all = [workshopText: { String k, String f -> f }] + vars
        String code = '''import qupath.lib.objects.PathObjects
import qupath.lib.objects.PathObjectTools
import qupath.lib.objects.hierarchy.DefaultTMAGrid
''' + CONSTANTS + names.collect { SafetyRegressionTest.closure(FILE, it) }.join('\n')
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

    static def addPoint(PathObjectHierarchy h, double x, double y, String name = null) {
        def point = PathObjects.createAnnotationObject(ROIs.createPointsROI(x, y, ImagePlane.getDefaultPlane()))
        if (name != null) point.setName(name)
        h.addObject(point)
        point
    }

    static Map build(PathObjectHierarchy h, String rows = 'A-B', String cols = '1-3', boolean rowFirst = true) {
        def calibration = new Expando(getAveragedPixelSizeMicrons: { 1d })
        def server = new Expando(getPixelCalibration: { calibration })
        def image = new Expando(getHierarchy: { h }, getServer: { server })
        run([image: image, rows: rows, cols: cols, rowFirst: rowFirst],
                PURE + ['pointLabels', 'pointsOf', 'coresFromCells', 'buildGridFromPoints'],
                'buildGridFromPoints(image, 0.08d, rows, cols, rowFirst)') as Map
    }

    void testUnmarkedInteriorGapLeavesExistingGridUntouched() {
        def h = gridHierarchy()
        def prior = h.getTMAGrid()
        prior.getTMACore('A-1').setCaseID('EXISTING')
        [[100, 100], [300, 100], [100, 300], [200, 300], [300, 300]].each { x, y -> addPoint(h, x, y) }
        def result = build(h)
        assert !result.ok && result.msg.contains('2, 3')
        assert h.getTMAGrid().is(prior)
        assert prior.getTMACore('A-1').getCaseID() == 'EXISTING'
    }

    void testMarkedInteriorGapRetainsPhysicalPositionAndDonorIdentity() {
        def h = new PathObjectHierarchy()
        [[300, 300], [300, 100], [100, 100], [100, 300], [200, 300]].each { x, y -> addPoint(h, x, y) }
        addPoint(h, 200, 100, 'TMA missing')
        assert build(h).ok
        def grid = h.getTMAGrid()
        assert grid.getGridWidth() == 3 && grid.getGridHeight() == 2
        assert grid.getTMACore('A-2').isMissing() && grid.getTMACore('A-2').getROI().getCentroidX() == 200d
        def actualThird = grid.getTMACore('A-3')
        assert !actualThird.isMissing() && actualThird.getROI().getCentroidX() == 300d
        def donors = ['A-1': 'DONOR-1', 'A-2': 'DONOR-2', 'A-3': 'DONOR-3']
        def existing = grid.getTMACoreList().collectEntries { [(it.getName()): it.getCaseID()] }
        def plan = pure([donors: donors, existing: existing], "planCaseIds(donors, existing, 'bos')")
        grid.getTMACoreList().each { c -> if (plan.write.containsKey(c.getName())) c.setCaseID(plan.write[c.getName()]) }
        assert actualThird.getCaseID() == 'DONOR-3'
        assert h.getAnnotationObjects().size() == 6
    }

    void testLayoutRequiresLabelsAndDetectsMissingEntireColumn() {
        def h = new PathObjectHierarchy()
        [[100, 100], [300, 100], [100, 300], [300, 300]].each { x, y -> addPoint(h, x, y) }
        assert !build(h, null).ok
        assert !build(h).ok && h.getTMAGrid() == null
        assert build(h, 'C-D', '3-4', false).ok
        assert h.getTMAGrid().getTMACoreList()*.getName() == ['3-C', '4-C', '3-D', '4-D']
        assert !h.getTMAGrid().getTMACoreList().any { it.isMissing() }
    }

    void testPointLabelsRejectMalformedRangesAndKeepExactListLabels() {
        def invalid = ['01-03-05', '01-', '-03', '1--3', 'A-3', 'AA-AC', 'A-c', 'A-C E', '01 01', '1-2147483647', '2147483647-2147483648']
        def results = run([invalid: invalid], ['pointLabels'], 'invalid.collect { pointLabels(it) }')
        assert results.every { it == [] }
        def valid = ['A-C', 'c-a', '01-03', '03-01', '01 03 05', 'AA AB', 'C04']
        results = run([valid: valid], ['pointLabels'], 'valid.collect { pointLabels(it) }')
        assert results == [['A', 'B', 'C'], ['c', 'b', 'a'], ['01', '02', '03'], ['03', '02', '01'],
                           ['01', '03', '05'], ['AA', 'AB'], ['C04']]
    }

    void testMalformedRangeLeavesGridUntouchedAndExplicitLabelsImportCorrectDonors() {
        def h = gridHierarchy()
        def prior = h.getTMAGrid()
        addPoint(h, 100, 100); addPoint(h, 200, 100); addPoint(h, 300, 100)
        assert !build(h, 'A', '01-03-05').ok
        assert h.getTMAGrid().is(prior)
        assert build(h, 'A', '01 03 05').ok

        // Run the actual headless import branch on the newly built QuPath grid.
        File csv = File.createTempFile('tma-donor-map-', '.csv')
        try {
            csv.setText('core,case\nA-01,DONOR-01\nA-03,DONOR-03\nA-05,DONOR-05\n', 'UTF-8')
            String out = headless(h, ['adim=harita', 'harita=' + csv.absolutePath])
            assert out.contains('3 kor eşleşti')
            def imported = h.getTMAGrid().getTMACoreList().collect { c ->
                [c.getName(), c.getROI().getCentroidX(), c.getCaseID()]
            }
            assert imported == [['A-01', 100d, 'DONOR-01'], ['A-03', 200d, 'DONOR-03'], ['A-05', 300d, 'DONOR-05']]
        } finally { csv.delete() }
    }

    // Execute the actual argument parser, grid builder and CSV importer together.
    static String headless(PathObjectHierarchy h, List arguments) {
        def calibration = new Expando(hasPixelSizeMicrons: { true }, getAveragedPixelSizeMicrons: { 1d })
        def server = new Expando(getPixelCalibration: { calibration })
        def image = new Expando(getHierarchy: { h }, getServer: { server })
        String source = SafetyRegressionTest.source(FILE)
        String constants = source.readLines().findAll { it.startsWith('def CORE_COLS') || it.startsWith('def CASE_COLS') }.join('\n')
        int start = source.indexOf('def parseHeadless =')
        int end = source.indexOf('javafx.application.Platform.runLater {', start)
        assert start > 0 && end > start
        def output = new StringWriter()
        run([isHeadless: true, imageData: image, args: arguments, out: new PrintWriter(output)],
                PURE + ['mapDifferences', 'mapSummary', 'labelsOk', 'gridParamsOk', 'parseCoreList', 'invalidControl',
                        'pointLabels', 'pointsOf', 'coresFromCells', 'buildGridFromPoints', 'preflight', 'needHdab'],
                constants + '\n' + SafetyRegressionTest.closure(FILE, 'readMap') + '\n' + source.substring(start, end))
        return output.toString()
    }

    // Evaluate the actual console branch, with a real hierarchy and no image reads.
    // Replacing the grid or measuring on a rejected command must fail the test.
    static def headlessRunner(PathObjectHierarchy hierarchy, Map overrides = [:]) {
        def source = SafetyRegressionTest.source(FILE)
        def code = source.substring(source.indexOf('def parseHeadless ='), source.indexOf('javafx.application.Platform.runLater {'))
        def mapColumns = source.substring(source.indexOf('def CORE_COLS ='), source.indexOf('def readMap ='))
        def methods = ['parseCoreList', 'invalidControl', 'labelsOk', 'gridParamsOk', 'readMap',
                       'gridCores', 'planCaseIds', 'mapDifferences', 'mapSummary']
        def failWrite = { Object... ignored -> throw new AssertionError('Unexpected write before validation') }
        def vars = [isHeadless: true, imageData: new Expando(getHierarchy: { hierarchy }),
                    workshopText: { key, fallback -> fallback }, preflight: { null }, needHdab: { true },
                    buildGridFromPoints: failWrite, runDearrayer: failWrite, measureAll: failWrite, exportAll: failWrite] + overrides
        def script = SafetyRegressionTest.shell(vars).parse(mapColumns +
                methods.collect { SafetyRegressionTest.closure(FILE, it) }.join('\n') + '\n' + code)
        return { List args ->
            def output = new StringWriter()
            script.binding.setVariable('out', new PrintWriter(output))
            script.binding.setVariable('args', args)
            script.run()
            output.toString()
        }
    }

    void testMixedCaseOrderKeepsDonorsAtTheirPhysicalPositions() {
        File csv = File.createTempFile('MixedCase=DonorMap-', '.csv')
        try {
            csv.setText('core,case\n1-1,D-A\n1-2,D-B\n2-1,D-C\n2-2,D-D\n', 'UTF-8')
            ['SATIR': ['D-A','D-B','D-C','D-D'], 'sUtUn': ['D-A','D-C','D-B','D-D']].each { order, expected ->
                def h = new PathObjectHierarchy()
                [[200,200],[100,100],[100,200],[200,100]].each { x,y -> addPoint(h, x, y) }
                headless(h, ['ADIM=IzGaRa,HARITA','yontem=NOKTA','cap=0.08','satir=1-2','sutun=1-2',
                             'SIRA=' + order, 'harita=' + csv.absolutePath])
                def cores = h.getTMAGrid().getTMACoreList()
                assert cores.collect { [it.getROI().getCentroidX(), it.getROI().getCentroidY()] } ==
                    [[100d,100d],[200d,100d],[100d,200d],[200d,200d]]
                assert cores.collect { it.getCaseID() } == expected
            }
        } finally { csv.delete() }
    }

    void testHeadlessKeepAndAmbiguousArgumentsCannotReplaceGrid() {
        def h = gridHierarchy()
        def grid = h.getTMAGrid()
        def core = grid.getTMACore('A-1')
        core.setCaseID('Preserve-Id')
        core.getMeasurementList().put('Test', 17d)
        addPoint(h, 100, 100)
        def create = ['adim=izgara','yontem=nokta','cap=0.08','satir=X','sutun=1']
        assert headless(h, create + ['izgara=KORU']).contains('Izgara korundu.')
        assert h.getTMAGrid().is(grid)
        for (def options : [['izgara=koru','IZGARA=degistir'], ['izgara=degistir','SIRA'], ['izgara=degistir','sira=']]) {
            assert headless(h, create + options).contains('anahtar=değer')
            assert h.getTMAGrid().is(grid)
        }
        assert core.getCaseID() == 'Preserve-Id' && core.getMeasurementList().get('Test') == 17d
        headless(h, create + ['izgara=DeGiStIr'])
        assert h.getTMAGrid().getTMACoreList()*.name == ['X-1']
    }

    void testGridFromPointsRefusesDuplicatesAndEmpty() {
        def call = "gridFromPoints(pts, 100d, ['A'], ['1', '2', '3'], true)"
        def dup = pure([pts: [[100, 100, false], [130, 110, true], [300, 100, false]]], call)
        assert dup.error == 'duplicate' && dup.pairs.size() == 1
        assert pure([pts: []], call).error == 'empty'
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

    void testMapReportsBothDirectionsWithoutLeakingCaseIdsOrTruncatingNames() {
        def rows = ['A-1': 'PRIVATE', 'A-2': 'PRIVATE']
        (1..12).each { rows["X-$it".toString()] = 'PRIVATE' }
        def grid = ['A-1': null, 'A-2': 'ORIGINAL', 'A-3': null]
        def result = run([rows: rows, grid: grid], ['planCaseIds', 'mapDifferences', 'mapSummary'], '''
def plan = planCaseIds(rows, grid, 'bos')
[plan, mapDifferences(plan), mapSummary(plan)]
''')
        def plan = result[0]
        assert plan.write == ['A-1': 'PRIVATE'] && plan.conflicts == ['A-2']
        assert plan.gridOnly == ['A-3'] && plan.fileOnly == (1..12).collect { "X-$it".toString() }
        assert result[1].contains('(12)') && result[1].contains('X-12') && result[1].contains('(1) · A-3')
        assert result[2].contains('14') && plan.matched == 2
        assert !(result[1] + result[2]).contains('PRIVATE')
    }

    void testRejectMalformedAndOutOfRangeOptionsBeforeAnyStep() {
        def dir = File.createTempDir()
        try {
            def h = gridHierarchy()
            def execute = headlessRunner(h)
            def f = new File(dir, 'Map.csv')
            f.setText('core,case\nA-1,Changed\n', 'UTF-8')
            def valid = ['adim=harita', 'harita=' + f.path]
            ['invalid', '=1', 'cap=', 'adim=harita', 'HARITA=duplicate', 'izgara=maybe', 'unknown=1',
             'yogunluk=1.5', 'yogunluk=NaN', 'yogunluk=-1', 'yogunluk=101', 'yogunluk=2147483648',
             'olcek=NaN', 'olcek=Infinity', 'olcek=50.5', 'olcek=49', 'olcek=151', 'satir=A-',
             'sutun=1-2-3', 'satir=B B', 'cap=0', 'cap=1e999', 'cozunurluk=0', 'kenar=-1',
             'doku=NaN', 'dab=4oops', 'hata=100', 'esik=oner'].each { option ->
                assert execute(valid + option).contains('hiçbir şey yazılmadı') : option
                assert h.getTMAGrid().getTMACore('A-1').getCaseID() == null : option
            }
            ['harita,', 'harita,,aktar', 'harita,Harita', 'harita,bad'].each { phases ->
                assert execute(['adim=' + phases, 'harita=' + f.path]).contains('hiçbir şey yazılmadı')
            }
            ['A-3', 'UNKNOWN'].each { control ->
                def command = ['adim=harita,olcum', 'harita=' + f.path, 'esik=ONER', 'kontrol=' + control]
                assert execute(command).contains('hiçbir şey yazılmadı')
            }
            assert h.getTMAGrid().getTMACore('A-1').getCaseID() == null
            def firstGrid = ['adim=izgara,harita', 'izgara=degistir', 'cap=1']
            assert execute(firstGrid).contains('harita=<dosya>')
            assert execute(firstGrid + ['harita=' + new File(dir, 'none').path]).contains('okunamadı')
            f.setText('core,case\nA-1,Changed\nA-2\n', 'UTF-8')
            assert execute(firstGrid + ['harita=' + f.path]).contains('Sütun sayısını')
        } finally { dir.deleteDir() }
    }

    void testNormalizeChoicesWithoutChangingLabelsPathsOrExistingGrid() {
        def dir = File.createTempDir()
        try {
            def h = gridHierarchy()
            def original = h.getTMAGrid()
            original.getTMACore('A-1').setCaseID('First')
            original.getTMACore('A-1').getMeasurementList().put('Retain', 123d)
            def f = new File(dir, 'Mixed=Case.csv')
            f.setText('core,case\nA-1,Replacement\nA-2,NewId\nEXTRA,Fiction\n', 'UTF-8')
            def seen = []
            def execute = headlessRunner(h, [runDearrayer: { d, cap, rows, cols, order, density, bounds ->
                seen << [rows, cols, order, density, bounds]
                [ok: true, msg: 'dearray']
            }])
            def output = execute(['ADIM=IZGARA,HARITA', 'IZGARA=KORU', 'cap=1', 'OLGU=BoS', 'harita=' + f.path])
            assert output.contains('Izgara korundu.') && output.contains('(1) · EXTRA') && output.contains('(1) · A-3')
            assert original.is(h.getTMAGrid()) && original.getTMACore('A-1').getCaseID() == 'First'
            assert original.getTMACore('A-1').getMeasurementList().get('Retain') == 123d
            assert original.getTMACore('A-2').getCaseID() == 'NewId'
            assert execute(['adim=izgara', 'izgara=KORU']).contains('Izgara korundu.')
            execute(['adim=harita', 'olgu=USTUNE', 'harita=' + f.path])
            assert original.getTMACore('A-1').getCaseID() == 'Replacement'
            execute(['adim=izgara', 'izgara=DEGISTIR', 'yontem=DEARRAY', 'cap=1', 'sira=SATIR',
                     'satir=A-C', 'sutun=01 03', 'yogunluk=0', 'olcek=150'])
            assert seen == [['A-C', '01 03', true, 0, 150]]
        } finally { dir.deleteDir() }
    }

    void testTwoSameSecondExportsPreserveAllThreeOriginalFiles() {
        def dir = File.createTempDir()
        try {
            def h = gridHierarchy()
            measure(h, 'add')
            def server = new Expando(getMetadata: { new Expando(getName: { 'Synthetic' }) })
            def image = new Expando(getHierarchy: { h }, getServer: { server }, getColorDeconvolutionStains: { null })
            def project = new Expando(getPath: { new File(dir, 'synthetic.qpproj').toPath() })
            def vars = [QP: new Expando(getProject: { project }), imageData: image, workshopText: { k, f -> f },
                        now: java.time.LocalDateTime.of(2026, 12, 15, 11, 20, 30)]
            def source = SafetyRegressionTest.source(FILE)
            def imports = source.readLines().findAll { it.startsWith('import java.') }.join('\n')
            def helpers = ['gridCores', 'measName', 'fmt', 'exportAll'].collect { SafetyRegressionTest.closure(FILE, it) }.join('\n')
            def script = SafetyRegressionTest.shell(vars).parse(imports + '\n' + CONSTANTS +
                    "\ndef NO_CASE = '(olgu yok)'\n" + helpers + '\nexportAll(imageData, [1], now)')
            def first = script.run().dir
            assert first.name == '2026-12-15_112030'
            assert (first.list() as Set) == ['tma_kor_olcum.tsv', 'tma_olgu_ozet.tsv', 'tma_parametreler.json'].toSet()
            first.listFiles().each { it.append('preserve', 'UTF-8') }
            def second = script.run().dir
            assert first != second && second.name.startsWith(first.name + '-')
            assert (first.list() as Set) == (second.list() as Set)
            assert first.listFiles().every { it.getText('UTF-8').endsWith('preserve') }
            assert second.listFiles().every { it.length() > 0 && !it.getText('UTF-8').endsWith('preserve') }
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
        int guard = hl.indexOf("if (am.izgara == null) { stop(")
        assert guard >= 0 && guard < hl.indexOf('buildGridFromPoints(imageData, cap, am.satir, am.sutun,')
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
