package io.github.sbalci.qupath.workshop

import com.google.gson.Gson
import groovy.test.GroovyTestCase
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

/** Classifier metrics helper (yardimci-siniflandirici-olcutleri.groovy) and WorkshopClassifierMetrics.
 *
 * The calculation exists twice on purpose: a Java class for extension code and a closure inside the
 * script, so that the script also runs from Automate > Project scripts without the extension. This
 * test pins the two together: same hand-computed cases, same scikit-learn oracle, and field-by-field
 * agreement on random inputs. Runs the production closures; no GUI, no image, no slide.
 *
 * Owner decision 2026-12-12: "collapse onto one class" needs BOTH a concentrated prediction
 * (top predicted class >= 95 %) AND a balanced accuracy within 0.02 of 1/K. A perfect classifier on a
 * 96/4 cohort is therefore not flagged, and chance-level predictions that are spread over the classes
 * get the separate "near chance" note.
 */
class ClassifierMetricsTest extends GroovyTestCase {
    static final String FILE = 'yardimci-siniflandirici-olcutleri.groovy'

    static final String CONSTANTS = '''
def COLLAPSE_SHARE = 0.95d
def CHANCE_MARGIN  = 0.02d
def MAX_CLASSES    = 200
'''
    static final List PARSE = ['splitDelimited', 'parseManifest']
    static final List DETECT = ['truthFromAncestors', 'detectionLabels']
    static final List REPORT = ['classifierMetrics', 'ratioText', 'formatReport']

    static def run(Map vars = [:], List names, String tail) {
        def all = [workshopText: { String k, String f -> f }] + vars
        String code = CONSTANTS + names.collect { SafetyRegressionTest.closure(FILE, it) }.join('\n')
        SafetyRegressionTest.shell(all).evaluate(code + '\n' + tail)
    }

    private static Closure cachedMetrics

    static Map groovyMetrics(List truth, List predicted) {
        if (cachedMetrics == null) cachedMetrics = run([:], ['classifierMetrics'], 'classifierMetrics') as Closure
        cachedMetrics.call(truth, predicted) as Map
    }

    static Map javaMetrics(List truth, List predicted) {
        def s = WorkshopClassifierMetrics.evaluate(truth as List<String>, predicted as List<String>)
        [total: s.total(), numClasses: s.numClasses(), accuracy: s.accuracy(), majorityBaseline: s.majorityBaseline(),
         majorityClass: s.majorityClass(), balancedAccuracy: s.balancedAccuracy(), randomBaseline: s.randomBaseline(),
         macroF1: s.macroF1(), mcc: s.mcc(), dominantPredictedClass: s.dominantPredictedClass(),
         dominantPredictedShare: s.dominantPredictedShare(), collapsedToSingleClass: s.collapsedToSingleClass(),
         nearChance: s.nearChance(), predictedOnlyClasses: s.predictedOnlyClasses(),
         perClass: s.perClass().collect {
             [name: it.name(), truthCount: it.truthCount(), predictedCount: it.predictedCount(),
              truePositives: it.truePositives(), recall: it.recall(), precision: it.precision(), f1: it.f1()]
         }]
    }

    static List both(List truth, List predicted) { [javaMetrics(truth, predicted), groovyMetrics(truth, predicted)] }

    static boolean near(a, b, double eps = 1e-9d) {
        double x = a as double, y = b as double
        (Double.isNaN(x) && Double.isNaN(y)) || Math.abs(x - y) <= eps
    }

    static final List SCALARS = ['accuracy', 'majorityBaseline', 'balancedAccuracy', 'randomBaseline', 'macroF1', 'mcc',
                                 'dominantPredictedShare']

