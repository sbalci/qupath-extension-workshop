package io.github.sbalci.qupath.workshop;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.regions.RegionRequest;

import static io.github.sbalci.qupath.workshop.WorkshopI18n.t;
import static io.github.sbalci.qupath.workshop.WorkshopI18n.tf;

/** A single calibrated H&E field. Never modifies the slide, project or hierarchy. */
final class WorkshopSigmma {
    private static final int SIDE = 256;
    private static final double MPP = 0.5;

    static RegionRequest field(ImageData<BufferedImage> data) {
        if (data == null || data.getImageType() != ImageData.ImageType.BRIGHTFIELD_H_E || !data.getServer().isRGB())
            throw new IllegalArgumentException(t("sigmma.slide"));
        var model = data.getHierarchy().getSelectionModel();
        var selected = model.getSelectedObject();
        if (model.getSelectedObjects().size() != 1 || selected == null || !selected.isAnnotation())
            throw new IllegalArgumentException(t("sigmma.select"));
        var roi = selected.getROI();
        if (roi == null || !roi.isArea() || roi.isEmpty() || !roi.contains(roi.getCentroidX(), roi.getCentroidY()))
            throw new IllegalArgumentException(t("sigmma.select"));
        var server = data.getServer();
        var cal = server.getPixelCalibration();
        double px = cal.getPixelWidthMicrons(), py = cal.getPixelHeightMicrons();
        if (!(px > 0 && px <= MPP && py > 0 && py <= MPP))
            throw new IllegalArgumentException(t("sigmma.scale"));

        // RegionRequest uses level-zero pixels. Preserve physical size on each axis.
        long width = Math.round(SIDE * MPP / px), height = Math.round(SIDE * MPP / py);
        long x = Math.round(roi.getCentroidX() - width / 2.0), y = Math.round(roi.getCentroidY() - height / 2.0);
        if (x < 0 || y < 0 || x > server.getWidth() - width || y > server.getHeight() - height)
            throw new IllegalArgumentException(t("sigmma.bounds"));
        double downsample = Math.min(width, height) / (double) SIDE;
        if (Math.max(width, height) / downsample > 4096)
            throw new IllegalArgumentException(t("sigmma.scale"));
        return RegionRequest.createInstance(server.getPath(), downsample,
                (int) x, (int) y, (int) width, (int) height, roi.getZ(), roi.getT());
    }

    static byte[] tile(ImageServer<BufferedImage> server, RegionRequest request) throws IOException {
        BufferedImage source = server.readRegion(request);
        if (source == null) throw new IOException(t("sigmma.read"));
        BufferedImage rgb = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_RGB);
        var g = rgb.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(source, 0, 0, SIDE, SIDE, null);
        } finally {
            g.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(rgb, "png", bytes)) throw new IOException(t("sigmma.read"));
        return bytes.toByteArray();
    }

    record Options(Path python, Path weights, Path output, Path reference, String modality) {
        Options {
            if (!Files.isRegularFile(python) || !Files.isExecutable(python))
                throw new IllegalArgumentException(t("sigmma.pythonError"));
            if (!Files.isRegularFile(weights.resolve("pytorch_model.bin")) ||
                    !Files.isRegularFile(weights.resolve("sigmma_140M_step2000_adapter.safetensors")))
                throw new IllegalArgumentException(t("sigmma.weightsError"));
            if (reference != null && (!Files.isRegularFile(reference) || !Files.isReadable(reference) ||
                    !List.of("image", "spatial").contains(modality)))
                throw new IllegalArgumentException(t("sigmma.referenceError"));
            if (output.getParent() == null || !Files.isDirectory(output.getParent()) ||
                    !Files.isWritable(output.getParent()) || !output.getFileName().toString().matches(".+\\.npz") ||
                    Files.exists(output, LinkOption.NOFOLLOW_LINKS) ||
                    Files.exists(summaryPath(output), LinkOption.NOFOLLOW_LINKS))
                throw new IllegalArgumentException(t("sigmma.outputError"));
        }

        List<String> arguments(Path png, Path npz) {
            var args = new ArrayList<>(List.of("--image", png.toString(), "--weights", weights.toString(),
                    "--output", npz.toString(), "--device", "auto"));
            if (reference != null)
                args.addAll(List.of("--reference", reference.toString(), "--modality", modality));
            return args;
        }
    }

    static Path summaryPath(Path output) {
        return output.resolveSibling(output.getFileName().toString().replaceFirst("\\.npz$", ".json"));
    }

    static String report(Options options, Path json) throws IOException {
        var summary = WorkshopRunStore.readJson(json);
        if (!summary.has("device") || !summary.has("model") || !"SIGMMA-141M".equals(summary.get("model").getAsString()))
            throw new IOException(t("sigmma.badResult"));
        var message = new StringBuilder(tf("sigmma.saved", options.output(), summaryPath(options.output()),
                summary.get("device").getAsString()));
        if (options.reference() != null) {
            var matches = summary.getAsJsonArray("matches");
            if (matches == null || matches.isEmpty()) throw new IOException(t("sigmma.badResult"));
            message.append("\n\n").append(tf("sigmma.matches", options.modality()));
            for (var match : matches) {
                int row = match.getAsJsonObject().get("row").getAsInt();
                double score = match.getAsJsonObject().get("score").getAsDouble();
                if (row < 1 || !Double.isFinite(score)) throw new IOException(t("sigmma.badResult"));
                message.append("\n").append(tf("sigmma.row", row, score));
            }
        }
        return message.append("\n\n").append(t("sigmma.limit")).toString();
    }

    static String run(Options options, byte[] tile, AtomicBoolean cancelled) throws IOException, InterruptedException {
        var bridge = WorkshopResources.extractBundledPythonBridge("sigmma/sigmma_runner.py");
        if (bridge == null) throw new IOException(t("sigmma.bridgeError"));
        var work = Files.createTempDirectory("atolye-sigmma-");
        var image = work.resolve("field.png");
        var npz = work.resolve("field.npz");
        var json = summaryPath(npz);
        var log = work.resolve("runner.log");
        try {
            Files.write(image, tile);
            var pb = WorkshopLocalRunner.localProcess(options.python(), bridge, options.arguments(image, npz));
            if (cancelled.get()) throw new InterruptedException();
            var process = pb.redirectOutput(log.toFile()).start();
            try {
                while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                    if (cancelled.get()) throw new InterruptedException();
                    if (Files.size(log) > 1024 * 1024) throw new IOException(t("sigmma.runnerError"));
                }
                if (process.exitValue() != 0) {
                    String detail = Files.size(log) < 1024 * 1024 ? Files.readString(log).strip() : "";
                    throw new IOException(t("sigmma.runnerError") + "\n" + detail.substring(Math.max(0, detail.length() - 500)));
                }
            } finally {
                if (process.isAlive()) {
                    WorkshopLocalRunner.kill(process);
                    process.waitFor();
                }
            }
            if (!Files.isRegularFile(npz) || Files.size(npz) == 0 || !Files.isRegularFile(json))
                throw new IOException(t("sigmma.badResult"));
            String report = report(options, json);
            if (cancelled.get()) throw new InterruptedException();
            // Publish only a complete, successful pair. Never replace an existing file.
            Files.copy(npz, options.output());
            try {
                Files.copy(json, summaryPath(options.output()));
            } catch (IOException ex) {
                Files.deleteIfExists(options.output());
                throw ex;
            }
            return report;
        } finally {
            Files.deleteIfExists(image);
            Files.deleteIfExists(npz);
            Files.deleteIfExists(json);
            Files.deleteIfExists(log);
            Files.deleteIfExists(work);
        }
    }
}
