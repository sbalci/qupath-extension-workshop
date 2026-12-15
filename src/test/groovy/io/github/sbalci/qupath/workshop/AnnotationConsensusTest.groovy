package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.objects.hierarchy.PathObjectHierarchy
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

/** Real QuPath annotations, hierarchy and JTS operations. Only the GUI and current image are stubbed. */
class AnnotationConsensusTest extends GroovyTestCase {
    private static final String OWNER = 'atolye.consensus.owner'
    private static final String COMMON = 'Tam Uzlaşı (Kesişim)'
    private static final String DIFFERENCE = 'Uyuşmazlık (Fark)'
    private static final ImagePlane PLANE = ImagePlane.getPlane(2, 3)

    private static Class headlessProgram() {
        String source = SafetyRegressionTest.source('yardimci-anotasyon-konsensus.groovy')
        String imports = source.readLines().findAll {
            it.startsWith('import ') && !it.contains('qupath.fx.') && !it.contains('qupath.lib.scripting.')
        }.join('\n')
        int start = source.indexOf('String BASE_CONSENSUS')
        int end = source.indexOf('// Resolve extension UI language', start)
        assert start >= 0 && end > start
        String program = source.substring(start, end)
        // The test runtime has qupath-core but no JavaFX. Stub constructors
        // inside the unreachable GUI picker while retaining the headless path.
        program = program.replaceAll(/new javafx\.[\w.]+\(/, 'new Expando(')
        new GroovyClassLoader(AnnotationConsensusTest.classLoader).parseClass(imports + '\n' + program)
    }

    private static String execute(PathObjectHierarchy tree, String... args) {
        def calibration = new Expando(getPixelWidthMicrons: { 0.5d }, getPixelHeightMicrons: { 1d })
        def server = new Expando(getPixelCalibration: { calibration })
        def image = new Expando(getHierarchy: { tree }, getServer: { server })
        def qp = new Expando(getCurrentImageData: { image }, getAnnotationObjects: { tree.getAnnotationObjects() })
        def report = new StringWriter()
        // Legacy JARs predate this script. Resolve it inside each named test so
        // a missing resource cannot collapse the suite into a class init error.
        Script script = (Script) headlessProgram().getDeclaredConstructor().newInstance()
        script.binding = new Binding([
            QP: qp, isHeadless: true, args: args, out: new PrintWriter(report, true),
            showResultWindow: { title, body -> report << body },
            workshopText: { key, fallback -> fallback }
        ])
        script.run()
        report.toString()
    }

    private static def rectangle(String observer, double x, double width = 10d, ImagePlane plane = PLANE) {
        PathObjects.createAnnotationObject(ROIs.createRectangleROI(x, 0, width, 10, plane),
            PathClass.fromString(observer))
    }

    private static def owned(PathObjectHierarchy tree) {
        tree.getAnnotationObjects().findAll { it.getMetadata().get(OWNER) }
    }

    private static Map snapshot(PathObjectHierarchy tree) {
        tree.getAnnotationObjects().collectEntries {
            [(it.getID()): [it.name, it.pathClass, it.getROI(), new LinkedHashMap(it.getMetadata()),
                             new LinkedHashMap(it.getMeasurements())]]
        }
    }

    void testReportUnionsEachObserverFirstAndNeverWrites() {
        def tree = new PathObjectHierarchy()
        // Two overlapping pieces for A form a 10 x 10 rectangle, not 120 px².
        tree.addObjects([rectangle('A', 0, 7), rectangle('A', 5, 5), rectangle('B', 5), rectangle('C', 2)])
        def before = snapshot(tree)
        String report = execute(tree, 'rapor=evet')
        assert snapshot(tree) == before
        // Pixel area is 0.5 µm². The three-way intersection is 25, union 75 and difference 50.
        assert report =~ /A\s+B\s+0\.500\s+0\.333\s+25\.0/
        assert report =~ /A\s+C\s+0\.800\s+0\.667\s+40\.0/
        assert report =~ /B\s+C\s+0\.700\s+0\.538\s+35\.0/
        assert report.contains('25.0 µm²') && report.contains('75.0 µm²') && report.contains('50.0 µm²')
    }

    void testDefaultCreatesOwnedRegionsOnInputPlaneAndRequiresExplicitRepeatMode() {
        def tree = new PathObjectHierarchy()
        tree.addObjects([rectangle('A', 0), rectangle('B', 5)])
        def originals = snapshot(tree)
        execute(tree)
        def generated = owned(tree)
        assert generated*.name.toSet() == [COMMON, DIFFERENCE].toSet()
        assert generated.size() == 2 && generated.every { it.getROI().getImagePlane() == PLANE }
        def intersection = generated.find { it.name == COMMON }
        def remainder = generated.find { it.name == DIFFERENCE }
        assert intersection.getROI().getArea() == 50d && remainder.getROI().getArea() == 100d
        assert intersection.getROI().getGeometry().intersection(remainder.getROI().getGeometry()).area == 0d
        assert intersection.getROI().getGeometry().union(remainder.getROI().getGeometry()).area == 150d
        assertEquals(0.5d, intersection.getMeasurements().get('Ortalama ikili Dice') as double, 1e-6)
        assertEquals(1d / 3d, intersection.getMeasurements().get('Genel IoU') as double, 1e-6)
        def first = snapshot(tree)
        assert first.subMap(originals.keySet()) == originals
        execute(tree)
        assert snapshot(tree) == first
        execute(tree, 'mevcut=gecersiz')
        assert snapshot(tree) == first
        assert execute(tree, 'rapor=evet') =~ /A\s+B\s+0\.500\s+0\.333/
        assert snapshot(tree) == first
    }

    void testAddAndReplaceNeverDeleteManualNamesakes() {
        def tree = new PathObjectHierarchy()
        def a = rectangle('A', 0), b = rectangle('B', 5)
        tree.addObjects([a, b])
        execute(tree)
        assert owned(tree).size() == 2
        a.name = COMMON
        b.name = DIFFERENCE
        def previous = snapshot(tree)
        execute(tree, 'mevcut=ekle')
        assert owned(tree).size() == 4
        assert snapshot(tree).subMap(previous.keySet()) == previous
        def oldIds = owned(tree)*.getID()
        execute(tree, 'mevcut=degistir')
        assert owned(tree).size() == 2 && tree.getAnnotationObjects().size() == 4
        def after = snapshot(tree)
        assert oldIds.every { !after.containsKey(it) }
        assert after.subMap([a.getID(), b.getID()]) == previous.subMap([a.getID(), b.getID()])
    }

    void testMixedDepthOrTimeDoesNotReplaceExistingRegions() {
        [ImagePlane.getPlane(1, 3), ImagePlane.getPlane(2, 4)].each { other ->
            def tree = new PathObjectHierarchy()
            tree.addObjects([rectangle('A', 0), rectangle('B', 5)])
            execute(tree)
            assert owned(tree).size() == 2
            tree.addObject(rectangle('C', 1, 10, other))
            def before = snapshot(tree)
            execute(tree, 'mevcut=degistir')
            assert snapshot(tree) == before
        }
    }

    void testIdenticalOrDisjointDrawingsCreateNoEmptyRegions() {
        [0d, 15d].each { offset ->
            def tree = new PathObjectHierarchy()
            tree.addObjects([rectangle('A', 0), rectangle('B', offset)])
            execute(tree)
            def results = owned(tree)
            assert results.size() == 1
            assert results.first().name == (offset ? DIFFERENCE : COMMON)
            assert results.first().getROI().getArea() == (offset ? 200d : 100d)
        }
    }
}