    static void assertEquivalent(Map j, Map g, String where) {
        assert (j.total as long) == (g.total as long) && (j.numClasses as long) == (g.numClasses as long) : where
        SCALARS.each { key -> assert near(j[key], g[key], 1e-12d) : "$where: $key java=${j[key]} groovy=${g[key]}" }
        assert j.majorityClass == g.majorityClass && j.dominantPredictedClass == g.dominantPredictedClass : where
        assert j.collapsedToSingleClass == g.collapsedToSingleClass && j.nearChance == g.nearChance : where
        assert (j.predictedOnlyClasses as List) == (g.predictedOnlyClasses as List) : where
        assert j.perClass.size() == g.perClass.size() : where
        j.perClass.eachWithIndex { row, i ->
            def other = g.perClass[i]
            assert row.name == other.name : where
            ['truthCount', 'predictedCount', 'truePositives'].each { key -> assert (row[key] as long) == (other[key] as long) : "$where: $key" }
            ['recall', 'precision', 'f1'].each { key -> assert near(row[key], other[key], 1e-12d) : "$where: ${row.name} $key" }
        }
    }

    // The constants copied above must match production and the Java class, or every test here is void.
    void testConstantsMatchProductionAndJava() {
        String s = SafetyRegressionTest.source(FILE)
        CONSTANTS.readLines().findAll { it.trim() }.each { assert s.contains(it) : "drifted: $it" }
        assert WorkshopClassifierMetrics.COLLAPSE_SHARE == 0.95d
        assert WorkshopClassifierMetrics.CHANCE_MARGIN == 0.02d
    }

    void testAllMajorityPredictionOnSkewedCohortIsCollapse() {
        def truth = ['IDC'] * 90 + ['ILC'] * 5 + ['Other'] * 5
        def pred = ['IDC'] * 100
        both(truth, pred).each { m ->
            assert m.total == 100 && m.numClasses == 3
            assert near(m.accuracy, 0.90d) && near(m.majorityBaseline, 0.90d)
            assert near(m.balancedAccuracy, 1d / 3d) && near(m.randomBaseline, 1d / 3d)
            assert near(m.macroF1, (180d / 190d) / 3d)
            assert near(m.mcc, 0d)
            assert m.majorityClass == 'IDC' && m.dominantPredictedClass == 'IDC' && near(m.dominantPredictedShare, 1d)
            assert m.collapsedToSingleClass && m.nearChance
            def idc = m.perClass.find { it.name == 'IDC' }, ilc = m.perClass.find { it.name == 'ILC' }
            assert idc.truthCount == 90 && idc.predictedCount == 100 && idc.truePositives == 90
            assert near(idc.recall, 1d) && near(idc.precision, 0.9d)
            assert near(ilc.recall, 0d) && Double.isNaN(ilc.precision as double) && near(ilc.f1, 0d)
        }
    }

    void testBalancedBinaryCaseHasNoFlag() {
        def truth = ['A', 'A', 'A', 'A', 'B', 'B', 'B', 'B']
        def pred  = ['A', 'A', 'A', 'B', 'A', 'B', 'B', 'B']
        both(truth, pred).each { m ->
            assert near(m.accuracy, 0.75d) && near(m.balancedAccuracy, 0.75d) && near(m.mcc, 0.50d)
            assert near(m.macroF1, 0.75d) && near(m.majorityBaseline, 0.5d)
            assert !m.collapsedToSingleClass && !m.nearChance
        }
    }

    // The pasted rule (top share >= 0.95 OR near chance) flagged this case; the cohort itself is 96 % A.
    void testPerfectClassifierOnSkewedCohortIsNotFlagged() {
        def truth = ['A'] * 96 + ['B'] * 4
        both(truth, new ArrayList(truth)).each { m ->
            assert near(m.accuracy, 1d) && near(m.balancedAccuracy, 1d) && near(m.mcc, 1d) && near(m.macroF1, 1d)
            assert near(m.dominantPredictedShare, 0.96d) && near(m.majorityBaseline, 0.96d)
            assert !m.collapsedToSingleClass && !m.nearChance
        }
    }

