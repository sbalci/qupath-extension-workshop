package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import qupath.lib.objects.PathCellObject
import qupath.lib.objects.PathObjects
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

/**
 * Tests the production MembraneRadialAnalyzer and MembraneConnectivityAnalyzer
 * classes extracted from membran-boya.groovy on synthetic DAB optical-density buffers.
 */
class MembraneScoringTest extends GroovyTestCase {

    private static ClassLoader buildAnalyzerClassLoader() {
        String src = SafetyRegressionTest.source('membran-boya.groovy')
        int start = src.indexOf('class MembraneRadialAnalyzer {')
        assertTrue('MembraneRadialAnalyzer must exist in membran-boya.groovy', start > 0)
        int end = src.indexOf('// Resolve extension UI language;', start)
        assertTrue('Expected workshopText helper suffix after analyzers', end > start)
        String snippet = 'import groovy.transform.CompileStatic\n\n@CompileStatic\n' + src.substring(start, end)
        def gcl = new GroovyClassLoader(MembraneScoringTest.classLoader)
        gcl.parseClass(snippet, 'MembraneAnalyzers.groovy')
        return gcl
    }

    private static PathCellObject makeCircularCell(double cx, double cy, double rNuc, double rCell, int nPts = 48) {
        def plane = ImagePlane.getDefaultPlane()
        def makeRing = { double r ->
            double[] xs = new double[nPts]
            double[] ys = new double[nPts]
            for (int i = 0; i < nPts; i++) {
                double th = 2.0d * Math.PI * i / nPts
                xs[i] = cx + r * Math.cos(th)
                ys[i] = cy + r * Math.sin(th)
            }
            ROIs.createPolygonROI(xs, ys, plane)
        }
        return (PathCellObject) PathObjects.createCellObject(makeRing(rCell), makeRing(rNuc), null, null)
    }

