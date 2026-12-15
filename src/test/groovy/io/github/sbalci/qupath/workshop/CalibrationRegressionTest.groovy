package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import qupath.lib.images.servers.PixelCalibration

class CalibrationRegressionTest extends GroovyTestCase {
    private static final String SCRIPT = 'yardimci-kalibrasyon.groovy'

    private static Map stateFor(PixelCalibration calibration) {
        def server = new Expando(getPixelCalibration: { calibration })
        def image = new Expando(getServer: { server })
        def qp = new Expando(getCurrentImageData: { image }, getProject: { null })
        SafetyRegressionTest.shell([QP: qp, workshopText: { key, fallback -> fallback }])
                .evaluate(SafetyRegressionTest.closure(SCRIPT, 'computeState') + '\ncomputeState()') as Map
    }

    private static Map applyValue(String callback, String input, double lineLength = 10d) {
        String source = SafetyRegressionTest.source(SCRIPT)
        int start = source.indexOf("def ${callback} = {")
        int end = source.indexOf('\n        field.setOnAction', start)
        assert start >= 0 && end > start

        def field = new Expando(getText: { input })
        def warnings = []
        def applied = []
        def errorLabel = new Expando(setStyle: { String ignored -> }, setText: { String message -> warnings << message })
        def pixelSize = new AtomicReference<Double>()
        def variables = [
            field: field, errLbl: errorLabel, lenPx: lineLength, newPxRef: pixelSize,
            methodNoteRef: new AtomicReference<String>(), prevStrRef: new AtomicReference<String>(),
            directWarnedRef: new AtomicBoolean(), s: [curStr: '0.5000 µm/px'],
            workshopText: { key, fallback -> fallback },
            startApply: { applied << pixelSize.get() }
        ]
        def apply = SafetyRegressionTest.shell(variables).evaluate(source.substring(start, end) + "\n${callback}")
        apply()
        // Repeat to exercise the direct-entry confirmation for unusual finite values.
        if (applied.isEmpty()) apply()
        [applied: applied, warnings: warnings]
    }

    void testUncalibratedImageIsReportedAsUncalibrated() {
        def state = stateFor(PixelCalibration.getDefaultInstance())
        assert state.image && !state.calibrated
        assert state.curStr == 'tanımsız (NaN)'
    }

    void testValidAnisotropicCalibrationIsRecognized() {
        def calibration = new PixelCalibration.Builder().pixelSizeMicrons(0.5d, 0.6d).build()
        def state = stateFor(calibration)
        assert state.calibrated
        assert state.curStr == '0.5000 µm/px'
    }

    void testDirectEntryRejectsNonFiniteAndNonPositiveValues() {
        ['NaN', 'Infinity', '1e999', '0', '-0.5'].each { input ->
            def result = applyValue('applyDirect', input)
            assert result.applied.isEmpty() && result.warnings.size() == 2 : input
        }
    }

    void testRulerRejectsInvalidLengthsAndOutOfRangeQuotients() {
        ['NaN', 'Infinity', '1e999', '0', '-5'].each { input ->
            def result = applyValue('applyRuler', input)
            assert result.applied.isEmpty() && result.warnings.size() == 2 : input
        }
        assert applyValue('applyRuler', '1e308', 0.1d).applied.isEmpty()
        assert applyValue('applyRuler', '4.9e-324', 10d).applied.isEmpty()
    }

    void testFiniteInputPreservesConversionsAndUnusualValueConfirmation() {
        assert applyValue('applyDirect', '0,5').applied == [0.5d]
        def unusual = applyValue('applyDirect', '3')
        assert unusual.applied == [3d] && unusual.warnings.size() == 1
        assert applyValue('applyRuler', '5', 10d).applied == [0.5d]
    }
}
