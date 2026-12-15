package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.util.function.ToDoubleFunction
import qupath.lib.objects.classes.PathClass

/** Gerçek doğrulayıcıyı, renk paletlerini, Türkçe mikro metinleri ve hata sözleşmesini JavaFX oturumu açmadan sınar. */
class ParameterValidationTest extends GroovyTestCase {
    static final Map VALUES = ['atolye.nuclear1': .2d, 'atolye.nuclear2': .4d,
        'atolye.nuclear3': .6d, 'atolye.minArea': 10d, 'atolye.maxArea': 400d]
    static String check(String key, double value) {
        WorkshopParameterValidation.problem(key, value, { String k -> (VALUES[k] ?: 0d) as double } as ToDoubleFunction<String>)
    }
    void testRejectsNonFiniteValues() {
        [Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY].each {
            assertNotNull(check('atolye.pixelSize', it))
        }
    }
    void testPhysicalScaleAndProbabilityBounds() {
        assertNotNull(check('atolye.pixelSize', 0))
        assertNotNull(check('atolye.stardistPixelSize', -1))
        assertNotNull(check('atolye.pixScale', .5))
        assertNotNull(check('atolye.stardistThreshold', 1.01))
        assertNull(check('atolye.stardistThreshold', 1))
        assertNull(check('atolye.cellposeCellprob', -3))
        assertNull(check('atolye.backgroundRadius', 0))
        assertNull(check('atolye.pixelSize', .25))
    }
    void testCrossParameterValidation() {
        assertNotNull(check('atolye.nuclear1', .4))
        assertNotNull(check('atolye.nuclear2', .7))
        assertNotNull(check('atolye.nuclear3', .3))
        assertNotNull(check('atolye.minArea', 401))
        assertNotNull(check('atolye.maxArea', 9))
        assertNull(check('atolye.nuclear2', .45))
        assertNull(check('atolye.minArea', 400))
    }
    void testActionableErrorsUseRootCause() {
        assertTrue(WorkshopErrors.guidance(new RuntimeException(new FileNotFoundException('model')), false).contains('dosya'))
        assertTrue(WorkshopErrors.guidance(new OutOfMemoryError(), false).contains('küçük'))
        assertTrue(WorkshopErrors.guidance(new IllegalArgumentException('NaN'), false).contains('ölçek'))
        assertTrue(WorkshopErrors.guidance(new IllegalArgumentException('missing column'), false).contains('sütun'))
        assertTrue(WorkshopErrors.guidance(new IllegalArgumentException('unsupported bio-formats image server'), false).contains('piramit'))
        assertTrue(WorkshopErrors.guidance(new IllegalStateException('H-DAB stain deconvolution vector missing'), false).contains('H-DAB'))
        assertTrue(WorkshopErrors.guidance(new IllegalStateException('empty ROI selected'), false).contains('ROI'))
        assertTrue(WorkshopErrors.guidance(new RuntimeException('cellpose python environment missing'), false).contains('Ortam kontrolü'))
        assertTrue(WorkshopErrors.guidance(null, false).contains('Show log'))
        def missing = new RuntimeException(new FileNotFoundException('model'))
        assertTrue(WorkshopErrors.guidance(missing, true).contains('file not found'))
        assertEquals(WorkshopErrors.guidance(missing, WorkshopI18n.isEnglish()),
                WorkshopErrors.guidance(missing))
    }
    // Y5: a typed number, a tool fault and a word containing "nan" each get their own next step.
    void testGuidanceDoesNotBlameTheSlideForOtherFaults() {
        def number = WorkshopErrors.guidance(new NumberFormatException('For input string: "0,25x"'), false)
        assertTrue(number.contains('0.25'))
        assertFalse(number.contains('piramit'))
        assertTrue(WorkshopErrors.guidance(new NumberFormatException('x'), true).contains('0.25'))
        def formatFault = WorkshopErrors.guidance(new java.util.IllegalFormatConversionException('d' as char, String), false)
        assertTrue(formatFault.contains('iç hata'))
        assertFalse(formatFault.contains('piramit'))
        [new NullPointerException(), new MissingMethodException('foo', String, [] as Object[]),
         new MissingPropertyException('bar', String), new ClassCastException('x')].each { fault ->
            def text = WorkshopErrors.guidance(fault, false)
            assertTrue(text.contains('iç hata'))
            assertTrue(text.contains('Tanı özetini kopyala'))
            assertFalse(text.startsWith('Bir sanal lam açın'))
            assertTrue(WorkshopErrors.guidance(fault, true).contains('internal error'))
        }
        assertFalse(WorkshopErrors.guidance(new IllegalArgumentException('financial report'), false).contains('NaN'))
        assertFalse(WorkshopErrors.guidance(new IllegalArgumentException('nanometre scale'), false).contains('NaN'))
        assertTrue(WorkshopErrors.guidance(new IllegalArgumentException('value is NaN'), false).contains('NaN'))
        assertTrue(WorkshopErrors.guidance(new IllegalArgumentException('Infinity found'), false).contains('NaN'))
        // An image-reader format exception still points at the file.
        assertTrue(WorkshopErrors.guidance(new RuntimeException(new SlideFormatException()), false).contains('piramit'))
    }
    void testColorblindSafeAndClassicPalettes() {
        def cb = WorkshopColorPalettes.colorblindSafePalette()
        def classic = WorkshopColorPalettes.classicPathologyPalette()
        assertEquals(cb.keySet(), classic.keySet())
        assertTrue(cb.get('Negative') != cb.get('Positive'))
        assertEquals(cb.size(), WorkshopColorPalettes.applyPalette(true))
        assertEquals(cb.get('Positive'), PathClass.fromString('Positive').getColor())
        assertEquals(classic.size(), WorkshopColorPalettes.applyPalette(false))
        assertEquals(classic.get('Positive'), PathClass.fromString('Positive').getColor())
    }
    void testEveryPreferenceHasDualAudienceTooltip() {
        def prefsPath = Paths.get('src/main/java/io/github/sbalci/qupath/workshop/WorkshopPrefs.java')
        if (Files.exists(prefsPath)) {
            def src = Files.readString(prefsPath, StandardCharsets.UTF_8)
            def m = (src =~ /reg[DISB]\s*\([^,]+,\s*"(atolye\.[A-Za-z0-9_]+)"/)
            def declaredKeys = m.collect { it[1] }
            assertEquals(declaredKeys, WorkshopMicrocopy.KNOWN_KEYS)
        }
        WorkshopMicrocopy.KNOWN_KEYS.each { String key ->
            [false, true].each { boolean english ->
                String label = WorkshopMicrocopy.labelFor(key, english)
                String tip = WorkshopMicrocopy.tooltipFor(key, english)
                assertFalse("Unmapped label for ${key}", label == key)
                assertTrue("Missing clinical bridge in tooltip for ${key}",
                        tip.contains(english ? 'Clinical:' : 'Klinik:'))
                assertTrue("Missing mathematical bridge in tooltip for ${key}",
                        tip.contains(english ? 'Computation:' : 'Matematik:'))
            }
            assertEquals(WorkshopMicrocopy.tooltipFor(key, WorkshopI18n.isEnglish()),
                    WorkshopMicrocopy.tooltipFor(key))
        }
    }
    static class SlideFormatException extends Exception {}
}