    void testChanceLevelSpreadPredictionsAreNearChanceNotCollapse() {
        both(['A', 'A', 'B', 'B'], ['A', 'B', 'A', 'B']).each { m ->
            assert near(m.balancedAccuracy, 0.5d) && near(m.mcc, 0d) && near(m.dominantPredictedShare, 0.5d)
            assert m.nearChance && !m.collapsedToSingleClass
        }
    }

    // Concentrated, but the minority class is still found often enough: numbers speak, no flag.
    void testConcentratedPredictionsAboveChanceAreNotFlagged() {
        def truth = ['A'] * 90 + ['B'] * 10
        def pred = ['A'] * 90 + ['A'] * 6 + ['B'] * 4
        both(truth, pred).each { m ->
            assert near(m.dominantPredictedShare, 0.96d) && near(m.accuracy, 0.94d) && near(m.balancedAccuracy, 0.70d)
            assert !m.collapsedToSingleClass && !m.nearChance
        }
    }

    void testCollapseOntoAMinorityClassIsStillCollapse() {
        both(['A'] * 90 + ['B'] * 10, ['B'] * 100).each { m ->
            assert near(m.accuracy, 0.10d) && near(m.balancedAccuracy, 0.5d)
            assert m.majorityClass == 'A' && m.dominantPredictedClass == 'B'
            assert m.collapsedToSingleClass && m.nearChance
        }
    }

    // A class that only the predictions contain is an error for every row it takes, but it is not one of the K classes.
    void testPredictedOnlyClassIsAnErrorButNotATruthClass() {
        both(['A', 'A', 'B', 'B'], ['A', 'C', 'B', 'B']).each { m ->
            assert m.numClasses == 2 && (m.predictedOnlyClasses as List) == ['C']
            assert near(m.accuracy, 0.75d) && near(m.balancedAccuracy, 0.75d) && near(m.randomBaseline, 0.5d)
            assert near(m.macroF1, ((2d / 3d) + 1d) / 2d)
            def c = m.perClass.find { it.name == 'C' }
            assert c.truthCount == 0 && c.predictedCount == 1 && Double.isNaN(c.recall as double) && near(c.precision, 0d)
            assert m.perClass*.name == ['A', 'B', 'C']
        }
    }

    void testSingleTruthClassRaisesNoFlag() {
        both(['A', 'A', 'A'], ['A', 'B', 'A']).each { m ->
            assert m.numClasses == 1 && near(m.randomBaseline, 1d) && near(m.mcc, 0d)
            assert near(m.accuracy, 2d / 3d) && near(m.balancedAccuracy, 2d / 3d)
            assert !m.collapsedToSingleClass && !m.nearChance
        }
    }

    void testRejectsEmptyUnequalAndNullLabels() {
        [ClassifierMetricsTest.&javaMetrics, ClassifierMetricsTest.&groovyMetrics].each { impl ->
            shouldFail(IllegalArgumentException) { impl([], []) }
            shouldFail(IllegalArgumentException) { impl(['A'], ['A', 'B']) }
            shouldFail(IllegalArgumentException) { impl(['A', null], ['A', 'B']) }
            shouldFail(IllegalArgumentException) { impl(['A', 'B'], ['A', null]) }
            shouldFail(IllegalArgumentException) { impl(null, ['A']) }
        }
    }

    // 60,000 x 60,000 does not fit in an int: catches int arithmetic in either implementation.
    void testCountsBeyondTheIntSquareLimitDoNotOverflow() {
        def truth = Collections.nCopies(60000, 'A') + Collections.nCopies(40000, 'B')
        def pred = Collections.nCopies(54000, 'A') + Collections.nCopies(6000, 'B') +
                   Collections.nCopies(8000, 'A') + Collections.nCopies(32000, 'B')
        double expected = (54000d * 32000d - 8000d * 6000d) / Math.sqrt(62000d * 60000d * 40000d * 38000d)
        both(truth, pred).each { m ->
            assert near(m.mcc, expected) && near(m.accuracy, 0.86d)
            assert near(m.balancedAccuracy, (0.9d + 0.8d) / 2d)
        }
    }

