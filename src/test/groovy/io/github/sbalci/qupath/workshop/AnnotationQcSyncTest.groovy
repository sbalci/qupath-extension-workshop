package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

/** Run the actual QC calculation and its report without opening JavaFX windows. */
class AnnotationQcSyncTest extends GroovyTestCase {
    private static final Class REPORT = reportClass()

    private static Class reportClass() {
        String source = SafetyRegressionTest.source('yardimci-anotasyon-qc.groovy')
        int start = source.indexOf('def server = imageData.getServer()')
        int end = source.lastIndexOf('\nshowResultWindow(')
        assert start >= 0 && end > start
        new GroovyClassLoader(AnnotationQcSyncTest.classLoader).parseClass(
            source.substring(start, end) + '\nreturn body.toString()')
    }

    private static String report(List annotations, double pw = 1d, double ph = 1d, boolean english = true) {
        def cal = new Expando(getPixelWidthMicrons: { pw }, getPixelHeightMicrons: { ph })
        def server = new Expando(getWidth: { 12000 }, getHeight: { 12000 }, getPixelCalibration: { cal })
        Script script = (Script) REPORT.getDeclaredConstructor().newInstance()
        script.binding = new Binding([
            imageData: new Expando(getServer: { server }),
            QP: new Expando(getAnnotationObjects: { annotations }),
            workshopText: { String key, String fallback ->
                assert WorkshopI18n.t(key, false) == fallback
                WorkshopI18n.t(key, english)
            },
            isHeadless: true,
        ])
        script.run() as String
    }

    private static def rect(String name, String cls, double x, double size = 100d, int z = 0, int t = 0) {
        def roi = ROIs.createRectangleROI(x, 0, size, size, ImagePlane.getPlane(z, t))
        def a = PathObjects.createAnnotationObject(roi, cls ? PathClass.fromString(cls) : null)
        a.setName(name)
        a
    }

    // JTS retains every sampled vertex in this fixture, without ROI simplification.
    private static def line(int points, boolean horizontal = true) {
        Coordinate[] coords = (0..<points).collect { i ->
            horizontal ? new Coordinate(i, 0) : new Coordinate(0, i)
        } as Coordinate[]
        def geometry = new GeometryFactory().createLineString(coords)
        def roi = new Expando(getGeometry: { geometry }, getBoundsX: { 0 }, getBoundsY: { 0 },
            getBoundsWidth: { horizontal ? points - 1 : 0 }, getBoundsHeight: { horizontal ? 0 : points - 1 })
        new Expando(getROI: { roi }, getName: { 'Outline' }, getPathClass: { null })
    }

    void testCrossClassPartialOverlapInBothLanguagesWithoutMutatingAnnotations() {
        def a = rect('A', 'Tumor', 0)
        def b = rect('B', 'Stroma', 75)
        def original = [a, b].collect { [it.name, it.pathClass, it.getROI(), it.getMeasurements().size()] }
        String en = report([a, b])
        assert en.contains('A [Tumor] ↔ B [Stroma] (overlap=25.0%)')
        assert en.contains('(8) CROSS-CLASS OVERLAP (>5%), pairs : 1')
        assert en.contains('Total problematic entries (pairs counted separately) : 2')
        String tr = report([a, b], 1d, 1d, false)
        assert tr.contains('A [Tumor] ↔ B [Stroma] (örtüşme=25.0%)')
        assert tr.contains('(8) FARKLI SINIFLI ÖRTÜŞME (>%5) : 1 çift')
        assert [a, b].collect { [it.name, it.pathClass, it.getROI(), it.getMeasurements().size()] } == original
    }

    void testNoConflictForThresholdNestingSameOrMissingClassOrDifferentPlane() {
        def a = rect('A', 'Tumor', 0)
        [rect('At threshold', 'Stroma', 95), rect('Inside', 'Stroma', 20, 40),
         rect('Same class', 'Tumor', 60), rect('Unclassified', null, 60),
         rect('Other depth', 'Stroma', 60, 100, 1), rect('Other time', 'Stroma', 60, 100, 0, 1)].each { b ->
            assert report([a, b]).contains('(8) CROSS-CLASS OVERLAP (>5%), pairs : 0')
        }
    }

    void testAnisotropicVertexDensityAndAbsoluteFallback() {
        String horizontal = report([line(601)], 0.5d, 4d)
        assert horizontal.contains('Outline (601 vertices, 2003 vertices/mm)')
        assert horizontal.contains('Zoom in on boundaries')
        assert report([line(601, false)], 0.5d, 4d).contains('>500 vertices/mm) : 0')
        assert report([line(500)], 0.5d, 4d).contains('>500 vertices/mm) : 0')
        assert report([line(601)], 0.05d, 0.05d).contains('>500 vertices/mm) : 0')
        assert report([line(5000)], Double.NaN, Double.NaN).contains('>500 vertices/mm) : 0')
        assert report([line(5001)], Double.NaN, Double.NaN).contains('Outline (5001 vertices)')
    }
}
