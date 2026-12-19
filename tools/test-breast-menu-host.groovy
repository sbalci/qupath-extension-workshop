/*
 * Classpath in order: empty temporary directory (argument 0), compiled
 * tools/acceptance/WorkflowTestPreferencesFactory.java, candidate JAR, QuPath app/*.
 * Set -Djava.util.prefs.PreferencesFactory=io.github.sbalci.qupath.workshop.acceptance.WorkflowTestPreferencesFactory
 * and run groovy.ui.GroovyMain tools/test-breast-menu-host.groovy <temp> <WSInfer-JAR>.
 * The temporary classpath entries replace analysis with dispatch probes for this process only.
 */
import io.github.sbalci.qupath.workshop.WorkshopExtension
import io.github.sbalci.qupath.workshop.WorkshopI18n
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import javafx.scene.control.Menu
import javafx.scene.control.SeparatorMenuItem
import javafx.stage.Stage
import qupath.lib.gui.QuPathGUI
import qupath.lib.gui.prefs.PathPrefs
import qupath.lib.images.ImageData
import qupath.lib.images.servers.WrappedBufferedImageServer

assert java.util.prefs.Preferences.userRoot().class.name.contains('WorkflowTestPreferencesFactory')
def root = Path.of(args[0]).toAbsolutePath()
def scripts = Files.createDirectory(root.resolve('scripts'))
def commands = ['yardimci-spider-sihirbaz', 'sihirbaz', 'er-pr-hscore', 'nukleer-boya',
                'tumor-ici-ki67', 'yardimci-ki67-heterojenlik', 'membran-boya',
                'yardimci-wsinfer-denetim', 'yardimci-wsinfer-ozet']
commands.each { slug ->
    def filename = slug + '.groovy'
    def probe = scripts.resolve(filename)
    Files.writeString(probe, "System.setProperty('probe.$slug', ATOLYE_ENTRY_KEY)")
    assert WorkshopExtension.getResource('/scripts/' + filename).toURI() == probe.toUri()
}
def wsInfer = new URLClassLoader([Path.of(args[1]).toUri().toURL()] as URL[], WorkshopExtension.classLoader)
def finished = new CompletableFuture<Void>()
Platform.startup({
    try {
        PathPrefs.userPathProperty().set(Files.createDirectory(root.resolve('profile')).toString())
        def stage = new Stage()
        stage.x = -1800
        def gui = QuPathGUI.createInstance(stage)
        if (!gui.getMenu('Extensions>Atölye', false)) new WorkshopExtension().installExtension(gui)
        def ext = gui.getMenu('Extensions', false)
        def menu = gui.getMenu('Extensions>Meme Patolojisi', false)
        assert menu && ext.items.count { it.text == menu.text } == 1
        def items = menu.items.findAll { !(it instanceof SeparatorMenuItem) }
        assert items.size() == 11 && !items.any { it instanceof Menu }
        assert items.every { it.disable }
        def server = new WrappedBufferedImageServer('Synthetic', new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB))
        gui.viewer.setImageData(new ImageData(server))
        assert items.every { !it.disable }
        WorkshopExtension.enableExtensionProperty.set(false)
        assert items.every { it.disable }
        WorkshopExtension.enableExtensionProperty.set(true)
        ['en', 'tr'].each { language ->
            WorkshopI18n.setLanguage(language)
            assert menu.text == (language == 'tr' ? 'Meme Patolojisi' : 'Breast Pathology')
            assert items.every { it.text && !it.text.startsWith('menu.') && !it.disable }
            assert items[0].text.contains('TCGA-BRCA') && items[1].text.contains('PatchCamelyon')
            assert gui.getMenu('Extensions>Atölye', false).items.any { it.text == WorkshopI18n.t('menu.modules') }
            assert ext.items.any { it.text == WorkshopI18n.t('menu.syncGrid') }
            println menu.text + ' | ' + items*.text.join(' | ')
        }
        // Missing, loaded after the workshop, disabled, and enabled.
        def path = 'Extensions>WSInfer Extension>WSInfer'
        assert gui.lookupMenuItem(path) == null
        items[0].fire()
        wsInfer.loadClass('qupath.ext.wsinfer.WSInferExtension').getConstructor().newInstance().installExtension(gui)
        def nativeItem = gui.lookupMenuItem(path)
        assert nativeItem?.onAction != null
        int launches = 0
        nativeItem.setOnAction { launches++ }
        nativeItem.parentMenu.disable = true
        items[1].fire()
        assert launches == 0
        nativeItem.parentMenu.disable = false
        items[0].fire()
        assert launches == 1
        items[1].fire()
        assert launches == 2
        items.drop(2).each { it.fire() }
        finished.complete(null)
    } catch (Throwable error) {
        finished.completeExceptionally(error)
    }
} as Runnable)
try {
    finished.get(60, TimeUnit.SECONDS)
    def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (commands.any { !System.getProperty("probe.$it") } && System.nanoTime() < deadline) Thread.sleep(100)
    commands.each { assert System.getProperty("probe.$it") == "script.${it}.groovy" }
    println 'BREAST_MENU_OK ' + qupath.lib.common.GeneralTools.version + ' (9 scripts, 2 WSInfer shortcuts)'
    System.exit(0)
} catch (Throwable failure) {
    failure.printStackTrace()
    System.exit(1)
}