    void testJavaAndGroovyImplementationsAgreeOnRandomInputs() {
        def rnd = new Random(20261212L)
        int flagged = 0, withExtra = 0
        300.times { int round ->
            int k = 1 + rnd.nextInt(6)
            int n = 1 + rnd.nextInt(400)
            def labels = (0..<k).collect { 'C' + it }
            double skew = rnd.nextDouble() * 3d
            def weights = (0..<k).collect { Math.pow(1d / (it + 1), skew) }
            double total = weights.sum() as double
            def draw = {
                double u = rnd.nextDouble() * total
                int i = 0
                while (i < k - 1 && u > (weights[i] as double)) { u -= (weights[i] as double); i++ }
                labels[i]
            }
            double errorRate = rnd.nextDouble()
            boolean extra = rnd.nextInt(4) == 0
            boolean oneClass = rnd.nextInt(10) == 0
            def truth = [], pred = []
            n.times {
                String t = draw()
                String p = oneClass ? labels[0] : (rnd.nextDouble() < errorRate ? (extra && rnd.nextInt(5) == 0 ? 'ZZ' : draw()) : t)
                truth << t; pred << p
            }
            def j = javaMetrics(truth, pred), g = groovyMetrics(truth, pred)
            assertEquivalent(j, g, "round $round (k=$k, n=$n)")
            if (j.collapsedToSingleClass || j.nearChance) flagged++
            if (!(j.predictedOnlyClasses as List).isEmpty()) withExtra++
        }
        // The random set must actually reach the flag and the predicted-only branches.
        assert flagged >= 20 && withExtra >= 20
    }

    // Independent oracle: scikit-learn, see tools/build-classifier-metrics-oracle.py.
    void testBothImplementationsMatchScikitLearnOracle() {
        def oracle = new Gson().fromJson(getClass().getResource('/classifier-metrics-oracle.json').getText('UTF-8'), Map)
        assert oracle.cases.size() >= 40
        oracle.cases.eachWithIndex { c, i ->
            both(c.truth as List, c.predicted as List).eachWithIndex { m, which ->
                String where = "oracle case $i (${which == 0 ? 'java' : 'groovy'})"
                assert near(m.accuracy, c.accuracy) : where
                assert near(m.balancedAccuracy, c.balanced_accuracy) : where
                assert near(m.macroF1, c.macro_f1) : where
                assert near(m.mcc, c.mcc) : where
            }
        }
    }

    void testManifestCommaWithBomQuotesAndMissingValues() {
        String text = '\uFEFFid,truth,predicted\n1,A,A\n2,"B, with comma","B, with comma"\n3,A,"say ""x"""\n\n' +
                      '4,NA,A\n5,,B\n6,A\n7, A , "B" \n'
        def r = run([txt: text], PARSE, "parseManifest(txt, 'truth', 'predicted')")
        assert r.error == null && r.separator == ','
        assert r.headers == ['id', 'truth', 'predicted']
        assert r.truth == ['A', 'B, with comma', 'A', 'A']
        assert r.predicted == ['A', 'B, with comma', 'say "x"', 'B']
        assert r.rows == 7 && r.skippedMissing == 2 && r.skippedShort == 1
    }

    void testManifestSemicolonTabAndWindowsLineEndings() {
        def semi = run([txt: 'truth;predicted;path\r\nA;B;C:\\x,y\r\nB;B;z\r\n'], PARSE, "parseManifest(txt, 'truth', 'predicted')")
        assert semi.separator == ';' && semi.truth == ['A', 'B'] && semi.predicted == ['B', 'B']
        def tab = run([txt: 'slide\tgercek\ttahmin\ns1\tTümör\tStroma\ns2\tStroma\tStroma\n'], PARSE, "parseManifest(txt, 'gercek', 'tahmin')")
        assert tab.separator == '\t' && tab.truth == ['Tümör', 'Stroma'] && tab.predicted == ['Stroma', 'Stroma']
    }

