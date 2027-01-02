package net.ryuya_dev.galaxyglass

import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.android.systemui.Dependency
import com.samsung.systemui.splugins.SPluginInstanceManager
import com.samsung.systemui.splugins.SPluginInstanceManager.PluginContextWrapper
import com.samsung.systemui.splugins.SPluginInstanceManager.PluginHandler
import com.samsung.systemui.splugins.SPluginInstanceManager.PluginInfo
import com.samsung.systemui.splugins.SPluginManager
import io.github.libxposed.api.XposedInterface.Chain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when` as whenever
import org.mockito.stubbing.Answer
import java.lang.ref.WeakReference

class VolumePluginDiscoveryTest {
    private class Manager(
        private val mPluginMap: Map<*, *> = emptyMap<Any, Any>(),
        private val mClassLoaders: Map<*, *> = emptyMap<Any, Any>(),
    ) : SPluginManager

    private class StaticDependency {
        companion object {
            val manager = Manager()
            @JvmStatic fun get(type: Class<*>) = manager.takeIf { type == SPluginManager::class.java }
        }
    }

    private class LegacyWindow(context: Context) : Dialog(context)
    private class StandardWindow(context: Context) : Dialog(context) {
        override fun onStop() = Unit
    }
    private class ExpandedWindow(context: Context) : Dialog(context) {
        override fun onStop() = Unit
    }

    private val app = mock(Context::class.java)
    private val context = mock(Context::class.java)
    private val hostLoader = checkNotNull(javaClass.classLoader)
    private val pluginLoader = object : ClassLoader(hostLoader) {}

    private fun managerWith(vararg plugins: PluginInfo) =
        Manager(mapOf("volume" to SPluginInstanceManager(plugins.toList())))

    @After
    fun resetDependency() {
        Dependency.sDependency = null
    }

    @Test
    fun onlyLocallyDeclaredStopMethodsAreHooked() {
        assertNull(resolveSoundAssistantStop(LegacyWindow::class.java))
        for (window in listOf(StandardWindow::class.java, ExpandedWindow::class.java)) {
            assertEquals(window.getDeclaredMethod("onStop"), resolveSoundAssistantStop(window))
        }
    }

    @Test
    fun dependencySupportsBothLookupMethodsAndMissingClasses() {
        val manager = Manager()
        val type = SPluginManager::class.java
        Dependency.sDependency = Dependency(manager)
        assertSame(manager, resolveVolumePluginManager(Dependency::class.java, type))
        assertSame(StaticDependency.manager, resolveVolumePluginManager(StaticDependency::class.java, type))
        assertNull(resolveVolumePluginManager(Any::class.java, type))
    }

    @Test
    fun loadedPluginTakesPriorityOverCacheAndUnrelatedEntries() {
        val other = mock(Context::class.java)
        whenever(context.classLoader).thenReturn(pluginLoader)
        val manager = Manager(
            mapOf(
                "missing" to Any(),
                "other" to SPluginInstanceManager(listOf(PluginInfo("$SOUND_ASSISTANT.other", other))),
                "volume" to SPluginInstanceManager(linkedSetOf(
                    null, Any(), PluginInfo(SOUND_ASSISTANT, null), PluginInfo(SOUND_ASSISTANT, context, this),
                )),
            ),
            mapOf(SOUND_ASSISTANT to hostLoader),
        )
        assertEquals(context to pluginLoader, findLoadedVolumePlugin(manager, app))
        verifyNoInteractions(app, other)
    }

    @Test
    fun inaccessibleContextLoaderFallsBackToPluginClass() {
        whenever(context.classLoader).thenThrow(IllegalStateException())
        val manager = managerWith(PluginInfo(SOUND_ASSISTANT, context, this))
        assertEquals(context to hostLoader, findLoadedVolumePlugin(manager, app))
        verifyNoInteractions(app)
    }

    @Test
    fun pluginListIsCopiedBeforeReadingContexts() {
        val stale = mock(Context::class.java)
        val plugins = mutableListOf(PluginInfo(SOUND_ASSISTANT, stale), PluginInfo(SOUND_ASSISTANT, context))
        whenever(stale.classLoader).thenAnswer {
            plugins.clear()
            null
        }
        whenever(context.classLoader).thenReturn(pluginLoader)
        val manager = Manager(mapOf("volume" to SPluginInstanceManager(plugins)))
        assertEquals(context to pluginLoader, findLoadedVolumePlugin(manager, app))
    }

    @Test
    fun cachedLoaderRequiresPackageContextAndUsesNoCodeFlags() {
        val manager = Manager(mClassLoaders = mapOf(SOUND_ASSISTANT to pluginLoader))
        whenever(app.createPackageContext(SOUND_ASSISTANT, 0)).thenReturn(context, null).thenThrow(SecurityException())
        assertEquals(context to pluginLoader, findLoadedVolumePlugin(manager, app))
        assertNull(findLoadedVolumePlugin(manager, app))
        assertNull(findLoadedVolumePlugin(manager, app))
    }

    @Test
    fun unknownLayoutsAndInvalidLoadersDoNotCreatePackageContexts() {
        assertNull(findLoadedVolumePlugin(Any(), app))
        assertNull(findLoadedVolumePlugin(managerWith(PluginInfo(SOUND_ASSISTANT, context)), app))
        val manager = Manager(mClassLoaders = mapOf("other" to pluginLoader, SOUND_ASSISTANT to Any()))
        assertNull(findLoadedVolumePlugin(manager, app))
        verifyNoInteractions(app)
    }

    @Test
    fun emptyReloadStateDiscoversAlreadyLoadedPluginAndLogsOnce() {
        val received = mutableListOf<Pair<Context, ClassLoader>>()
        whenever(context.classLoader).thenReturn(pluginLoader)
        Dependency.sDependency = Dependency(managerWith(PluginInfo(SOUND_ASSISTANT, context)))
        mockStatic(Log::class.java).use { logs ->
            mockStatic(ModernHook::class.java).use {
                val discovery = VolumePluginDiscovery(app, hostLoader, arrayOfNulls<Any>(2))
                val state = discovery.stateForReload()
                assertSame(context, (state[0] as WeakReference<*>).get())
                assertSame(pluginLoader, (state[1] as WeakReference<*>).get())
                discovery.observe { owner, loader -> received += owner to loader }
                discovery.close()
                // 同じ世代で弱参照が失われても再取得でき、診断ログは一度だけ残る。
                (state[0] as WeakReference<*>).clear()
                discovery.observe { owner, loader -> received += owner to loader }
                assertEquals(listOf(context to pluginLoader, context to pluginLoader), received)
                logs.verify { Log.i("GalaxyGlassTools", "GLASS_VOLUME_PLUGIN_DISCOVERED_LOADED") }
            }
        }
    }

    @Test
    fun observeRetriesAfterInitializationAndConstructorStillHandlesReplacements() {
        val received = mutableListOf<Pair<Context, ClassLoader>>()
        val constructor = PluginContextWrapper::class.java.getDeclaredConstructor(Context::class.java, ClassLoader::class.java)
        lateinit var hook: ModernHook.Around
        val stub = Answer { call ->
            if (call.method.name != "aroundMethod") return@Answer RETURNS_DEFAULTS.answer(call)
            assertEquals(constructor, call.arguments[0])
            hook = call.arguments[1] as ModernHook.Around
            ModernHook.Handle {}
        }
        mockStatic(Log::class.java).use {
            mockStatic(ModernHook::class.java, stub).use { hooks ->
                val discovery = VolumePluginDiscovery(app, hostLoader, null)
                hooks.verify { ModernHook.deoptimize(PluginHandler::class.java.getDeclaredMethod(
                    "handleLoadPlugin", ComponentName::class.java,
                )) }
                val manager = Manager(mClassLoaders = mapOf(SOUND_ASSISTANT to pluginLoader))
                Dependency.sDependency = Dependency(manager)
                whenever(app.createPackageContext(SOUND_ASSISTANT, 0)).thenReturn(context)
                discovery.observe { owner, loader -> received += owner to loader }
                verify(app).createPackageContext(SOUND_ASSISTANT, 0)
                val replacement = mock(Context::class.java)
                whenever(replacement.packageName).thenReturn(SOUND_ASSISTANT)
                val chain = mock(Chain::class.java)
                // フォールバックで取得した Context だけが回収されてもフックを二重に登録しない。
                (discovery.stateForReload()[0] as WeakReference<*>).clear()
                whenever(chain.getArg(0)).thenReturn(replacement)
                whenever(chain.getArg(1)).thenReturn(pluginLoader)
                hook.run(chain)
                whenever(chain.getArg(1)).thenReturn(hostLoader)
                repeat(2) { hook.run(chain) }
                assertEquals(listOf(context to pluginLoader, replacement to hostLoader), received)
            }
        }
    }

    @Test
    fun missingSamsungClassesPreserveValidReloadState() {
        val isolated = object : ClassLoader(null) {}
        val received = mutableListOf<Pair<Context, ClassLoader>>()
        mockStatic(Log::class.java).use {
            val previous = arrayOf(WeakReference(context), WeakReference(pluginLoader))
            VolumePluginDiscovery(app, isolated, previous).observe { owner, loader -> received += owner to loader }
            VolumePluginDiscovery(app, isolated, null).observe { _, _ -> error("プラグインが存在しない") }
        }
        assertEquals(listOf(context to pluginLoader), received)
        verifyNoInteractions(app)
    }
}
