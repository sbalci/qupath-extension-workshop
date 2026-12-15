package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import qupath.lib.images.servers.ImageServer
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.regions.ImagePlane
import qupath.lib.regions.RegionRequest
import qupath.lib.roi.ROIs
import qupath.lib.roi.interfaces.ROI

import java.awt.image.BufferedImage

/** Execute the script blocks that construct AND read each RegionRequest.
 * WORKSHOP_SCRIPT_JAR switches the shared source loader to the actual packaged scripts.
 */
class ImageRegionBoundarySafetyTest extends GroovyTestCase {
    static final List<String> STAINS = [
        'er-pr-hscore.groovy', 'membran-boya.groovy', 'nukleer-boya.groovy',
        'sitoplazmik-boya.groovy', 'tumor-ici-ki67.groovy',
        'yardimci-immun-yogunluk.groovy', 'yardimci-mitoz-phh3.groovy'
    ]
    static final String OD = 'yardimci-entegre-od.groovy'

    static ImageServer recordingServer(List reads) {
        [
            getWidth: { 100 }, getHeight: { 80 }, nZSlices: { 2 }, nTimepoints: { 3 },
            getPath: { 'synthetic' },
            readRegion: { RegionRequest request ->
                reads << request
                new BufferedImage(request.width, request.height, BufferedImage.TYPE_INT_RGB)
            }
        ] as ImageServer
    }

    // Keep the full precision of edge fixtures. A negative fractional x or y can
    // otherwise become integer zero at ImageRegion conversion in 0.6 and 0.7.
    static ROI rectangle(double x, double y, double w, double h, int z = 1, int t = 2) {
        ROIs.createRectangleROI(x, y, w, h, ImagePlane.getPlane(z, t))
    }

    static List invalid() {
        [
            rectangle(-0.25, 10, 20, 20), rectangle(10, -0.25, 20, 20),
            rectangle(80.25, 10, 20, 20), rectangle(10, 60.25, 20, 20),
            rectangle(10, 10, 0, 20), rectangle(10, 10, 20, 0),
            rectangle(10, 10, 20, 20, 2, 1), rectangle(10, 10, 20, 20, 1, 3)
        ] + [
            [getBoundsX: { Double.NaN }], [getBoundsY: { Double.NEGATIVE_INFINITY }],
            [getBoundsWidth: { Double.POSITIVE_INFINITY }], [getBoundsHeight: { Double.NaN }],
            [getZ: { -1 }], [getT: { -1 }]
        ].collect { overrides ->
            ([getBoundsX: { 10d }, getBoundsY: { 10d }, getBoundsWidth: { 20d },
              getBoundsHeight: { 20d }, getZ: { 1 }, getT: { 2 }] + overrides) as ROI
        }
    }

    static Script reader(String name, Map vars) {
        String source = SafetyRegressionTest.source(name)
        String code
        if (name == OD) {
            // Includes the same-plane detection filter and headless early returns.
            int start = source.indexOf('def checkedImageRegion = {')
            int end = source.indexOf('int imgW = img.getWidth()', start)
            assert start >= 0 && end > start
            code = source.substring(start, end) + '\nreturn classNames'
        } else {
            int start = source.indexOf('def svRoi = svSel[0].getROI()')
            int end = source.indexOf('def svOld = ', start)
            assert start >= 0 && end > start
            code = SafetyRegressionTest.closure(name, 'checkedImageRegion') + source.substring(start, end)
        }
        SafetyRegressionTest.shell([workshopText: { k, tr -> tr }] + vars).parse(code)
    }

    static void checkEdge(List reads, int downsample) {
        assert reads.size() == 1
        RegionRequest r = reads.first()
        assert [r.x, r.y, r.width, r.height, r.z, r.t] == [80, 60, 20, 20, 1, 2]
        assert r.downsample == downsample && r.path == 'synthetic'
    }

    void testStainReadersRejectInvalidSamplesAndReadExactEdgeOnce() {
        STAINS.each { name ->
            def reads = []
            def server = recordingServer(reads)
            def script = reader(name, [svId: new Expando(getServer: { server })])
            invalid().each { sample ->
                script.setProperty('svSel', [new Expando(getROI: { sample })])
                String error = shouldFail(IllegalArgumentException) { script.run() }
                assert error.contains('Piksel okunmadı') : name
                assert reads.empty : name
            }
            script.setProperty('svSel', [PathObjects.createAnnotationObject(rectangle(80, 60, 20, 20))])
            script.run()
            checkEdge(reads, 1)
        }
    }

    void testIntegratedOdRejectsInvalidSamplesBeforeUsingDetectionsAndPreservesPlane() {
        def reads = []
        def detections = []
        def script = reader(OD, [
            server: recordingServer(reads), isHeadless: true, DOWNSAMPLE: 2,
            scopeAnno: PathObjects.createAnnotationObject(rectangle(80, 60, 20, 20)),
            QP: new Expando(getDetectionObjects: { detections }),
            stains: new Expando(getStain: { n -> new Expando(getName: { 'DAB' }) })
        ])
        invalid().each { sample ->
            def output = new StringWriter()
            script.setProperty('out', new PrintWriter(output))
            script.setProperty('scopeROI', sample)
            assert script.run() == null
            assert output.toString().contains('Piksel okunmadı')
            assert reads.empty
        }
        script.setProperty('scopeROI', rectangle(80, 60, 20, 20))
        detections << PathObjects.createDetectionObject(rectangle(81, 61, 5, 5, 0, 2), PathClass.fromString('Other Z'))
        detections << PathObjects.createDetectionObject(rectangle(81, 61, 5, 5, 1, 1), PathClass.fromString('Other T'))
        assert script.run() == null
        assert reads.empty
        detections << PathObjects.createDetectionObject(rectangle(81, 61, 5, 5), PathClass.fromString('Target'))
        assert script.run() == ['Target']
        checkEdge(reads, 2)
    }
}
