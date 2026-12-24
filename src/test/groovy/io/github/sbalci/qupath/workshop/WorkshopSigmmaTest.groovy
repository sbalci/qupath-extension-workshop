package io.github.sbalci.qupath.workshop

import groovy.test.GroovyTestCase
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import qupath.lib.images.ImageData
import qupath.lib.images.servers.ImageServerMetadata
import qupath.lib.images.servers.WrappedBufferedImageServer
import qupath.lib.objects.PathObjects
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

/** Exercise real QuPath calibration, selection and pixel reads without Python or model weights. */
class WorkshopSigmmaTest extends GroovyTestCase {
    private static ImageData fixture(double px = 0.5d, double py = 0.5d) {
        def slide = new BufferedImage(1024, 768, BufferedImage.TYPE_INT_RGB)
        def graphics = slide.createGraphics()
        graphics.color = new java.awt.Color(0xa8265a)
        graphics.fillRect(448, 320, 128, 128)
        graphics.dispose()
        def server = new WrappedBufferedImageServer('Synthetic', slide)
        def data = new ImageData(server, ImageData.ImageType.BRIGHTFIELD_H_E)
        if (px > 0) data.updateServerMetadata(new ImageServerMetadata.Builder(server.metadata).pixelSizeMicrons(px, py).build())
        data
    }

    private static def annotation(int cx, int cy) {
        PathObjects.createAnnotationObject(ROIs.createRectangleROI(cx - 5, cy - 5, 10, 10, ImagePlane.defaultPlane))
    }

    void testCentroidOnCalibratedSlideAndActualPng() {
        [[0.5d, 0.5d, 256, 256, 1d], [0.25d, 0.25d, 512, 512, 2d], [0.25d, 0.5d, 512, 256, 1d]].each {
            px, py, width, height, ds ->
            def data = fixture(px, py)
            def selected = annotation(512, 384)
            data.hierarchy.selectionModel.setSelectedObject(selected)
            def field = WorkshopSigmma.field(data)
            assert field.width == width && field.height == height && field.downsample == ds
            assert field.x == 512 - width/2 && field.y == 384 - height/2
            def rgb = ImageIO.read(new ByteArrayInputStream(WorkshopSigmma.tile(data.server, field)))
            assert rgb.width == 256 && rgb.height == 256 && rgb.raster.numBands == 3
            assert (rgb.getRGB(128, 128) & 0xffffff) == 0xa8265a
            assert (rgb.getRGB(0, 0) & 0xffffff) == 0
            assert data.hierarchy.selectionModel.selectedObject.is(selected)
        }
    }

    void testRejectInvalidPixelSizeSlideSelectionAndEdges() {
        def data = fixture()
        def model = data.hierarchy.selectionModel
        shouldFail(IllegalArgumentException) { WorkshopSigmma.field(data) }
        def valid = annotation(512, 384)
        model.setSelectedObjects([valid, annotation(512, 320)], valid)
        shouldFail(IllegalArgumentException) { WorkshopSigmma.field(data) }
        model.setSelectedObject(PathObjects.createDetectionObject(valid.ROI))
        shouldFail(IllegalArgumentException) { WorkshopSigmma.field(data) }
        [[127, 384], [897, 384], [512, 127], [512, 641]].each { x, y ->
            model.setSelectedObject(annotation(x, y))
            shouldFail(IllegalArgumentException) { WorkshopSigmma.field(data) }
        }
        model.setSelectedObject(annotation(128, 128))
        assert WorkshopSigmma.field(data).x == 0
        data.setImageType(ImageData.ImageType.BRIGHTFIELD_H_DAB)
        shouldFail(IllegalArgumentException) { WorkshopSigmma.field(data) }
        [[0d, 0d], [0.6d, 0.5d], [0.5d, 0.6d]].each { px, py ->
            def invalid = fixture(px, py)
            invalid.hierarchy.selectionModel.setSelectedObject(valid)
            shouldFail(IllegalArgumentException) { WorkshopSigmma.field(invalid) }
        }
    }

    void testPreparedLocalCommandAndNoOverwrite() {
        Path temporary = Files.createTempDirectory('sigmma test ')
        try {
            def exe = Path.of(ProcessHandle.current().info().command().get())
            def png = temporary.resolve('test.png')
            def output = temporary.resolve('out.one.npz')
            def reference = Files.createFile(temporary.resolve('embeddings.npz'))
            def options = { bank -> new WorkshopSigmma.Options(exe, temporary, output, bank, 'spatial') }
            shouldFail(IllegalArgumentException) { options(null) }
            Files.createFile(temporary.resolve('pytorch_model.bin'))
            Files.createFile(temporary.resolve('sigmma_140M_step2000_adapter.safetensors'))
            def plain = options(null).arguments(png, output)
            assert plain == ['--image', png.toString(), '--weights', temporary.toString(),
                             '--output', output.toString(), '--device', 'auto']
            def query = options(reference)
            assert query.arguments(png, output) == plain + ['--reference', reference.toString(), '--modality', 'spatial']
            def json = temporary.resolve('out.one.json')
            Files.writeString(json, '{"model":"SIGMMA-141M","device":"cpu","matches":[{"row":5,"score":0.761}]}')
            def report = WorkshopSigmma.report(query, json)
            assert report.contains('CPU') && report.contains('0.7610') && report.contains('image_emb_s2')
            shouldFail(IllegalArgumentException) { options(null) }
            Files.writeString(json, '{"model":"SIGMMA-141M","device":"cpu","matches":[{"row":0,"score":0.761}]}')
            shouldFail(IOException) { WorkshopSigmma.report(query, json) }
            Files.delete(json)
            Files.createFile(output)
            shouldFail(IllegalArgumentException) { options(null) }
        } finally {
            assert temporary.fileName.toString().startsWith('sigmma test ')
            temporary.toFile().deleteDir()
        }
    }
}
