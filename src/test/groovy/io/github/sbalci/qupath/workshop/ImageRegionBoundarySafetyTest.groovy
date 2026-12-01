package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import qupath.lib.regions.ImagePlane
import qupath.lib.regions.ImageRegion
import qupath.lib.roi.ROIs

/**
 * Source contracts for QuPath 0.8 readRegion boundary validation while keeping
 * the scripts runnable on the QuPath 0.6/0.7 API floor.
 */
class ImageRegionBoundarySafetyTest extends GroovyTestCase {

    static final File SCRIPT_DIR = new File('src/main/resources/scripts')
    static final List<String> STAIN_SCRIPTS = [
        'er-pr-hscore.groovy',
        'nukleer-boya.groovy',
        'sitoplazmik-boya.groovy',
        'tumor-ici-ki67.groovy'
    ]

    private static String source(String name) {
        new File(SCRIPT_DIR, name).getText('UTF-8')
    }

    void testFractionalNegativeOriginWouldBeHiddenByImageRegionConversion() {
        def roi = ROIs.createRectangleROI(-0.25d, 10.0d, 20.0d, 20.0d, ImagePlane.getDefaultPlane())
        def region = ImageRegion.createInstance(roi)
        assertEquals(0, region.getX())
        assertTrue(roi.getBoundsX() < 0.0d)
    }

    void testStainVectorReadsCheckRawBoundsBeforeCreatingRegionRequest() {
        STAIN_SCRIPTS.each { name ->
            String s = source(name)
            assertTrue(name, s.contains('double svMinX = svRoi.getBoundsX() as double'))
            assertTrue(name, s.contains('double svMaxY = svMinY + (svRoi.getBoundsHeight() as double)'))
            assertTrue(name, s.contains('svMaxX > svServer.getWidth() || svMaxY > svServer.getHeight()'))
            assertTrue(name, s.contains('svZ < 0 || svZ >= svServer.nZSlices()'))
            assertTrue(name, s.contains('svT < 0 || svT >= svServer.nTimepoints()'))
            assertTrue(name, s.contains('RegionRequest.createInstance(svServer.getPath(), svDown, svRegion)'))
            assertFalse(name, s.contains('RegionRequest.createInstance(svServer.getPath(), svDown, svRoi)'))
        }
    }

    void testIntegratedOdRejectsRatherThanClipsOutOfBoundsScope() {
        String s = source('yardimci-entegre-od.groovy')
        assertTrue(s.contains('double requestMinX = scopeROI.getBoundsX() as double'))
        assertTrue(s.contains('requestMaxX > server.getWidth() || requestMaxY > server.getHeight()'))
        assertTrue(s.contains('requestZ < 0 || requestZ >= server.nZSlices()'))
        assertTrue(s.contains('requestT < 0 || requestT >= server.nTimepoints()'))
        assertTrue(s.contains('return\n}\ndef requestRegion = qupath.lib.regions.ImageRegion.createInstance(scopeROI)'))
        assertFalse(s.contains('RegionRequest.createInstance(\n    server.getPath(), DOWNSAMPLE, scopeROI)'))
    }
}
