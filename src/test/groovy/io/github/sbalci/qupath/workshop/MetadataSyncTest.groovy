package io.github.sbalci.qupath.workshop

import org.junit.Test

/** Exercise the actual report closure without opening a GUI or reading slide files. */
class MetadataSyncTest {
    private static String summary(List rows, boolean english = false) {
        def script = MetadataSyncTest.getResource('/scripts/yardimci-metadata-sihirbaz.groovy').getText('UTF-8')
        int start = script.indexOf('def buildSummary = {')
        int end = script.indexOf('def writeSummaryFile = {', start)
        assert start >= 0 && end > start
        def translate = { String key, String fallback -> english ? WorkshopI18n.t(key, true) : fallback }
        def shell = new GroovyShell(new Binding(workshopText: translate))
        def build = shell.evaluate(script.substring(start, end) + '\nreturn buildSummary')
        return build(rows, [], new File('example'), new File('example/metadata.csv'), false)
    }

    @Test
    void equivalentMagnificationsAndMissingValuesDoNotInventDifferences() {
        def rows = [
            [apparent_magnification: '40,0 ×', objective_magnification: 20, estimated_magnification: 10],
            [apparent_magnification: '40x'],
            [apparent_magnification: 'invalid', objective_magnification: 40.0d, estimated_magnification: 20],
            [estimated_magnification: 40],
            [estimated_magnification: Double.NaN],
            [:]
        ]
        assert !summary(rows).contains('Alan kayması')
        assert !summary([]).contains('Alan kayması')
    }

    @Test
    void warningsAndGroupedCountsAreBilingualAndDoNotAlterOrExposeRawFields() {
        def first = [scanner: 'S1', estimated_magnification: 40, raw_barcode: 'PRIVATE-EXAMPLE']
        def rows = [first, first.clone(), [scanner: 'S2', objective_magnification: 20], [:]]
        def before = rows.collect { it.clone() }
        String tr = summary(rows), en = summary(rows, true)
        assert tr.contains('kısayol öğrenme') && tr.contains('2 farklı tarayıcı')
        assert tr.contains('S1 | 40× | bilinmiyor — lam sayısı 2')
        assert en.contains('shortcut learning') && en.contains('Mixed magnifications')
        assert en.contains('S2 | 20× | unknown — slide count 1')
        assert en.contains('unknown | unknown | unknown — slide count 1')
        assert !en.contains('bilinmiyor')
        assert !tr.contains('PRIVATE-EXAMPLE') && !en.contains('PRIVATE-EXAMPLE')
        assert rows == before
    }

    @Test
    void distinctProfilesAreNotMergedWhenPrefixesCollide() {
        String a = 'abcdefabcdef' + '0' * 20, b = 'abcdefabcdef' + '1' * 20
        String text = summary([[icc_md5: a], [icc_md5: b]], true)
        assert text.contains('Distinct ICC colour profiles — 2')
        assert text.contains(a) && text.contains(b)
    }
}