    void testManifestErrorsAreReportedNotGuessed() {
        def missing = run([txt: 'a,b\n1,2\n'], PARSE, "parseManifest(txt, 'truth', 'predicted')")
        assert missing.error == 'columns' && missing.headers == ['a', 'b'] && missing.truth.isEmpty()
        def quote = run([txt: 'truth,predicted\nA,"B\nC,D\n'], PARSE, "parseManifest(txt, 'truth', 'predicted')")
        assert quote.error == 'quote' && quote.errorLine == 2
        assert run([txt: '  \n\n'], PARSE, "parseManifest(txt, 'truth', 'predicted')").error == 'empty'
        assert run([txt: null], PARSE, "parseManifest(txt, 'truth', 'predicted')").error == 'empty'
        def headerOnly = run([txt: 'truth,predicted\n'], PARSE, "parseManifest(txt, 'truth', 'predicted')")
        assert headerOnly.error == null && headerOnly.truth.isEmpty() && headerOnly.rows == 0
    }

    // Excel on a Turkish Windows saves "CSV" as windows-1254 and "Unicode Text" as UTF-16 with a BOM.
    // Strict UTF-8 first; a file that is not valid UTF-8 is read as windows-1254 and the report says so.
    void testManifestBytesAreDecodedAsUtf8ThenUtf16ThenWindows1254() {
        def decode = { byte[] b -> run([b: b], ['decodeManifest'], 'decodeManifest(b)') }
        def utf8 = decode('truth,predicted\nTümör,Tümör\n'.getBytes('UTF-8'))
        assert utf8.charset == 'UTF-8' && utf8.text == 'truth,predicted\nTümör,Tümör\n'
        def ansi = decode('truth;predicted\r\nTümör;Tümör\r\nİğne;Şiş\r\n'.getBytes('windows-1254'))
        assert ansi.charset == 'windows-1254' && ansi.text.contains('Tümör;Tümör') && ansi.text.contains('İğne;Şiş')
        byte[] bom = [0xFF, 0xFE] as byte[]
        byte[] utf16 = [*bom, *'truth\tpredicted\nTümör\tStroma\n'.getBytes('UTF-16LE')] as byte[]
        def wide = decode(utf16)
        assert wide.charset == 'UTF-16LE'
        def parsed = run([txt: wide.text], PARSE, "parseManifest(txt, 'truth', 'predicted')")
        assert parsed.error == null && parsed.truth == ['Tümör'] && parsed.predicted == ['Stroma']
        assert decode('truth,predicted\nA,B\n'.getBytes('US-ASCII')).charset == 'UTF-8'
        assert decode(new byte[0]).text == ''
    }

    static def roi() { ROIs.createRectangleROI(0, 0, 5, 5, ImagePlane.getDefaultPlane()) }
    static def det(String cls) {
        def d = PathObjects.createDetectionObject(roi())
        if (cls != null) d.setPathClass(PathClass.fromString(cls))
        d
    }
    static def ann(String cls) {
        def a = PathObjects.createAnnotationObject(roi())
        if (cls != null) a.setPathClass(PathClass.fromString(cls))
        a
    }

    void testTruthComesFromNearestClassifiedAnnotationAncestor() {
        def tumor = ann('Tumor'), inner = ann(null), stroma = ann('Stroma'), bare = ann(null)
        def d1 = det('Tumor'), d2 = det('Stroma'), d3 = det('Tumor: Positive'), d4 = det(null), d5 = det('Tumor'), d6 = det('Stroma')
        def cell = det('Tumor'), spot = det('Spot')
        tumor.addChildObject(d1); tumor.addChildObject(inner); inner.addChildObject(d2); inner.addChildObject(d3)
        tumor.addChildObject(d4)                       // no predicted class
        stroma.addChildObject(d5)
        bare.addChildObject(d6)                        // no classified annotation above it
        stroma.addChildObject(cell); cell.addChildObject(spot)   // a detection inside a detection: the cell is not the truth
        def r = run([ds: [d1, d2, d3, d4, d5, d6, spot]], DETECT, 'detectionLabels(ds, null)')
        assert r.truth == ['Tumor', 'Tumor', 'Tumor', 'Stroma', 'Stroma']
        assert r.predicted == ['Tumor', 'Stroma', 'Tumor: Positive', 'Tumor', 'Spot']
        assert r.skippedNoPrediction == 1 && r.skippedNoTruth == 1
    }

