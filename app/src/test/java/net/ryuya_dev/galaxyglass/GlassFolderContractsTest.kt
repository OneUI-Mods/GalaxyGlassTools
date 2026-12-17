package net.ryuya_dev.galaxyglass

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class GlassFolderContractsTest {
    class FakeContext {
        var calledBy: String? = null
    }

    class Supplier {
        companion object {
            fun getBgMask(context: FakeContext): Bitmap? {
                context.calledBy = "supplier"
                return null
            }
        }
    }

    class InvalidSupplier {
        companion object {
            fun getBgMask(context: FakeContext): Any? {
                context.calledBy = "invalid"
                return null
            }
        }
    }

    class PreviewDrawer {
        fun getBgMask(context: FakeContext): Bitmap? {
            context.calledBy = "drawer"
            return null
        }
    }

    class IconView(private val drawer: PreviewDrawer?) {
        fun getFolderPreviewDrawer(): PreviewDrawer? = drawer
    }

    @Test
    fun previewDrawerTakesPriorityOverSupplier() {
        val context = FakeContext()
        val view = IconView(PreviewDrawer())

        val read = GlassFolderIcons.resolveMaskReader(
            IconView::class.java, Supplier::class.java, FakeContext::class.java,
        )
        assertNull(read(view, context))
        assertEquals("drawer", context.calledBy)
    }

    @Test
    fun previewDrawerToleratesNullInstance() {
        val context = FakeContext()
        val view = IconView(null)

        val read = GlassFolderIcons.resolveMaskReader(
            IconView::class.java, Supplier::class.java, FakeContext::class.java,
        )
        assertNull(read(view, context))
        assertNull(context.calledBy)
    }

    @Test
    fun supplierCompanionReadsMaskWithViewContext() {
        val context = FakeContext()

        val read = GlassFolderIcons.resolveMaskReader(
            Any::class.java, Supplier::class.java, FakeContext::class.java,
        )
        assertNull(read(Any(), context))
        assertEquals("supplier", context.calledBy)
    }

    @Test
    fun missingOrIncompatibleMaskLeavesDefaultContour() {
        val context = FakeContext()
        for (supplier in listOf(Any::class.java, InvalidSupplier::class.java)) {
            val read = GlassFolderIcons.resolveMaskReader(
                Any::class.java, supplier, FakeContext::class.java,
            )
            assertNull(read(Any(), context))
            assertNull(context.calledBy)
        }
    }

    class Controller(private val layers: List<Any>) {
        fun getAllowBackgroundView(): List<Any> = layers
    }

    open class DirectFolder(private val layers: List<Any>) {
        fun getAllowBackgroundView(): List<Any> = layers
    }

    class ControlledFolder(private var controller: Controller?, directLayers: List<Any>) : DirectFolder(directLayers) {
        fun setController(next: Controller?) {
            controller = next
        }

        fun getBackgroundController(): Controller? = controller
    }

    @Test
    fun largeFolderPrefersControllerAndToleratesPendingSetup() {
        val controllerLayers = listOf("controller-layer")
        val directLayers = listOf("direct-layer")
        val folder = ControlledFolder(null, directLayers)
        val read = GlassLauncherControls.resolveLargeFolderBackgroundReader(ControlledFolder::class.java)
        assertNull(read(folder))

        folder.setController(Controller(controllerLayers))
        assertSame(controllerLayers, read(folder))
    }

    @Test
    fun largeFolderCanReadBackgroundsDirectly() {
        val layers = listOf("direct-layer")
        val folder = DirectFolder(layers)

        val read = GlassLauncherControls.resolveLargeFolderBackgroundReader(DirectFolder::class.java)
        assertSame(layers, read(folder))
    }

    @Test
    fun missingLargeFolderMethodsFailDuringResolution() {
        assertThrows(NoSuchMethodException::class.java) {
            GlassLauncherControls.resolveLargeFolderBackgroundReader(Any::class.java)
        }
    }
}
