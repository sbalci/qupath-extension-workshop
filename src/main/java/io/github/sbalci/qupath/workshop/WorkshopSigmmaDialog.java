package io.github.sbalci.qupath.workshop;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.prefs.Preferences;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;

import static io.github.sbalci.qupath.workshop.WorkshopI18n.t;

/** Preview the exact field sent to the local SIGMMA image encoder. */
final class WorkshopSigmmaDialog {
    private final Stage stage = new Stage();
    private final GridPane files = new GridPane(10, 8);
    private final ComboBox<String> modality = new ComboBox<>();
    private final Button run = new Button(t("sigmma.run"));
    private final Button cancel = new Button(t("sigmma.cancel"));
    private final Label status = new Label(t("sigmma.loading"));
    private final Preferences prefs = Preferences.userRoot().node("/qupath/atolye/sigmma");
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private boolean running;

    static void show(QuPathGUI qupath) {
        try {
            new WorkshopSigmmaDialog(qupath);
        } catch (IllegalArgumentException ex) {
            Dialogs.showErrorMessage(t("sigmma.title"), ex.getMessage());
        }
    }

    private WorkshopSigmmaDialog(QuPathGUI qupath) {
        var data = qupath.getImageData();
        var field = WorkshopSigmma.field(data);
        var server = data.getServer();
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setTitle(t("sigmma.title"));

        var preview = new ImageView();
        preview.setFitWidth(156);
        preview.setFitHeight(156);
        var instructions = new Label(t("sigmma.instructions"));
        instructions.setMaxWidth(500);
        instructions.setWrapText(true);
        var header = new HBox(16, preview, instructions);
        header.setAlignment(Pos.CENTER_LEFT);

        var python = pathField("workflow.python", prefs.get("python", ""));
        var weights = pathField("sigmma.weights", prefs.get("weights", ""));
        var output = pathField("sigmma.output", "");
        var reference = pathField("sigmma.reference", "");
        modality.getItems().addAll("spatial", "image");
        modality.getSelectionModel().selectFirst();
        modality.disableProperty().bind(reference.textProperty().isEmpty());
        files.addRow(files.getRowCount(), new Label(t("sigmma.modality")), modality);

        var actions = new HBox(10, cancel, run);
        actions.setAlignment(Pos.CENTER_RIGHT);
        status.setWrapText(true);
        status.setMaxWidth(670);
        var root = new VBox(14, header, files, status, actions);
        root.setPadding(new Insets(18));
        stage.setScene(new Scene(root));
        run.setDefaultButton(true);
        run.setDisable(true);
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> {
            if (running) stop();
            else stage.close();
        });
        stage.setOnCloseRequest(e -> {
            if (running) {
                e.consume();
                stop();
            }
        });

        var read = new Task<byte[]>() {
            @Override protected byte[] call() throws Exception { return WorkshopSigmma.tile(server, field); }
        };
        read.setOnSucceeded(e -> {
            preview.setImage(new Image(new ByteArrayInputStream(read.getValue())));
            status.setText(t("sigmma.limit"));
            run.setDisable(false);
        });
        read.setOnFailed(e -> status.setText(t("sigmma.read")));
        stage.setOnHidden(e -> read.cancel(false));
        run.setOnAction(e -> {
            try {
                var options = new WorkshopSigmma.Options(path(python), path(weights), path(output),
                        reference.getText().isBlank() ? null : path(reference), modality.getValue());
                start(options, read.getValue());
            } catch (IllegalArgumentException ex) {
                status.setText(ex.getMessage());
                stage.sizeToScene();
            }
        });
        stage.show();
        Thread.ofPlatform().daemon().name("SIGMMA preview").start(read);
    }

    private static Path path(TextField field) {
        if (field.getText().isBlank()) throw new IllegalArgumentException(t("sigmma.required"));
        return Path.of(field.getText().strip()).toAbsolutePath().normalize();
    }

    private TextField pathField(String key, String initial) {
        var field = new TextField(initial);
        field.setPrefColumnCount(32);
        GridPane.setHgrow(field, Priority.ALWAYS);
        var browse = new Button(t("sigmma.browse"));
        browse.setOnAction(e -> {
            File file;
            if (key.equals("sigmma.weights")) {
                var chooser = new DirectoryChooser();
                chooser.setTitle(t(key));
                file = chooser.showDialog(stage);
            } else {
                var chooser = new FileChooser();
                chooser.setTitle(t(key));
                if (!key.equals("workflow.python"))
                    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("NumPy (*.npz)", "*.npz"));
                if (key.equals("sigmma.output")) {
                    chooser.setInitialFileName("sigmma.npz");
                    file = chooser.showSaveDialog(stage);
                } else file = chooser.showOpenDialog(stage);
            }
            if (file != null) field.setText(file.getAbsolutePath());
        });
        files.addRow(files.getRowCount(), new Label(t(key)), field, browse);
        return field;
    }

    private void stop() {
        cancelled.set(true);
        cancel.setDisable(true);
        status.setText(t("sigmma.stopping"));
    }

    private void start(WorkshopSigmma.Options options, byte[] tile) {
        running = true;
        run.setDisable(true);
        files.setDisable(true);
        status.setText(t("sigmma.working"));
        var task = new Task<String>() {
            @Override protected String call() throws Exception { return WorkshopSigmma.run(options, tile, cancelled); }
        };
        task.setOnSucceeded(e -> {
            running = false;
            // Remember installation paths only. Do not persist case-specific paths or pixels.
            prefs.put("python", options.python().toString());
            prefs.put("weights", options.weights().toString());
            var text = new TextArea(task.getValue());
            text.setEditable(false);
            text.setWrapText(true);
            text.setPrefRowCount(16);
            cancel.setText(t("settings.close"));
            cancel.setDisable(false);
            var result = new VBox(12, text, cancel);
            result.setPadding(new Insets(16));
            VBox.setVgrow(text, Priority.ALWAYS);
            stage.getScene().setRoot(result);
        });
        task.setOnFailed(e -> {
            running = false;
            if (cancelled.get() && task.getException() instanceof InterruptedException) {
                stage.close();
                return;
            }
            cancelled.set(false);
            files.setDisable(false);
            cancel.setDisable(false);
            run.setDisable(false);
            status.setText(t("sigmma.limit"));
            Dialogs.showErrorMessage(t("sigmma.title"), task.getException().getMessage());
        });
        Thread.ofPlatform().daemon().name("SIGMMA inference").start(task);
    }
}