    void testTruthFromMetadataKeyIgnoresAnnotations() {
        def tumor = ann('Tumor')
        def d1 = det('Tumor'), d2 = det('Tumor'), d3 = det('Stroma')
        [d1, d2, d3].each { tumor.addChildObject(it) }
        d1.getMetadata().put('gercek', 'Stroma')
        d2.getMetadata().put('gercek', '   ')
        def r = run([ds: [d1, d2, d3]], DETECT, "detectionLabels(ds, 'gercek')")
        assert r.truth == ['Stroma'] && r.predicted == ['Tumor']
        assert r.skippedNoTruth == 2 && r.skippedNoPrediction == 0
    }

    static String report(List truth, List pred) {
        run([t: truth, p: pred], REPORT, "formatReport(classifierMetrics(t, p), ['Kaynak: sınama'])") as String
    }

    void testReportWarnsOnCollapseAndOnChanceButNotOnPerfectSkewedCohort() {
        def collapse = report(['IDC'] * 90 + ['ILC'] * 5 + ['Other'] * 5, ['IDC'] * 100)
        assert collapse.contains('TEK SINIFA ÇÖKME') && !collapse.contains('ŞANS DÜZEYİ')
        assert collapse.contains('Kaynak: sınama')
        def perfect = report(['A'] * 96 + ['B'] * 4, ['A'] * 96 + ['B'] * 4)
        assert !perfect.contains('TEK SINIFA ÇÖKME') && !perfect.contains('ŞANS DÜZEYİ')
        def chance = report(['A', 'A', 'B', 'B'], ['A', 'B', 'A', 'B'])
        assert chance.contains('ŞANS DÜZEYİ') && !chance.contains('TEK SINIFA ÇÖKME')
        def single = report(['A', 'A', 'A'], ['A', 'B', 'A'])
        assert single.contains('tek sınıf var') && !single.contains('TEK SINIFA ÇÖKME') && !single.contains('ŞANS DÜZEYİ')
        [collapse, perfect, chance, single].each { assert it.contains('⚠️ Yalnızca araştırma/eğitim amaçlı ölçüm üretir.') }
    }

    void testReportNamesPredictedOnlyClassesAndUndefinedCells() {
        def r = report(['Tumor', 'Tumor', 'Stroma', 'Stroma'], ['Tumor', 'Tumor: Positive', 'Stroma', 'Stroma'])
        assert r.contains('Yalnızca tahminlerde görülen sınıflar') && r.contains('Tumor: Positive')
        assert r.readLines().any { it.contains('Tumor: Positive') && it.contains('—') }   // recall is undefined, not zero
        assert !report(['A', 'B'], ['A', 'B']).contains('Yalnızca tahminlerde görülen sınıflar')
    }

    // Software output keeps the decimal point on a Turkish-locale JVM.
    void testReportKeepsDecimalPointOnTurkishLocale() {
        def previous = Locale.getDefault()
        try {
            Locale.setDefault(new Locale('tr', 'TR'))
            def r = report(['IDC'] * 90 + ['ILC'] * 5 + ['Other'] * 5, ['IDC'] * 100)
            assert r.contains('0.9000') && r.contains('0.3333') && !r.contains('0,9000')
        } finally { Locale.setDefault(previous) }
    }