    void testRadialAnalyzerDistinguishesCompleteIncompleteCytoplasmicAndUnstained() {
        def cl = buildAnalyzerClassLoader()
        def analyzer = cl.loadClass('MembraneRadialAnalyzer')

        int w = 120, h = 120
        double cx = 60.0d, cy = 60.0d
        double umPerPx = 0.5d
        double rNuc = 8.0d, rCell = 18.0d // 4 µm nuc, 9 µm cell
        def cell = makeCircularCell(cx, cy, rNuc, rCell)

        def fillRing = { Closure<Float> fn ->
            float[] buf = new float[w * h]
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    double dx = x - cx
                    double dy = y - cy
                    double r = Math.hypot(dx, dy)
                    double ang = Math.atan2(dy, dx)
                    buf[y * w + x] = fn(r, ang)
                }
            }
            return buf
        }

        // 1. Complete 360° strong ring (OD 0.90 at membrane, 0.05 in cytoplasm)
        float[] completeBuf = fillRing { double r, double ang ->
            if (Math.abs(r - rCell) <= 1.2d) return 0.90f
            if (r > rNuc && r < rCell - 2.0d) return 0.05f
            return 0.01f
        }
        Map resComplete = analyzer.analyzeCell(cell, completeBuf, w, h, 0.0d, 0.0d, 1.0d, umPerPx, 0.15d, 0.40d, 0.70d, 75.0d)
        assertTrue("completeness=${resComplete.completenessPct}", (resComplete.completenessPct as double) >= 95.0d)
        assertTrue("maxArc=${resComplete.maxArcDeg}", (resComplete.maxArcDeg as double) >= 345.0d)
        assertEquals(0.90d, resComplete.stainedArcOD as double, 0.08d)
        assertTrue("nmr=${resComplete.nmr}", (resComplete.nmr as double) > 0.80d)
        assertEquals('Complete-Strong', resComplete.label)

        // 2. 50% basolateral U-arc (OD 0.85 on right half, 0.02 on left half) — no zero-dilution!
        float[] arcBuf = fillRing { double r, double ang ->
            if (Math.abs(r - rCell) <= 1.2d && Math.cos(ang) >= 0.0d) return 0.85f
            return 0.02f
        }
        Map resArc = analyzer.analyzeCell(cell, arcBuf, w, h, 0.0d, 0.0d, 1.0d, umPerPx, 0.15d, 0.40d, 0.70d, 75.0d)
        assertTrue("completeness=${resArc.completenessPct}", (resArc.completenessPct as double) >= 40.0d && (resArc.completenessPct as double) <= 60.0d)
        assertTrue("maxArc=${resArc.maxArcDeg}", (resArc.maxArcDeg as double) >= 150.0d && (resArc.maxArcDeg as double) <= 210.0d)
        assertTrue("stainedArcOD=${resArc.stainedArcOD}", (resArc.stainedArcOD as double) >= 0.75d)
        assertEquals('Incomplete / Faint', resArc.label)

        // 3. Diffuse cytoplasmic blush (OD 0.50 cytoplasm, 0.25 membrane) -> low NMR
        float[] cytoBuf = fillRing { double r, double ang ->
            if (r >= rNuc && r < rCell - 2.0d) return 0.50f
            if (Math.abs(r - rCell) <= 1.0d) return 0.25f
            return 0.02f
        }
        Map resCyto = analyzer.analyzeCell(cell, cytoBuf, w, h, 0.0d, 0.0d, 1.0d, umPerPx, 0.15d, 0.40d, 0.70d, 75.0d)
        assertTrue("nmr=${resCyto.nmr}", (resCyto.nmr as double) < 0.45d)

        // 4. Unstained cell (OD 0.02 everywhere)
        float[] negBuf = fillRing { double r, double ang -> 0.02f }
        Map resNeg = analyzer.analyzeCell(cell, negBuf, w, h, 0.0d, 0.0d, 1.0d, umPerPx, 0.15d, 0.40d, 0.70d, 75.0d)
        assertEquals(0.0d, resNeg.completenessPct as double, 1e-6d)
        assertEquals(0.0d, resNeg.maxArcDeg as double, 1e-6d)
        assertEquals('Unstained', resNeg.label)
    }

    void testConnectivityAnalyzerScoresEmptyFragmentsAndMesh() {
        def cl = buildAnalyzerClassLoader()
        def conn = cl.loadClass('MembraneConnectivityAnalyzer')

        int w = 200, h = 200
        double umPerPx = 0.5d // 100×100 µm = 0.01 mm²
        double areaMm2 = 0.01d

        // 1. Empty buffer -> 0.0
        float[] empty = new float[w * h]
        Map rEmpty = conn.compute(empty, null, w, h, umPerPx, 0.15d, areaMm2)
        assertEquals(0.0d, rEmpty.connectivity as double, 1e-6d)

        // 2. Short disconnected 10 µm fragments (20 px each) -> low AUC (< 0.25)
        float[] frag = new float[w * h]
        for (int row = 20; row <= 160; row += 35) {
            for (int col = 20; col <= 160; col += 45) {
                for (int dx = 0; dx < 20; dx++) {
                    frag[row * w + (col + dx)] = 0.8f
                    frag[(row + 1) * w + (col + dx)] = 0.8f
                }
            }
        }
        Map rFrag = conn.compute(frag, null, w, h, umPerPx, 0.15d, areaMm2)
        assertTrue("frag connectivity=${rFrag.connectivity}", (rFrag.connectivity as double) > 0.05d && (rFrag.connectivity as double) < 0.25d)

        // 3. Connected chicken-wire grid spanning >120 µm -> high AUC (> 0.75)
        float[] mesh = new float[w * h]
        for (int p = 20; p <= 180; p++) {
            [20, 60, 100, 140, 180].each { int line ->
                mesh[line * w + p] = 0.8f
                mesh[(line + 1) * w + p] = 0.8f
                mesh[p * w + line] = 0.8f
                mesh[p * w + (line + 1)] = 0.8f
            }
        }
        Map rMesh = conn.compute(mesh, null, w, h, umPerPx, 0.15d, areaMm2)
        assertTrue("mesh connectivity=${rMesh.connectivity}", (rMesh.connectivity as double) > 0.75d)
        assertTrue("mesh density=${rMesh.skeletonDensityMmPerMm2}", (rMesh.skeletonDensityMmPerMm2 as double) > 20.0d)
    }
}
