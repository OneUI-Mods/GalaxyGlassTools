package net.ryuya_dev.galaxyglass

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.ShapeDrawable
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.collection.SparseArrayCompat
import androidx.core.view.OneShotPreDrawListener
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

/** ホームの配置、操作、アニメーションを保ったまま各操作部を装飾する。 */
@RequiresApi(33)
internal class GlassLauncherControls(
    context: Context,
    loader: ClassLoader,
    private val level: () -> Int,
    private val dark: () -> Boolean,
    private val material: GlassMaterial,
    private val onDrawn: () -> Unit,
    private val onSurface: (String, GlassSurfaceStage) -> Unit,
    private val edgeSettingsOnly: Boolean = false,
    private val quickOptionsOnly: Boolean = false,
) {
    private enum class Role(val tag: String) {
        MENU("quick_options"), ARROW("quick_options_arrow"), MENU_TITLE("quick_options_title"),
        TABS("drawer_profile_tabs"), SEARCH("drawer_search"),
        MORE("drawer_more"), FINDER_CARD("finder_card"), FINDER_CHIP("finder_chip"),
        FINDER_INPUT("finder_search"), DRAWER_POPUP("drawer_overflow"), FINDER_POPUP("finder_overflow"),
        DRAWER_SORT("drawer_sort"), RECENTS_OVERFLOW("recents_overflow"), RECENTS_TASK_MENU("recents_task_menu"),
        MULTI_SELECT_MENU("multi_select_menu"), WIDGET_PICKER("widget_picker"), WIDGET_SEARCH("widget_search"),
        WIDGET_STACK_EDITOR("widget_stack_editor"), FOLDER_STYLE("folder_style"), TASKBAR_TIPS("taskbar_tips"),
        TASKBAR_OVERFLOW("taskbar_overflow"), HOME_CONTEXT_MENU("home_context_menu"),
        DEX_CONTEXT_MENU("dex_context_menu"), DEX_WELLBEING("dex_wellbeing"), TASKBAR("taskbar"),
        OVERLAY_SEARCH("overlay_apps_search"), HOME_FINDER("home_finder"), HOME_LAYOUT_TIP("home_layout_tip"),
        MULTI_SELECT_ACTION("multi_select_action"), WIDGET_STACK_ADD("widget_stack_add"), LARGE_FOLDER("large_folder"),
        PAGE_EDIT("home_page_edit"), PICKER_SELECTION("folder_picker_selection"), DRAG_GUIDE("drawer_drag_guide"),
        WIDGET_PICKER_SEARCH("widget_picker_search"), FOLDER_TASKBAR_DIALOG("folder_taskbar_dialog"),
        WIDGET_PREVIEW_GROUP("widget_preview_group"), PAGE_EDIT_ACTION("home_page_edit_action"),
        WIDGET_PICKER_SHEET("widget_picker_sheet"), WINDOW_OPTIONS("window_options"),
        FINDER_RESULT("finder_result"), DESKTOP_TASK_SWITCHER("desktop_task_switcher"),
        DESKTOP_TIP("desktop_tip"), EDGE_PANEL("edge_panel"), EDGE_SETTINGS("edge_settings"),
    }

    private data class PlateAnchor(val viewId: Int, val role: Role, val parent: Boolean = false)
    private data class TitleAdjustment(val width: Int, val endMargin: Int, val addedWidth: Int)

    private val views = WeakHashMap<View, Binding>()
    private val optionScreens = WeakHashMap<ViewGroup, QuickOptionScreen>()
    private class ActionWatch(var preDraw: OneShotPreDrawListener? = null)
    private val pageActions = WeakHashMap<ViewGroup, WeakReference<ActionWatch>>()
    private val actionRows = WeakHashMap<ViewGroup, Unit>()
    private val actionLayout = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        bindPageActions(view as ViewGroup)
    }
    private val actionAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = releasePageActions(view as ViewGroup)
    }
    private val optionAccess = mutableMapOf<Class<*>, QuickOptionAccess>()
    private val optionTitleAccess = mutableMapOf<Class<*>, java.lang.reflect.Method>()
    private val reported = mutableSetOf<Role>()
    private val main = Handler(Looper.getMainLooper())
    private val launcher = context.packageName
    private val resources = context.resources
    private val optionId = id("quickoption_container")
    private val optionTitleId = id("quickoption_title_container")
    private val optionActionsId = id("global_option_container")
    private val optionLabelId = id("global_option_label")
    private val homeScreenId = id("home_screen")
    private val pageActionsId = id("page_action_layout")
    private val widgetPreviewGroupId = id("list_expand")
    private val tabsId = id("workspace_tab_layout")
    private val searchId = id("app_search_wrapper")
    private val searchBackgroundId = id("backgroundContainer")
    private val drawerId = id("apps_screen")
    private val moreId = id("more_icon_button")
    private val moreContainerId = id("more_button_container")
    private val finderInputId = id("input_area")
    private val finderBackgroundId = id("search_background")
    private val sortPlateId = id("inner_blur_view")
    private val persistentPlates = mapOf(
        id("finderContainer") to Role.HOME_FINDER,
        id("task_bar_bg") to Role.TASKBAR,
        id("search_bar_background_active") to Role.OVERLAY_SEARCH,
        id("search_bar_background_deactive") to Role.OVERLAY_SEARCH,
    ).filterKeys { it != 0 }
    private val nativePlates = buildMap<Int, MutableList<PlateAnchor>> {
        fun add(layout: String, view: String?, role: Role, parent: Boolean = false) {
            if (edgeSettingsOnly && role != Role.EDGE_SETTINGS) return
            val layoutId = resources.getIdentifier(layout, "layout", launcher)
            val viewId = view?.let(::id) ?: View.NO_ID
            if (layoutId != 0 && viewId != 0) {
                getOrPut(layoutId, ::mutableListOf).add(PlateAnchor(viewId, role, parent))
            }
        }
        add("quickoption_container", "quickoption_container", Role.MENU)
        add("window_options", "window_options_menu", Role.WINDOW_OPTIONS)
        add("add_widget_view", "add_widget_coordinator", Role.WIDGET_PICKER_SHEET)
        add("widget_list_view_tablet", "widget_container", Role.WIDGET_PICKER_SHEET)
        add("widget_list_view_tablet", "sesl_search_bar", Role.WIDGET_PICKER_SEARCH)
        add("searchscreen_pot_view", "see_more_results_button", Role.FINDER_RESULT)
        add("drag_out_guide", "drag_out_guide", Role.DRAG_GUIDE)
        add("drag_out_guide_bottom", "drag_out_guide", Role.DRAG_GUIDE)
        add("task_switcher_pot_view", "task_switcher_empty_message_container", Role.DESKTOP_TASK_SWITCHER)
        add("task_switcher_pot_view", "task_switcher_task_container", Role.DESKTOP_TASK_SWITCHER)
        add("new_desktop_help_tips_layout", "bubble_bg_left", Role.DESKTOP_TIP)
        add("new_desktop_help_tips_layout", "bubble_bg_right", Role.DESKTOP_TIP)
        for (layout in listOf("message_card_item_layout", "call_recording_card_item_layout",
            "search_cp_single_line_card_item_layout")) add(layout, null, Role.FINDER_RESULT)
        add("task_menu_layout", "content", Role.RECENTS_TASK_MENU)
        add("page_edit_panel", "page_edit_panel", Role.PAGE_EDIT)
        add("drag_guide_top_panel", "drag_guide_top_container", Role.DRAG_GUIDE)
        add("drag_guide_bottom_panel", "drag_guide_bottom_container", Role.DRAG_GUIDE)
        add("selected_header_view", null, Role.PICKER_SELECTION)
        add("widget_list_view", "searchViewContainer", Role.WIDGET_PICKER_SEARCH)
        add("widget_list_view", "sesl_search_bar", Role.WIDGET_PICKER_SEARCH)
        add("list_expand", "list_expand", Role.WIDGET_PREVIEW_GROUP)
        add("list_expand_container", "list_expand", Role.WIDGET_PREVIEW_GROUP)
        add("widget_search_bar", "search_edit", Role.WIDGET_SEARCH, parent = true)
        add("stacked_widget_edit_container", "stacked_widget_edit_view_pager", Role.WIDGET_STACK_EDITOR)
        add("folder_setting_container", "folder_color_setting_container", Role.FOLDER_STYLE)
        add("taskbar_tips", "tips_container", Role.TASKBAR_TIPS)
        add("more_task_pot_main", "recycler_view_container", Role.TASKBAR_OVERFLOW)
        add("layout_taskbar_pot_view", "task_bar_bg", Role.TASKBAR)
        add("layout_taskbar_status_panel", "status_panel_container", Role.TASKBAR)
        add("edge_panel_view", "panel_root_view", Role.EDGE_PANEL)
        add("apps_panel_main_layout", "apps_panel_main_root", Role.EDGE_PANEL)
        add("setting_edge_panel", null, Role.EDGE_SETTINGS)
        add("edge_panel_routine_setting_layout", null, Role.EDGE_SETTINGS)
        add("dex_digital_well_being_layout", "banner", Role.DEX_WELLBEING)
        add("home_layout_adjusted_tip_layout", "tip_container", Role.HOME_LAYOUT_TIP)
        add("indicator_search_layout", "finderContainer", Role.HOME_FINDER)
        add("overlay_apps_search_bar", "search_bar_background_active", Role.OVERLAY_SEARCH)
        add("overlay_apps_search_bar", "search_bar_background_deactive", Role.OVERLAY_SEARCH)
        add("overlay_apps_search_bar_land_icon", "overlay_apps_search_icon", Role.OVERLAY_SEARCH, parent = true)
        add("overlay_apps_sip_search_bar", "app_sip_search_edit_text", Role.OVERLAY_SEARCH, parent = true)
        add("folder_setting_title", "title", Role.FOLDER_STYLE)
        add("folder_setting_container", "preview_folder_layout", Role.FOLDER_STYLE)
        add("delete_folder_dialog_from_taskbar", null, Role.FOLDER_TASKBAR_DIALOG)
        add("stacked_widget_edit_plus_page", "stacked_widget_add_button", Role.WIDGET_STACK_ADD)
        for (button in listOf("uninstall", "remove_shortcut", "create_folder", "cancel")) {
            add("multi_select_panel", "multi_select_${button}_button", Role.MULTI_SELECT_ACTION)
        }
    }
    private val menuRadiusId = resources.getIdentifier("quick_option_round_corner_radius", "dimen", launcher)
    private val largeFolderRadiusId = resources.getIdentifier("enforced_rounded_corner_max_radius", "dimen", launcher)
    private val nativeCrop = if (edgeSettingsOnly) null else runCatching { NativeCrop() }.getOrNull()
    private var quickOptionType: Class<out ViewGroup>? = null
    private var largeFolderType: Class<out View>? = null
    private var findLargeFolder: ((View) -> Unit)? = null
    private var tabIndicator: Class<out View>? = null
    private var reportedError = false
    private var reportedFrostedMenu = false
    private var tips: GlassSamsungTips? = null
    private var retired = false

    init {
        if (quickOptionsOnly) {
            install("quick_options") { hookQuickOptions(loader) }
        } else {
            install("launcher_plates") { hookLauncherPlates() }
            if (!edgeSettingsOnly) installMainLauncherHooks(context, loader)
        }
    }

    private fun installMainLauncherHooks(context: Context, loader: ClassLoader) {
        install("quick_options") { hookQuickOptions(loader) }
        install("widget_picker") { hookWidgetListBackground(loader) }
        install("widget_preview_group") { hookWidgetPreviewGroup(loader) }
        install("drawer_profile_indicator") { hookTabIndicator(loader) }
        install("drawer_search_binding") { hookDrawerSearchBinding(loader) }
        install("finder_plates") { hookFinderPlates(loader) }
        install("overflow_menus") { hookOverflowMenus(loader) }
        install("recents_task_menu") { hookRecentsTaskMenu(loader) }
        install("large_folder") { hookLargeFolder(loader) }
        install(SAMSUNG_TOOLTIP) {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            tips = GlassSamsungTips(level, allowsSource = { keyguard?.isKeyguardLocked == false }) {
                onSurface(SAMSUNG_TOOLTIP, GlassSurfaceStage.DRAWN)
                onDrawn()
            }
        }
    }

    private fun id(name: String) = resources.getIdentifier(name, "id", launcher)

    private fun ownsResource(owner: Resources, id: Int): Boolean =
        id > 0 && (owner === resources || runCatching { owner.getResourcePackageName(id) }.getOrNull() == launcher)

    private fun isWidgetContent(view: View): Boolean {
        var parent: View? = view
        while (parent != null) {
            if (isHomeWidgetBoundary(parent)) return true
            parent = parent.parent as? View
        }
        return false
    }

    private fun install(name: String, add: () -> Unit) {
        runCatching(add).onFailure { HookEntry.log("GLASS_HOME_CONTROL_UNAVAILABLE $name ${it.javaClass.simpleName}") }
    }

    private fun hookQuickOptions(loader: ClassLoader) {
        check(optionId != 0 && optionTitleId != 0)
        val popup = DexSymbols.findClass("com.honeyspace.ui.common.quickoption.QuickOptionPopup", false, loader)
            .asSubclass(ViewGroup::class.java)
        val home = DexSymbols.findClass("com.honeyspace.ui.honeypots.homescreen.presentation.HomeView", false, loader)
            .asSubclass(ViewGroup::class.java)
        val layout = home.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType)
        check(layout.returnType == Void.TYPE && !Modifier.isStatic(layout.modifiers))
        val access = QuickOptionAccess(popup)
        ModernHook.aroundMethod(layout) { chain ->
            val result = chain.proceed()
            safely { watchOptionScreen(chain.thisObject as ViewGroup, popup) }
            result
        }
        optionAccess[popup] = access
        optionTitleAccess[access.title.type] = access.editText
        quickOptionType = popup
    }

    private class QuickOptionAccess(type: Class<*>) {
        private fun viewField(owner: Class<*>, name: String, viewType: Class<out View>) =
            owner.getDeclaredField(name).apply {
                check(viewType.isAssignableFrom(type) && !Modifier.isStatic(modifiers))
                isAccessible = true
            }

        val container = viewField(type, "quickOptionContainer", ViewGroup::class.java)
        val title = viewField(type, "titleView", LinearLayout::class.java)
        val arrow = viewField(type, "arrow", View::class.java)
        val anchor = type.getMethod("getOriginalItemInfo").apply {
            check(returnType.name == "com.honeyspace.common.interfaces.quickoption.PopupAnchorInfo" &&
                !Modifier.isStatic(modifiers))
        }
        val isFolder = anchor.returnType.getMethod("isFolderItem").apply {
            check(returnType == Boolean::class.javaPrimitiveType && !Modifier.isStatic(modifiers))
        }

        val editText = titleEditTextGetter(title.type)
    }

    private fun quickOptionAccess(popup: View): QuickOptionAccess =
        optionAccess.getOrPut(popup.javaClass) { QuickOptionAccess(popup.javaClass) }

    private fun isFolderMenu(header: View): Boolean {
        val popupName = quickOptionType?.name ?: return false
        var parent = header.parent as? View
        while (parent != null && parent.javaClass.name != popupName) parent = parent.parent as? View
        val popup = parent ?: return false
        val access = quickOptionAccess(popup)
        return access.isFolder.invoke(access.anchor.invoke(popup)) == true
    }

    private fun hookWidgetListBackground(loader: ClassLoader) {
        val list = DexSymbols.findClass(
            "com.honeyspace.ui.honeypots.widgetlist.presentation.ListRecyclerView", false, loader,
        )
        val type = list.getMethod("getWidgetListBackground").returnType.asSubclass(Drawable::class.java)
        val fill = type.declaredFields.single { Drawable::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }
        val outline = Outline()
        val bounds = Rect()
        val radii = FloatArray(8)
        val draw = type.getDeclaredMethod("draw", Canvas::class.java)
        ModernHook.aroundMethod(draw) { chain ->
            val drawable = chain.thisObject as Drawable
            val host = drawable.callback as? View ?: return@aroundMethod chain.proceed()
            if (!list.isInstance(host) || isWidgetContent(host)) return@aroundMethod chain.proceed()
            val strength = visibleStrength(host, Role.WIDGET_PICKER)
            val canvas = chain.getArg(0) as Canvas
            if (strength <= 0 || !canvas.isHardwareAccelerated) return@aroundMethod chain.proceed()
            val stock = fill.get(drawable) as? Drawable ?: return@aroundMethod chain.proceed()
            val alpha = stock.alpha
            val result = try {
                stock.alpha = (alpha * (1f - 0.005f * strength)).roundToInt()
                chain.proceed()
            } finally {
                stock.alpha = alpha
            }
            safely {
                // おすすめ欄の下では、内側の背景が表示中の先頭行と一緒に移動する。
                bounds.set(stock.bounds)
                if (bounds.isEmpty || !bounds.intersect(drawable.bounds)) return@safely
                outline.setEmpty()
                stock.getOutline(outline)
                val radius = outline.radius.takeIf { it > 0f } ?: 24f * host.resources.displayMetrics.density
                radii.fill(radius)
                material.drawSurface(canvas, bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
                    bounds.bottom.toFloat(), radii, strength, dark(), fill = true, rim = true,
                    profile = GlassMaterial.Profile.SYSTEM_SURFACE)
                didDraw(Role.WIDGET_PICKER)
            }
            result
        }
    }

    private fun hookWidgetPreviewGroup(loader: ClassLoader) {
        if (widgetPreviewGroupId == 0) return
        val container = DexSymbols.findClass(
            "com.honeyspace.ui.honeypots.widgetlist.presentation.ListExpandContainer", false, loader,
        )
        val applyBackground = container.getDeclaredMethod("setListExpandBackground", Boolean::class.javaPrimitiveType)
        ModernHook.aroundMethod(applyBackground) { chain ->
            val result = chain.proceed()
            safely {
                val group = chain.thisObject as ViewGroup
                group.findViewById<View>(widgetPreviewGroupId)?.let { refresh(it, Role.WIDGET_PREVIEW_GROUP) }
            }
            result
        }
    }

    private fun spaceBeforeTitleButton(header: LinearLayout, label: TextView): Int {
        var space = 0
        for (index in header.indexOfChild(label) + 1 until header.childCount) {
            val sibling = header.getChildAt(index)
            if (sibling.visibility == View.VISIBLE) break
            if (sibling.visibility == View.INVISIBLE) {
                val params = sibling.layoutParams as? LinearLayout.LayoutParams ?: break
                if (params.width <= 0 || params.weight != 0f) break
                space += params.width
            }
        }
        val gap = (8 * header.resources.displayMetrics.density).roundToInt()
        return (space - gap).coerceAtLeast(0)
    }

    private fun hookRecentsTaskMenu(loader: ClassLoader) {
        if (!DexSymbols.isReviewedStock(loader)) return
        val owner = DexSymbols.findClass("ig.m", false, loader).asSubclass(PopupWindow::class.java)
        val target = DexSymbols.findClass("ig.l", false, loader)
        val show = owner.getDeclaredMethod("b", View::class.java, target)
        val plateId = id("content")
        check(plateId != 0)
        ModernHook.aroundMethod(show) { chain ->
            val result = chain.proceed()
            safely {
                val menu = chain.thisObject as PopupWindow
                if (menu.isShowing) menu.contentView.findViewById<View>(plateId)?.let {
                    refresh(it, Role.RECENTS_TASK_MENU)
                }
            }
            result
        }
    }

    private fun hookLargeFolder(loader: ClassLoader) {
        val root = "com.honeyspace.ui.honeypots.folder.presentation"
        val folder = try {
            DexSymbols.findClass("$root.large.LargeFolderContainer", false, loader)
        } catch (_: ClassNotFoundException) {
            DexSymbols.findClass("$root.LargeFolderContainer", false, loader)
        }.asSubclass(View::class.java)
        val readBackgrounds = resolveLargeFolderBackgroundReader(folder)
        val find: (View) -> Unit = { view ->
            if (folder.isInstance(view)) safely {
                val layers = readBackgrounds(view) ?: return@safely
                (layers.firstOrNull() as? View)?.let { watch(it, Role.LARGE_FOLDER) }
            }
        }
        // 初期化メソッドを特定できない場合も、既存ビューの走査から背景を検出する。
        largeFolderType = folder
        findLargeFolder = find
        val observer = runCatching {
            DexSymbols.findClass("com.honeyspace.common.interfaces.BlurObserverManager", false, loader)
        }.getOrNull()
        val style = DexSymbols.findClass("com.honeyspace.sdk.source.entity.SpannableStyle", false, loader)
        val setup = findLargeFolderSetupMethod(folder, observer, style) ?: run {
            if (observer == null || !DexSymbols.isReviewedStock(loader)) return
            val model = DexSymbols.findClass("vb.j0", false, loader)
            folder.getDeclaredMethod("u", model, observer, style, java.lang.Integer.TYPE)
        }
        ModernHook.aroundMethod(setup) { chain ->
            val result = chain.proceed()
            find(chain.thisObject as View)
            result
        }
    }

    private fun hookLauncherPlates() {
        val sortLayout = resources.getIdentifier("sort_popup", "layout", launcher)
        val pageActionLayout = resources.getIdentifier("page_action_layout", "layout", launcher)
        val layouts = if (edgeSettingsOnly) emptySet() else setOf("vertical_apps_tab_layout", "applist_tab_layout", "app_search_wrapper", "appscreen",
            "input_layout", "sort_popup", "page_action_layout")
            .map { resources.getIdentifier(it, "layout", launcher) }.filter { it != 0 }.toSet()
        check(layouts.isNotEmpty() || nativePlates.isNotEmpty())
        val inflate = LayoutInflater::class.java.getMethod(
            "inflate", Int::class.javaPrimitiveType, ViewGroup::class.java, Boolean::class.javaPrimitiveType,
        )
        ModernHook.aroundMethod(inflate) { chain ->
            val layout = chain.getArg(0) as Int
            val plates = nativePlates[layout]
            if (plates == null && layout !in layouts) return@aroundMethod chain.proceed()
            val inflater = chain.thisObject as LayoutInflater
            if (!ownsResource(inflater.context.resources, layout)) return@aroundMethod chain.proceed()
            val parent = chain.getArg(1) as? ViewGroup
            val firstChild = parent?.childCount ?: 0
            val result = chain.proceed()
            safely {
                fun inspect(view: View) {
                    when {
                        plates != null -> {
                            for (plate in plates) {
                                val anchor = if (plate.viewId == View.NO_ID) view else view.findViewById<View>(plate.viewId)
                                val target = if (plate.parent) anchor?.parent as? View else anchor
                                if (target != null) watch(target, plate.role)
                            }
                        }
                        layout == sortLayout && sortPlateId != 0 ->
                            view.findViewById<View>(sortPlateId)?.let { watch(it, Role.DRAWER_SORT) }
                        layout == pageActionLayout && view is ViewGroup -> watchPageActions(view)
                        else -> findDrawerControl(view)
                    }
                }
                if (parent != null && result === parent) {
                    for (index in firstChild until parent.childCount) inspect(parent.getChildAt(index))
                } else if (result is View) inspect(result)
            }
            result
        }
    }

    private fun hookDrawerSearchBinding(loader: ClassLoader) {
        if (!DexSymbols.isReviewedStock(loader)) return
        val controller = DexSymbols.findClass("s8.n", false, loader)
        val binding = controller.getDeclaredField("e").apply { isAccessible = true }
        val background = binding.type.getDeclaredField("g").apply { isAccessible = true }
        check(View::class.java.isAssignableFrom(background.type))
        val bindBackground = controller.getDeclaredMethod("a", Boolean::class.javaPrimitiveType)
        ModernHook.aroundMethod(bindBackground) { chain ->
            val result = chain.proceed()
            safely {
                val target = binding.get(chain.thisObject)?.let { background.get(it) as? View }
                if (target != null) refresh(target, Role.SEARCH)
            }
            result
        }
    }

    private fun hookFinderPlates(loader: ClassLoader) {
        // Finder が取得した描画オブジェクトだけを追跡し、ほかの背景に影響させない。
        val plateResources = SparseArrayCompat<Role>().apply {
            for ((name, role) in listOf("search_card_background" to Role.FINDER_CARD,
                "search_card_chip_background" to Role.FINDER_CHIP)) {
                for (suffix in listOf("", "_light", "_medium", "_dark")) {
                    val id = resources.getIdentifier(name + suffix, "drawable", launcher)
                    if (id != 0) put(id, role)
                }
            }
        }
        check(plateResources.size() != 0)
        val pending = WeakHashMap<Drawable, Role>()
        val main = Looper.getMainLooper()
        val load = Resources::class.java.getMethod("getDrawable", Int::class.javaPrimitiveType, Resources.Theme::class.java)
        val assign = View::class.java.getMethod("setBackground", Drawable::class.java)
        if (DexSymbols.isReviewedStock(loader)) {
            for (owner in listOf("j7.j0", "j7.m", "j7.q", "j7.w", "k7.a")) {
                runCatching {
                    val type = DexSymbols.findClass(owner, false, loader)
                    val method = if (owner == "k7.a") "z" else "r"
                    type.declaredMethods.filter { it.name == method }.forEach(ModernHook::deoptimize)
                }
            }
        }
        val capture = ModernHook.aroundMethod(load) { chain ->
            val result = chain.proceed()
            val resourceId = chain.getArg(0) as Int
            val role = plateResources[resourceId]
            if (role != null && main.isCurrentThread && result is Drawable &&
                ownsResource(chain.thisObject as Resources, resourceId)) pending[result] = role
            result
        }
        try {
            ModernHook.aroundMethod(assign) { chain ->
                val result = chain.proceed()
                if (!main.isCurrentThread) return@aroundMethod result
                val view = chain.thisObject as View
                val nativeInput = finderBackgroundId != 0 && view.id == finderBackgroundId
                val hasPending = pending.isNotEmpty()
                if (!nativeInput && !hasPending) return@aroundMethod result
                val stock = chain.getArg(0) as? Drawable ?: return@aroundMethod result
                val role = when {
                    nativeInput && ownsResource(view.resources, view.id) &&
                        (stock is ColorDrawable || stock is GradientDrawable || stock is InsetDrawable) -> Role.FINDER_INPUT
                    hasPending -> pending[stock]
                    else -> null
                }
                if (role != null) safely { refresh(view, role) }
                result
            }
        } catch (error: Throwable) {
            capture.unhook()
            throw error
        }
    }

    private fun hookOverflowMenus(loader: ClassLoader) {
        val popup = DexSymbols.findClass("androidx.appcompat.widget.PopupMenu", false, loader)
        val show = popup.getMethod("show")
        val menuList = popup.getMethod("getMenuListView")
        val showing = ThreadLocal<Role>()
        val showHook = ModernHook.aroundMethod(show) { chain ->
            val result = chain.proceed()
            val role = showing.get()
            if (role != null) safely {
                val list = menuList.invoke(chain.thisObject) as? View ?: return@safely
                // PopupWindow の標準背景はメニューのリストの親に描画される。
                val plate = generateSequence(list.parent as? View) { it.parent as? View }
                    .firstOrNull { it.background != null }
                watch(plate ?: list, role)
            }
            result
        }
        var installed = false
        fun bind(role: Role, owner: String, name: String, vararg parameterTypes: Class<*>) {
            install(role.tag) {
                val method = DexSymbols.findClass(owner, false, loader).getDeclaredMethod(name, *parameterTypes)
                ModernHook.deoptimize(method)
                ModernHook.aroundMethod(method) { chain ->
                    val previous = showing.get()
                    showing.set(role)
                    try {
                        chain.proceed()
                    } finally {
                        if (previous == null) showing.remove() else showing.set(previous)
                    }
                }
                installed = true
            }
        }
        bind(Role.DRAWER_POPUP, "com.honeyspace.ui.honeypots.appscreen.presentation.AppscreenPot",
            "showPopupMenu", View::class.java)
        bind(Role.RECENTS_OVERFLOW, "com.honeyspace.ui.honeypots.recentscreen.presentation.RecentscreenPot",
            "showPopupMenu")
        bind(Role.MULTI_SELECT_MENU, "com.honeyspace.ui.common.MultiSelectContextPopupMenu",
            "createAndShowContextPopupMenu", View::class.java, MotionEvent::class.java,
            java.lang.Boolean.TYPE, java.lang.Boolean.TYPE)
        if (DexSymbols.isReviewedStock(loader)) {
            bind(Role.FINDER_POPUP, "g7.h0", "G", View::class.java)
            install("context_menus") {
                val callback = DexSymbols.findClass("kotlin.jvm.functions.Function1", false, loader)
                bind(Role.HOME_CONTEXT_MENU, "kc.b", "b", View::class.java, callback)
                bind(Role.DEX_CONTEXT_MENU, "s9.a", "b", View::class.java, java.lang.Integer.TYPE, Point::class.java, callback)
            }
        }
        if (!installed) showHook.unhook()
    }

    private fun hookTabIndicator(loader: ClassLoader) {
        check(tabsId != 0)
        val type = DexSymbols.findClass("com.google.android.material.tabs.SeslTabRoundRectIndicator", false, loader)
            .asSubclass(View::class.java)
        val color = type.getDeclaredMethod("setSelectedIndicatorColor", Int::class.javaPrimitiveType)
        ModernHook.aroundMethod(color) { chain ->
            val result = chain.proceed()
            safely {
                val view = chain.thisObject as View
                findProfileIndicator(view)
                views[view]?.refresh()
            }
            result
        }
        tabIndicator = type
    }

    private fun findProfileIndicator(view: View) {
        var parent = view.parent as? View
        while (parent != null) {
            if (parent.id == tabsId) {
                watch(view, Role.TABS)
                return
            }
            parent = parent.parent as? View
        }
    }

    /** モジュールの準備完了前に生成された操作部も検出する。 */
    fun find(view: View) {
        val id = view.id
        if (quickOptionsOnly) {
            val popup = quickOptionType ?: return
            if (id == View.NO_ID || id == 0 ||
                (id != optionId && id != homeScreenId && id != drawerId) ||
                !ownsResource(view.resources, id)
            ) return
            if (id == optionId) watch(view, Role.MENU)
            else if (view is ViewGroup) watchOptionScreen(view, popup)
            return
        }
        val isTabIndicator = tabIndicator?.isInstance(view) == true
        val isLargeFolder = largeFolderType?.isInstance(view) == true
        val plate = persistentPlates[id]
        val knownControl = id != View.NO_ID && id != 0 &&
            (id == pageActionsId || id == homeScreenId || id == drawerId || id == optionId ||
                id == tabsId || id == searchId || id == finderInputId || plate != null)
        if (!isTabIndicator && !isLargeFolder && !knownControl) return
        // ガラス効果の候補に絞ってリソースの所有元を確認する。
        if (id != View.NO_ID && !ownsResource(view.resources, id)) return
        if (isTabIndicator) findProfileIndicator(view)
        if (isLargeFolder) findLargeFolder?.invoke(view)
        if (pageActionsId != 0 && id == pageActionsId && view is ViewGroup) watchPageActions(view)
        val popup = quickOptionType
        if (popup != null && (id == homeScreenId || id == drawerId) && view is ViewGroup) {
            watchOptionScreen(view, popup)
        }
        plate?.let { watch(view, it) }
        findDrawerControl(view)
    }

    private fun bindPageActions(row: ViewGroup) = safely {
        for (index in 0 until row.childCount) {
            val child = row.getChildAt(index)
            // Home Up の DIY ラベルは標準の画像ボタン 2 個の隣に追加される。
            if (child is LinearLayout || child is TextView) watch(child, Role.PAGE_EDIT_ACTION)
        }
    }

    private fun watchPageActions(row: ViewGroup) {
        if (actionRows.put(row, Unit) != null) return
        row.addOnLayoutChangeListener(actionLayout)
        row.addOnAttachStateChangeListener(actionAttachment)
        val watched = WeakReference(row)
        val watch = ActionWatch()
        pageActions[row] = WeakReference(watch)
        watch.preDraw = OneShotPreDrawListener.add(row) {
            watch.preDraw = null
            val host = watched.get() ?: return@add
            if (pageActions.remove(host)?.get() === watch) bindPageActions(host)
        }
    }

    private fun releasePageActions(row: ViewGroup) {
        pageActions.remove(row)?.get()?.let {
            it.preDraw?.removeListener()
            it.preDraw = null
        }
        actionRows.remove(row)
        row.removeOnLayoutChangeListener(actionLayout)
        row.removeOnAttachStateChangeListener(actionAttachment)
    }

    private fun watchOptionScreen(view: ViewGroup, popupType: Class<out ViewGroup>) {
        if (view in optionScreens) return
        val screen = QuickOptionScreen(view, popupType)
        optionScreens[view] = screen
        view.addOnAttachStateChangeListener(screen)
        if (view.isAttachedToWindow) screen.onViewAttachedToWindow(view)
    }

    private inner class QuickOptionScreen(host: ViewGroup, private val popupType: Class<out ViewGroup>) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private val popupName = popupType.name
        private val screen = WeakReference(host)
        private var observer: ViewTreeObserver? = null
        private var lastPopup = WeakReference<View>(null)

        override fun onViewAttachedToWindow(view: View) {
            observer = view.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        }

        override fun onViewDetachedFromWindow(view: View) {
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
            lastPopup.clear()
        }

        override fun onPreDraw(): Boolean {
            safely { bindPopup() }
            return true
        }

        private fun bindPopup() {
            val host = screen.get() ?: return
            if (level() <= 0 || !host.isShown) return
            // 画面内のメニューは表示中の画面の直下に配置される。
            for (index in host.childCount - 1 downTo 0) {
                val child = host.getChildAt(index)
                if (child !is ViewGroup) continue
                val childClass = child.javaClass
                if (childClass !== popupType && childClass.name != popupName) continue
                if (lastPopup.get() === child) return
                lastPopup = WeakReference(child)
                // ホームの種類ごとに同名のクラスが読み込まれるため、実際のポップアップから解決する。
                val access = quickOptionAccess(child)
                (access.container.get(child) as? View)?.let { refresh(it, Role.MENU) }
                (access.title.get(child) as? View)?.let { refresh(it, Role.MENU_TITLE) }
                (access.arrow.get(child) as? View)?.let { refresh(it, Role.ARROW) }
                return
            }
            lastPopup.clear()
        }
    }

    private fun findDrawerControl(view: View) {
        if (view.id == View.NO_ID || view.id == 0) return
        when (view.id) {
            optionId -> watch(view, Role.MENU)
            tabsId -> if (tabIndicator == null) watch(view, Role.TABS)
            searchId -> if (searchBackgroundId != 0) {
                view.findViewById<View>(searchBackgroundId)?.let { watch(it, Role.SEARCH) }
            }
            finderInputId -> if (finderBackgroundId != 0) {
                view.findViewById<View>(finderBackgroundId)?.let { watch(it, Role.FINDER_INPUT) }
            }
            drawerId -> if (moreId != 0 && moreContainerId != 0 && searchBackgroundId != 0) {
                view.findViewById<View>(moreId)?.findViewById<View>(moreContainerId)
                    ?.findViewById<View>(searchBackgroundId)?.let { watch(it, Role.MORE) }
            }
        }
    }

    fun stateForReload(): Array<Array<Any>> = views.snapshotPairs().map { (view, binding) ->
        arrayOf<Any>(WeakReference(view), binding.role.name)
    }.toTypedArray()

    fun reconnect(saved: Any?) {
        for (item in (saved as? Array<*>).orEmpty()) {
            val pair = item as? Array<*> ?: continue
            val view = (pair.getOrNull(0) as? WeakReference<*>)?.get() as? View ?: continue
            val role = Role.entries.firstOrNull { it.name == pair.getOrNull(1) } ?: continue
            if (quickOptionsOnly && (quickOptionType == null ||
                    (role != Role.MENU && role != Role.MENU_TITLE && role != Role.ARROW))) continue
            watch(view, role)
        }
    }

    fun close() {
        retired = true
        main.removeCallbacksAndMessages(null)
        for ((view, binding) in views.snapshotPairs()) {
            view.removeOnAttachStateChangeListener(binding)
            binding.onViewDetachedFromWindow(view)
        }
        views.clear()
        for ((view, binding) in optionScreens.snapshotPairs()) {
            view.removeOnAttachStateChangeListener(binding)
            binding.onViewDetachedFromWindow(view)
        }
        optionScreens.clear()
        actionRows.snapshotKeys().forEach(::releasePageActions)
        tips?.close()
    }

    fun refresh() {
        tips?.refresh()
        views.snapshotValues().forEach(Binding::refresh)
    }

    private fun refresh(view: View, role: Role) {
        watch(view, role)
        views[view]?.refresh()
    }

    private fun watch(view: View, role: Role) {
        if (retired) return
        if (!main.looper.isCurrentThread) {
            main.post { safely { watch(view, role) } }
            return
        }
        if (views.containsKey(view) || isWidgetContent(view)) return
        val binding = Binding(view, role)
        views[view] = binding
        onSurface(role.tag, GlassSurfaceStage.FOUND)
        view.addOnAttachStateChangeListener(binding)
        if (view.isAttachedToWindow) binding.onViewAttachedToWindow(view)
    }

    private fun visibleStrength(view: View, role: Role): Int {
        if (!view.isAttachedToWindow || !view.isShown) return 0
        val display = view.display ?: return 0
        if (display.displayId != 0 && role !in secondaryDisplayRoles) return 0
        val params = view.rootView.layoutParams as? WindowManager.LayoutParams ?: return 0
        if (params.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return 0
        return level()
    }

    private fun didDraw(role: Role) {
        if (reported.add(role)) {
            HookEntry.log("GLASS_HOME_CONTROL_DRAWN ${role.tag}")
            onSurface(role.tag, GlassSurfaceStage.DRAWN)
            onDrawn()
        }
    }

    private fun safely(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            if (!reportedError) {
                reportedError = true
                HookEntry.log("GLASS_HOME_CONTROL_FAILED ${error.javaClass.simpleName}")
            }
        }
    }

    private inner class Binding(view: View, val role: Role) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener,
        ViewTreeObserver.OnGlobalFocusChangeListener {
        private val view = WeakReference(view)
        private val effect = when (role) {
            Role.MENU, Role.ARROW, Role.MENU_TITLE -> null
            else -> GlassSystemSurfaceEffect(material, false) { didDraw(role) }
        }
        private var menu: MenuPlate? = null
        private var attenuated: Drawable? = null
        private var originalAlpha = 255
        private var appliedAlpha: Int? = null
        private var titleAdjustment: TitleAdjustment? = null
        private var menuLabels: WeakHashMap<TextView, Int>? = null
        private var firstDraw: OneShotPreDrawListener? = null

        override fun onViewAttachedToWindow(view: View) {
            view.addOnLayoutChangeListener(this)
            if (role == Role.MENU_TITLE) view.viewTreeObserver.addOnGlobalFocusChangeListener(this)
            firstDraw?.removeListener()
            firstDraw = OneShotPreDrawListener.add(view, ::refresh)
        }

        override fun onViewDetachedFromWindow(view: View) {
            firstDraw?.removeListener()
            firstDraw = null
            view.removeOnLayoutChangeListener(this)
            if (role == Role.MENU_TITLE) {
                view.viewTreeObserver.removeOnGlobalFocusChangeListener(this)
                updateFolderTitle(view, 0)
            }
            effect?.restore(view)
            restoreMenu(view)
            restoreTint()
        }

        override fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) = refresh()

        override fun onGlobalFocusChanged(oldFocus: View?, newFocus: View?) {
            val header = view.get() ?: return
            if (oldFocus?.parent === header || newFocus?.parent === header) refresh()
        }

        fun refresh() = safely {
            val host = view.get() ?: return@safely
            val strength = if (isWidgetContent(host)) 0 else visibleStrength(host, role)
            when (role) {
                Role.MENU -> if (strength <= 0) restoreMenu(host) else {
                    attachMenu(host)
                    fitMenuLabels(host)
                }
                Role.ARROW -> if (strength <= 0) restoreTint() else styleTint(host)
                Role.MENU_TITLE -> {
                    if (strength <= 0) restoreTint() else styleTint(host)
                    updateFolderTitle(host, strength)
                }
                Role.SEARCH, Role.FINDER_INPUT, Role.WIDGET_SEARCH, Role.WIDGET_PICKER_SEARCH, Role.OVERLAY_SEARCH ->
                    effect?.update(host, strength, 30, boundedPlate = true)
                Role.TASKBAR -> effect?.update(host, strength, 12, boundedPlate = true)
                Role.LARGE_FOLDER -> {
                    val resources = host.resources
                    val density = resources.displayMetrics.density
                    val corner = if (largeFolderRadiusId == 0) 24
                    else (resources.getDimension(largeFolderRadiusId) / density).roundToInt()
                    effect?.update(host, strength, corner, keepFill = true)
                }
                Role.MULTI_SELECT_ACTION -> effect?.update(host, strength, 18, keepFill = true)
                Role.FINDER_CHIP, Role.FINDER_RESULT -> effect?.update(host, strength, 18, boundedPlate = true)
                Role.DESKTOP_TIP -> effect?.update(host, strength, 18, keepFill = true)
                Role.DRAWER_SORT -> effect?.update(host, strength, 24, keepFill = true)
                Role.PAGE_EDIT_ACTION -> effect?.update(host, strength, 24, boundedPlate = true)
                Role.MORE -> {
                    val maxSize = 88 * host.resources.displayMetrics.density
                    val buttonStrength = if (host.width <= maxSize && host.height <= maxSize) strength else 0
                    effect?.update(host, buttonStrength, 24, boundedPlate = true)
                }
                else -> effect?.update(host, strength, 24, boundedPlate = true)
            }
        }

        private fun updateFolderTitle(host: View, strength: Int) {
            val header = host as? LinearLayout ?: return
            val getLabel = optionTitleAccess.getOrPut(header.javaClass) {
                titleEditTextGetter(header.javaClass)
            }
            val label = getLabel.invoke(header) as? TextView ?: return
            if (label.parent !== header) return
            val params = label.layoutParams as? LinearLayout.LayoutParams ?: return
            val previous = titleAdjustment?.takeIf {
                params.width == it.width + it.addedWidth && params.marginEnd == it.endMargin - it.addedWidth
            }
            val originalWidth = previous?.width ?: params.width
            val originalMargin = previous?.endMargin ?: params.marginEnd
            val addedWidth = if (strength > 0 && !label.isFocused && originalWidth > 0 &&
                params.weight == 0f && isFolderMenu(header)) {
                val textWidth = ceil(Layout.getDesiredWidth(label.text, label.paint)).toInt() +
                    label.compoundPaddingStart + label.compoundPaddingEnd
                (textWidth - originalWidth).coerceIn(0, spaceBeforeTitleButton(header, label))
            } else 0
            titleAdjustment = if (addedWidth > 0) TitleAdjustment(originalWidth, originalMargin, addedWidth) else null
            if (params.width != originalWidth + addedWidth || params.marginEnd != originalMargin - addedWidth) {
                // 鉛筆アイコンとタップ領域を動かさず、非表示の操作部の空きを使う。
                params.width = originalWidth + addedWidth
                params.marginEnd = originalMargin - addedWidth
                label.layoutParams = params
            }
        }

        private fun attachMenu(host: View) {
            if (host.background === menu && menu != null) {
                menu?.invalidateSelf()
                return
            }
            val stock = host.background ?: return
            if (stock !is ColorDrawable && stock !is GradientDrawable && stock !is InsetDrawable) return
            val density = host.resources.displayMetrics.density
            val radius = if (menuRadiusId == 0) 24f * density else host.resources.getDimension(menuRadiusId)
            val plate = MenuPlate(host, stock, density, radius)
            menu?.release()
            menu = plate
            host.background = plate
        }

        private fun restoreMenu(host: View) {
            menuLabels?.snapshotPairs()?.forEach { (label, gravity) ->
                label.maxLines = 1
                label.gravity = gravity
            }
            menuLabels?.clear()
            val plate = menu ?: return
            if (host.background === plate) host.background = plate.stock
            plate.release()
            menu = null
        }

        private fun fitMenuLabels(host: View) {
            if (optionActionsId == 0 || optionLabelId == 0) return
            val actions = host.findViewById<ViewGroup>(optionActionsId) ?: return
            for (index in 0 until actions.childCount) {
                val label = actions.getChildAt(index).findViewById<TextView>(optionLabelId) ?: continue
                val content = label.parent as? View ?: continue
                val available = content.width - label.compoundPaddingLeft - label.compoundPaddingRight
                if (available <= 0 || label.minLines != 1 || label.maxLines != 1 ||
                    Layout.getDesiredWidth(label.text, label.paint) <= available) continue
                val changed = menuLabels ?: WeakHashMap<TextView, Int>().also { menuLabels = it }
                changed[label] = label.gravity
                label.maxLines = 2
                label.gravity = (label.gravity and Gravity.HORIZONTAL_GRAVITY_MASK.inv() and
                    Gravity.RELATIVE_LAYOUT_DIRECTION.inv()) or Gravity.CENTER_HORIZONTAL
            }
        }

        private fun styleTint(host: View) {
            val stock = host.background
            val supported = if (role == Role.ARROW) stock is ShapeDrawable else stock is ColorDrawable
            if (!supported || stock == null) {
                restoreTint()
                return
            }
            if (attenuated !== stock) {
                restoreTint()
                attenuated = stock
                originalAlpha = stock.alpha
            } else if (stock.alpha != appliedAlpha) originalAlpha = stock.alpha
            val remaining = if (role == Role.MENU_TITLE) .10f else .78f
            val alpha = (originalAlpha * remaining).roundToInt()
            if (stock.alpha != alpha) stock.alpha = alpha
            appliedAlpha = alpha
            didDraw(role)
        }

        private fun restoreTint() {
            val stock = attenuated ?: return
            if (stock.alpha == appliedAlpha) stock.alpha = originalAlpha
            attenuated = null
            appliedAlpha = null
        }
    }

    companion object {
        internal fun resolveLargeFolderBackgroundReader(folder: Class<*>): (Any) -> List<*>? {
            try {
                val controller = folder.getMethod("getBackgroundController")
                val backgrounds = controller.returnType.getMethod("getAllowBackgroundView")
                return { view -> controller.invoke(view)?.let { backgrounds.invoke(it) as? List<*> } }
            } catch (_: NoSuchMethodException) {
                // One UI 8 ではコンテナ自身が背景ビューの一覧を返す。
                val backgrounds = folder.getMethod("getAllowBackgroundView")
                return { view -> backgrounds.invoke(view) as? List<*> }
            }
        }

        /** 第1引数のモデル名に依存せず、残りの引数が一致する唯一のインスタンスメソッドを選ぶ。 */
        internal fun findLargeFolderSetupMethod(folder: Class<*>, observer: Class<*>?, style: Class<*>): Method? =
            folder.declaredMethods.singleOrNull { method ->
                !Modifier.isStatic(method.modifiers) && method.parameterCount == 4 &&
                    method.parameterTypes.let { types ->
                        (types[1] == observer || types[1].name == "com.honeyspace.sdk.BackgroundManager") &&
                            types[2] == style && types[3] == Int::class.javaPrimitiveType
                    }
            }

        private fun titleEditTextGetter(type: Class<*>): java.lang.reflect.Method {
            // One UI 7 では同じ編集用タイトルビューの取得メソッド名が異なる。
            val getter = try {
                type.getMethod("getTitleEditText")
            } catch (_: NoSuchMethodException) {
                type.getMethod("getFolderTitleText")
            }
            check(getter.returnType.name == "com.honeyspace.ui.common.quickoption.QuickOptionTitleEditText" &&
                TextView::class.java.isAssignableFrom(getter.returnType) && !Modifier.isStatic(getter.modifiers))
            return getter
        }

        private val diagnosticNames = Role.entries.mapTo(mutableSetOf()) { it.tag }
        private val secondaryDisplayRoles = setOf(
            Role.DEX_CONTEXT_MENU, Role.DEX_WELLBEING, Role.TASKBAR, Role.TASKBAR_TIPS,
            Role.TASKBAR_OVERFLOW, Role.OVERLAY_SEARCH,
        )

        fun isDiagnosticName(name: String): Boolean = name == SAMSUNG_TOOLTIP || name in diagnosticNames
    }

    private inner class MenuPlate(view: View, val stock: Drawable, density: Float, private val corner: Float) : Drawable() {
        private val host = WeakReference(view)
        private val radii = FloatArray(8)
        private val contour = Path()
        private val fitted = RectF()
        private val frost = MenuFrost(density)

        override fun draw(canvas: Canvas) {
            val view = host.get()
            val strength = if (view == null) 0 else visibleStrength(view, Role.MENU)
            stock.bounds = bounds
            if (view == null || strength <= 0 || bounds.isEmpty || !canvas.isHardwareAccelerated) {
                stock.draw(canvas)
                return
            }
            safely {
                val left = bounds.left.toFloat()
                val top = bounds.top.toFloat()
                val right = bounds.right.toFloat()
                val bottom = bounds.bottom.toFloat()
                val radius = corner.coerceIn(0f, minOf(bounds.width(), bounds.height()) / 2f)
                val night = dark()
                val behind = (view.parent as? ViewGroup)?.getChildAt(0)?.takeUnless { it === view }
                val bitmap = behind?.let { nativeCrop?.bitmap(it) }
                val frosted = bitmap != null && frost.update(bitmap, bounds.width(), bounds.height(), night, strength)
                if (frosted) {
                    fitted.set(bounds)
                    contour.rewind()
                    contour.addRoundRect(fitted, radius, radius, Path.Direction.CW)
                    val saved = canvas.save()
                    try {
                        canvas.clipPath(contour)
                        canvas.translate(left, top)
                        frost.draw(canvas)
                    } finally {
                        canvas.restoreToCount(saved)
                    }
                    if (!reportedFrostedMenu) {
                        reportedFrostedMenu = true
                        HookEntry.log("GLASS_HOME_QUICK_OPTIONS_FROSTED build=${BuildConfig.VERSION_CODE}")
                    }
                } else {
                    frost.release()
                    stock.draw(canvas)
                }
                radii.fill(radius)
                material.drawSurface(canvas, left, top, right, bottom, radii, strength, night,
                    fill = true, rim = true, opacity = .70f)
                didDraw(Role.MENU)
            }
        }

        fun release() = frost.release()

        override fun setAlpha(alpha: Int) = stock.setAlpha(alpha)
        override fun setColorFilter(filter: ColorFilter?) = stock.setColorFilter(filter)
        override fun getPadding(padding: Rect): Boolean = stock.getPadding(padding)
        override fun isStateful(): Boolean = stock.isStateful
        override fun onStateChange(state: IntArray): Boolean = stock.setState(state)
        override fun getOutline(outline: Outline) {
            if (!bounds.isEmpty) outline.setRoundRect(bounds, corner)
        }
        @Deprecated("Required by Drawable")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** メニュー背景の切り抜きだけを再描画し、子ビューの描画リストは維持する。 */
    private class MenuFrost(density: Float) {
        private val node = RenderNode("Quick options background")
        private val destination = RectF()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(.38f) })
        }
        private var bitmap: Bitmap? = null
        private var dark = false
        private var strength = 0

        init {
            val blur = 16f * density
            node.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP))
        }

        fun update(source: Bitmap, width: Int, height: Int, night: Boolean, level: Int): Boolean {
            if (source.isRecycled || source.width < 2 || source.height < 2) return false
            if (bitmap === source && node.width == width && node.height == height && dark == night &&
                strength == level && node.hasDisplayList()) return true

            node.setPosition(0, 0, width, height)
            val scale = maxOf(width.toFloat() / source.width, height.toFloat() / source.height)
            val left = (width - source.width * scale) * .5f
            val top = (height - source.height * scale) * .5f
            destination.set(left, top, width - left, height - top)
            paint.alpha = (56 + level * .60f).roundToInt()
            val canvas = node.beginRecording(width, height)
            try {
                canvas.drawColor(if (night) 0xff222731.toInt() else 0xffe2e9f0.toInt())
                canvas.drawBitmap(source, null, destination, paint)
            } finally {
                node.endRecording()
            }
            bitmap = source
            dark = night
            strength = level
            return true
        }

        fun draw(canvas: Canvas) = canvas.drawRenderNode(node)

        fun release() {
            if (bitmap == null) return
            bitmap = null
            node.discardDisplayList()
        }
    }

    private class NativeCrop {
        private val blurInfo = View::class.java.getDeclaredField("mBlurInfo").apply { isAccessible = true }
        private val mode = blurInfo.type.getMethod("getBlurMode")
        private val capturedBitmap = blurInfo.type.getMethod("getCapturedBitmap")

        fun bitmap(view: View): Bitmap? {
            val info = blurInfo.get(view) ?: return null
            if (mode.invoke(info) != 1) return null
            return (capturedBitmap.invoke(info) as? Bitmap)?.takeUnless(Bitmap::isRecycled)
        }
    }
}