    // The same format calls run with the English bundle: every pattern must render, carry the same numbers,
    // and leave no Turkish fallback behind. The Turkish rendering is the control for the letter check.
    void testEnglishBundleRendersEveryReportBranch() {
        def turkishLetters = /[ığşçöüİĞŞÇÖÜ]/
        def render = { boolean english, List t, List p ->
            run([t: t, p: p, workshopText: { String k, String f -> WorkshopI18n.t(k, english) }], REPORT,
                "formatReport(classifierMetrics(t, p), ['Source: test'])") as String
        }
        def collapse = render(true, ['IDC'] * 90 + ['ILC'] * 5 + ['Other'] * 5, ['IDC'] * 100)
        assert collapse.contains('COLLAPSE ONTO ONE CLASS: 100.0% of the predictions are "IDC"')
        assert collapse.contains('is at most 0.02 above the random baseline (1/K)')
        assert collapse.contains('0.9000') && collapse.contains('0.3333') && collapse.contains('IDC (90.0%)')
        assert collapse.contains('at least 95% of the predictions fall in one class')
        def chance = render(true, ['A', 'A', 'B', 'B'], ['A', 'B', 'A', 'B'])
        assert chance.contains('NEAR CHANCE') && chance.contains('has 50.0%.') && !chance.contains('COLLAPSE ONTO ONE CLASS')
        def clean = render(true, ['A'] * 96 + ['B'] * 4, ['A'] * 96 + ['B'] * 4)
        assert clean.contains('No screening flag') && !clean.contains('NEAR CHANCE') && !clean.contains('COLLAPSE ONTO ONE CLASS')
        def single = render(true, ['A', 'A', 'A'], ['A', 'B', 'A'])
        assert single.contains('Screening was not applied') && single.contains('Classes that occur only in the predictions: B')
        [collapse, chance, clean, single].each { text ->
            assert !(text =~ turkishLetters) : 'Turkish text left in the English report'
            assert !text.contains('script.') : 'unresolved key in the English report'
            assert text.contains('Produces measurements for research/teaching only.')
        }
        // Control: the same check does find Turkish letters in the Turkish rendering, and the numbers agree.
        def turkish = render(false, ['IDC'] * 90 + ['ILC'] * 5 + ['Other'] * 5, ['IDC'] * 100)
        assert turkish =~ turkishLetters
        assert turkish.contains('TEK SINIFA ÇÖKME') && turkish.contains('0.9000') && turkish.contains('IDC (%90.0)')
        assert turkish.readLines().size() == collapse.readLines().size()
    }

    // Read-only helper: nothing in the source may create, change, delete or save.
    void testScriptNeverWritesToTheImageOrProject() {
        String s = SafetyRegressionTest.source(FILE)
        ['addObject', 'removeObject', 'setPathClass', 'saveImageData', 'writeImageData', 'fireHierarchyUpdate',
         'getMeasurementList', 'getMeasurements', 'setName(', 'setLocked(', 'getMetadata().put', 'syncChanges',
         'clearDetections', 'setText(', '.delete(', 'deleteDir', 'withWriter', 'newWriter', 'FileOutputStream'].each {
            assert !s.contains(it) : "read-only helper contains $it"
        }
    }

    // Source order: an unknown or misplaced headless key stops the run before any data is read.
    void testHeadlessFailsClosedBeforeReadingAnything() {
        String s = SafetyRegressionTest.source(FILE)
        assert s.contains("def KNOWN = ['dosya', 'gercek', 'tahmin', 'anahtar']")
        int unknown = s.indexOf("'HATA: bilinmeyen anahtar: %s.'")
        int readFile = s.indexOf('parseManifest(manifestText')
        int readDetections = s.indexOf('detectionLabels(dets')
        assert unknown > 0 && readFile > unknown && readDetections > unknown
        int misplaced = s.indexOf("am.dosya != null && am.anahtar != null")
        assert misplaced > unknown && misplaced < readFile
    }
}
