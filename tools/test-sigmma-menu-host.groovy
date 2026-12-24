/*
 * Isolated JavaFX host test. Classpath in order: compiled WorkflowTestPreferencesFactory,
 * candidate JAR, QuPath app/*. Supply an empty temporary profile directory, an existing
 * Python executable and a folder containing authorised weights. See the breast menu
 * host test for the required java.util.prefs.PreferencesFactory system property.
 * No real slides, downloads or changes to the user's QuPath profile.
 */
import io.github.sbalci.qupath.workshop.WorkshopExtension
import io.github.sbalci.qupath.workshop.WorkshopI18n
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import javafx.scene.control.*
import javafx.scene.image.ImageView
import javafx.scene.layout.GridPane
import javafx.stage.Stage
import javafx.stage.Window
import qupath.lib.gui.QuPathGUI
import qupath.lib.gui.prefs.PathPrefs
import qupath.lib.images.ImageData
import qupath.lib.images.servers.ImageServerMetadata
import qupath.lib.images.servers.WrappedBufferedImageServer
import qupath.lib.objects.PathObjects
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

assert java.util.prefs.Preferences.userRoot().class.name.contains('WorkflowTestPreferencesFactory')
def root = Path.of(args[0]).toAbsolutePath()
assert Path.of(System.getProperty('user.home')) == root
assert Path.of(System.getProperty('java.io.tmpdir')) == root
def output = Files.createDirectory(root.resolve('results'))
def python = Path.of(args[1]).toAbsolutePath()
def weights = Path.of(args[2]).toAbsolutePath()
def fx = { Closure action ->
    def task = new FutureTask(action as Callable)
    Platform.runLater(task)
    task.get(60, TimeUnit.SECONDS)
}
def until = { Closure test ->
    def stop = System.nanoTime() + TimeUnit.MINUTES.toNanos(3)
    while (System.nanoTime() < stop) {
        if (fx(test)) return
        Thread.sleep(100)
    }
    throw new AssertionError('Timed out waiting for SIGMMA')
}
def matches = { parent, key -> parent.items.find { it.text == WorkshopI18n.t(key) } }

Platform.startup({ Platform.setImplicitExit(false) } as Runnable)
try {
    def item = fx {
        PathPrefs.userPathProperty().set(Files.createDirectory(root.resolve('profile')).toString())
        def stage = new Stage()
        stage.x = -1800
        stage.opacity = 0
        def gui = QuPathGUI.createInstance(stage)
        if (!gui.getMenu('Extensions>Atölye', false)) new WorkshopExtension().installExtension(gui)
        def menu = gui.getMenu('Extensions>Atölye', false)
        def button = matches(matches(matches(menu, 'menu.utilities'), 'group.util.python'), 'sigmma.title')
        assert button.disable
        def image = new BufferedImage(640, 640, BufferedImage.TYPE_INT_RGB)
        def g = image.createGraphics()
        g.color = new java.awt.Color(0xe5abbb)
        g.fillRect(0, 0, 640, 640)
        g.color = new java.awt.Color(0x573688)
        (0..20).each { i -> g.fillOval(i * 29, (i * 73) % 640, 32, 50) }
        g.dispose()
        def server = new WrappedBufferedImageServer('Synthetic', image)
        def data = new ImageData(server, ImageData.ImageType.BRIGHTFIELD_H_E)
        data.updateServerMetadata(new ImageServerMetadata.Builder(server.metadata).pixelSizeMicrons(0.25d, 0.25d).build())
        gui.viewer.setImageData(data)
        data.hierarchy.selectionModel.setSelectedObject(PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(300, 300, 40, 40, ImagePlane.defaultPlane)))
        assert !button.disable
        ['tr','en'].each { lang ->
            WorkshopI18n.setLanguage(lang)
            assert button.text == WorkshopI18n.t('sigmma.title') && button.text.contains('SIGMMA-141M')
        }
        button
    }
    ['cancel', 'embed', 'retrieve'].each { action ->
        def file = output.resolve(action + '.npz')
        def window = fx {
            item.fire()
            def w = Window.windows.find { it instanceof Stage && it.title == item.text }
            assert w
            w.opacity = 0
            w
        }
        def button = { String key -> window.scene.root.lookupAll('.button').find { it.text == WorkshopI18n.t(key) } }
        until { !button('sigmma.run').disable }
        fx {
            assert window.scene.root.children[0].children.find { it instanceof ImageView }.image.width == 256
            def controls = window.scene.root.children.find { it instanceof GridPane }.children
            def fields = controls.findAll { it instanceof TextField }
            assert fields.size() == 4
            fields[0].text = python.toString()
            fields[1].text = weights.toString()
            fields[2].text = file.toString()
            def combo = controls.find { it instanceof ComboBox }
            assert combo.value == 'spatial' && combo.disable
            if (action == 'retrieve') {
                fields[3].text = output.resolve('embed.npz').toString()
                assert !combo.disable
                combo.value = 'image'
            }
            button('sigmma.run').fire()
            if (action == 'cancel') button('sigmma.cancel').fire()
        }
        if (action == 'cancel') {
            until { !window.showing }
            assert !Files.exists(file)
        } else {
            until {
                def error = Window.windows.find { it instanceof Stage && it != window && it.title == item.text }
                if (error) throw new AssertionError(error.scene.root.lookupAll('.label')*.text.join(' '))
                window.scene.root.children.any { it instanceof TextArea }
            }
            fx {
                def report = window.scene.root.children.find { it instanceof TextArea }.text
                assert report.contains('image_emb_s2') && report.contains(file.toString())
                if (action == 'retrieve') assert report.contains('Row 1') && report.contains('1.0000')
                println report
                button('settings.close').fire()
            }
            assert Files.size(file) > 0 && Files.size(output.resolve(action + '.json')) > 0
        }
        Files.list(root).withCloseable { paths ->
            assert !paths.anyMatch { it.fileName.toString().startsWith('atolye-sigmma-') }
        }
    }
    println 'SIGMMA_MENU_OK ' + qupath.lib.common.GeneralTools.version + ' (TR/EN, preview, cancel, embeddings, self-retrieval)'
    Platform.exit()
    System.exit(0)
} catch (Throwable failure) {
    failure.printStackTrace()
    System.exit(1)
}
