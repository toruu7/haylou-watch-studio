package com.yingsheng.hayloufun.hr.dials

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.yingsheng.hayloufun.hr.A11y
import com.yingsheng.hayloufun.hr.LiquidGlass
import com.yingsheng.hayloufun.hr.watch.Watch4sBleService
import com.yingsheng.hayloufun.hr.watch.Watch4sProtocol
import com.yingsheng.hayloufun.hr.watch.Watch4sStore
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tab 3 — Unified Obsidian Liquid Glass Watchface Studio (Zero PC · Zero Haylou Fun).
 *
 * 4 Studio Modes:
 *  - Gallery: 26+ built-in Watch 4S dials + saved user presets + starter templates + .bin/.face.zip import + 1-tap Direct BLE Flash
 *  - Fluid: Galaxy Watch 6 Fluid Number customizer with 2D HSV Color Wheel + 1-tap Direct BLE Flash
 *  - Editor: Full mobile WYSIWYG Watchface Studio (11 layer types, touch-drag canvas, 1px D-pad, HSV wheel, custom fonts/photos/GIFs, Watch 4S + RS5 + .face.zip export, 1-tap Direct BLE Flash)
 *  - On Watch: Live 3-slot Watch 4S manager (query 0xB4 10/12, 1-tap switch active 0x19, 1-tap delete 0xB4 13).
 */
class DialsTabController(
    private val context: Context,
    private val onPickPhoto: () -> Unit,
    private val onPickBinOrZip: () -> Unit,
    private val onPickFont: () -> Unit,
    private val onPickGif: () -> Unit,
    private val onOpenSheet: (title: String, subtitle: String?, populate: (LinearLayout, Runnable) -> Unit) -> Unit,
    private val onShowStatus: (String, Int) -> Unit
) : Watch4sBleService.Listener {

    data class CatalogDial(
        val id: String,
        val title: String,
        val category: String,
        val subtitle: String,
        val binAsset: String,
        val previewAsset: String,
        val sizeBytes: Int,
        val sectors: Int
    )

    private val dp = context.resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val watchStore = Watch4sStore(context)

    private var rootScroll: ScrollView? = null
    private var rootCol: LinearLayout? = null

    // Live BLE Flash Banner
    private var flashBannerCard: LinearLayout? = null
    private var tvFlashBannerTitle: TextView? = null
    private var tvFlashBannerMeta: TextView? = null
    private var flashProgFill: View? = null
    private var flashProgRem: View? = null
    private var btnAbortFlash: TextView? = null

    // 4-Mode switcher
    private val modeButtons = ArrayList<TextView>(4)
    private var galleryContainer: LinearLayout? = null
    private var fluidContainer: LinearLayout? = null
    private var editorContainer: LinearLayout? = null
    private var onWatchContainer: LinearLayout? = null
    private var activeMode = 0 // 0=Gallery, 1=Fluid, 2=Editor, 3=On Watch

    // Gallery state
    private var catalog: List<CatalogDial> = emptyList()
    private var selectedCategory = "All"
    private var galleryListWrap: LinearLayout? = null
    private var categoryBarWrap: LinearLayout? = null

    // Fluid Number state
    private var fluidAtlasBitmap: Bitmap? = null
    private var fluidPreviewBitmap: Bitmap? = null
    private var fluidCanvas: WatchfaceCanvasView? = null
    private var tvFluidMeta: TextView? = null
    private var btnFluidFlash: TextView? = null
    private var fluidBgColor = Color.BLACK
    private var fluidH1Color = Color.parseColor("#C8F032")
    private var fluidH0Color = Color.parseColor("#C8F032")
    private var fluidM1Color = Color.parseColor("#C8F032")
    private var fluidM0Color = Color.parseColor("#C8F032")
    private var fluidTarget = 0 // 0=All, 1=Hours, 2=Minutes, 3=BG, 4=H1, 5=H0, 6=M1, 7=M0
    private var fluidTimeIdx = 0
    private val fluidSampleTimes = arrayOf(
        intArrayOf(1, 0, 0, 8),
        intArrayOf(0, 7, 4, 6),
        intArrayOf(1, 2, 3, 4),
        intArrayOf(2, 3, 5, 9)
    )
    private val fluidTargetButtons = LinkedHashMap<Int, TextView>()
    private var fluidSwatchPreview: View? = null
    private var tvFluidHexLabel: TextView? = null

    // Full Mobile WYSIWYG Editor state
    private var editorConfig: WatchfaceConfig = WatchfaceConfig.starterTemplates().first().deepCopy()
    private var editorCanvas: WatchfaceCanvasView? = null
    private var editorPreviewBmp: Bitmap? = null
    private var tvEditorMeta: TextView? = null
    private var tvEditorName: TextView? = null
    private var layerStripWrap: LinearLayout? = null
    private var inspectorWrap: LinearLayout? = null
    private var btnEditorFlash: TextView? = null
    private var selectedLayerKey = "clock"
    private var editorTapScene = 0
    private var editorTimeIdx = 0
    private val editorSampleTimes = arrayOf(Triple(10, 9, 36), Triple(7, 42, 15), Triple(12, 30, 0), Triple(21, 58, 48))
    private var activeTelemDragTarget = "steps" // steps | hr | batt

    // On Watch slots state
    private var slotsListWrap: LinearLayout? = null
    private var tvOnWatchMeta: TextView? = null
    private var btnDisconnectSlots: TextView? = null
    private var tvBrightness: TextView? = null
    private var btnDimmer: TextView? = null
    private var btnBrighter: TextView? = null

    private fun dp(v: Int): Int = (v * dp).roundToInt()

    fun buildView(topPadPx: Int, bottomPadPx: Int): View {
        catalog = loadCatalog()
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            clipToPadding = false
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), topPadPx, dp(18), bottomPadPx)
        }
        rootScroll = scroll
        rootCol = col

        // 1. Header (matches Pulse / Ride / Watch)
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Studio"
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 34f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -0.03f
        })
        titleCol.addView(TextView(context).apply {
            text = "Direct BLE Watchface Designer · Watch 4S & RS5"
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 12.5f
            setPadding(0, dp(2), 0, 0)
        })
        val btnImport = makeFrostedPill("Import") { onPickBinOrZip() }
        hdr.addView(titleCol)
        hdr.addView(btnImport)
        col.addView(hdr)

        // 2. Active BLE Flash Progress Banner (visible only while flashing directly to Watch 4S)
        col.addView(buildFlashBanner())

        // 3. 4-Mode Liquid Glass Segmented Well
        col.addView(buildModeSwitcher())

        // 4. Mode containers
        galleryContainer = buildGallerySection()
        fluidContainer = buildFluidSection().apply { visibility = View.GONE }
        editorContainer = buildEditorSection().apply { visibility = View.GONE }
        onWatchContainer = buildOnWatchSection().apply { visibility = View.GONE }

        col.addView(galleryContainer)
        col.addView(fluidContainer)
        col.addView(editorContainer)
        col.addView(onWatchContainer)

        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        Watch4sBleService.addListener(this)
        setActiveMode(0)
        return scroll
    }

    fun setInsets(topPadPx: Int, bottomPadPx: Int) {
        rootCol?.setPadding(dp(18), topPadPx, dp(18), bottomPadPx)
    }

    fun onDestroy() {
        Watch4sBleService.removeListener(this)
        ioExecutor.shutdownNow()
        fluidAtlasBitmap?.recycle(); fluidAtlasBitmap = null
        fluidPreviewBitmap?.recycle(); fluidPreviewBitmap = null
        editorPreviewBmp?.recycle(); editorPreviewBmp = null
    }

    override fun onWatchStateChanged(state: Watch4sBleService.LiveState) {
        mainHandler.post {
            val pct = if (state.flashingDial) state.flashProgressPct else -1
            fluidCanvas?.setFlashProgress(pct)
            editorCanvas?.setFlashProgress(pct)
            flashBannerCard?.visibility = if (state.flashingDial) View.VISIBLE else View.GONE
            if (state.flashingDial) {
                tvFlashBannerTitle?.text = "Flashing ${state.flashLabel.ifBlank { "Watchface" }} · ${state.flashProgressPct}%"
                tvFlashBannerMeta?.text = state.statusText
                val frac = (state.flashProgressPct.coerceIn(0, 100)) / 100f
                (flashProgFill?.layoutParams as? LinearLayout.LayoutParams)?.weight = frac.coerceAtLeast(0.02f)
                (flashProgRem?.layoutParams as? LinearLayout.LayoutParams)?.weight = (1f - frac).coerceAtLeast(0f)
                flashProgFill?.requestLayout()
            }
            if (activeMode == 3) {
                renderOnWatchSlots(state)
            }
        }
    }

    // ── File Pick Callbacks from MainActivity ────────────────────────────────

    fun onPhotoPicked(uri: Uri) {
        onShowStatus("Importing photo into Studio...", LiquidGlass.C_ALPINE)
        ioExecutor.execute {
            try {
                val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("Cannot read image")
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
                val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: throw IllegalArgumentException("Could not decode image")
                val outFile = File(WatchfacePresetStore.assetsDir(context), "photo_${System.currentTimeMillis()}.png")
                outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                bmp.recycle()
                mainHandler.post {
                    editorConfig.bgMode = "photo"
                    editorConfig.bgPhotoPath = outFile.absolutePath
                    selectedLayerKey = "background"
                    setActiveMode(2)
                    refreshEditorInspector()
                    refreshEditorPreview()
                    onShowStatus("Photo loaded! Drag layers or tap Flash to Watch 4S.", LiquidGlass.C_GREEN)
                }
            } catch (t: Throwable) {
                mainHandler.post { onShowStatus("Photo import failed: ${t.message}", LiquidGlass.C_RED) }
            }
        }
    }

    fun onFontPicked(uri: Uri) {
        ioExecutor.execute {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("Cannot read font file")
                val outFile = File(WatchfacePresetStore.assetsDir(context), "font_${System.currentTimeMillis()}.ttf")
                outFile.writeBytes(bytes)
                // Verify Android can parse it
                Typeface.createFromFile(outFile)
                mainHandler.post {
                    editorConfig.clockFontPath = outFile.absolutePath
                    refreshEditorInspector()
                    refreshEditorPreview()
                    onShowStatus("Custom font loaded!", LiquidGlass.C_GREEN)
                }
            } catch (t: Throwable) {
                mainHandler.post { onShowStatus("Invalid font file: ${t.message}", LiquidGlass.C_RED) }
            }
        }
    }

    fun onGifPicked(uri: Uri) {
        ioExecutor.execute {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("Cannot read GIF/WebP")
                val outFile = File(WatchfacePresetStore.assetsDir(context), "anim_${System.currentTimeMillis()}.gif")
                outFile.writeBytes(bytes)
                mainHandler.post {
                    editorConfig.animEnabled = true
                    editorConfig.animGifPath = outFile.absolutePath
                    selectedLayerKey = "anim_sprites"
                    setActiveMode(2)
                    refreshEditorInspector()
                    refreshEditorPreview()
                    onShowStatus("Animated sprite imported! Tune frames & FPS below.", LiquidGlass.C_GREEN)
                }
            } catch (t: Throwable) {
                mainHandler.post { onShowStatus("GIF import failed: ${t.message}", LiquidGlass.C_RED) }
            }
        }
    }

    fun onBinOrZipPicked(uri: Uri) {
        onShowStatus("Inspecting file...", LiquidGlass.C_ALPINE)
        ioExecutor.execute {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > 8_000_000) throw IllegalArgumentException("File too large (> 8 MB)")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalArgumentException("Could not read file")

                // 1. Check for `.face.zip` (PK header)
                if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                    val imported = WatchfacePresetStore.importFaceZip(context, bytes)
                        ?: throw IllegalArgumentException("ZIP has no config.json")
                    mainHandler.post {
                        editorConfig = imported
                        setActiveMode(2)
                        refreshGallery()
                        refreshEditorInspector()
                        refreshEditorPreview()
                        onShowStatus("Imported .face.zip: ${imported.name}", LiquidGlass.C_GREEN)
                    }
                    return@execute
                }

                // 2. Check if valid Watch 4S `.bin`
                val check = WatchfaceValidator.validate(bytes)
                if (check.valid) {
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.take(28) ?: "Imported Dial"
                    mainHandler.post {
                        onOpenSheet("Imported Watch 4S .bin", "$name · ${bytes.size / 1024} KB (RLE Verified)") { box, dismiss ->
                            box.addView(makeWhitePill("Flash Directly to Watch 4S") {
                                dismiss.run()
                                flashValidatedBinDirect(name, bytes)
                            }.apply {
                                setPadding(dp(16), dp(13), dp(16), dp(13))
                                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                            })
                            box.addView(makeFrostedPill("Open & Edit Layers in Studio") {
                                dismiss.run()
                                openBinInEditor("imp_${System.currentTimeMillis()}", name, bytes)
                            }.apply {
                                setPadding(dp(16), dp(13), dp(16), dp(13))
                                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                            })
                        }
                    }
                    return@execute
                }

                // 3. Fallback: try extracting background PNG from Amazfit / Zepp `.bin`
                val amazfitBg = WatchfaceStudioCompiler.extractAmazfitBackgroundPng(bytes)
                if (amazfitBg != null) {
                    val outFile = File(WatchfacePresetStore.assetsDir(context), "amazfit_${System.currentTimeMillis()}.png")
                    outFile.outputStream().use { amazfitBg.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    amazfitBg.recycle()
                    mainHandler.post {
                        editorConfig.bgMode = "photo"
                        editorConfig.bgPhotoPath = outFile.absolutePath
                        selectedLayerKey = "background"
                        setActiveMode(2)
                        refreshEditorInspector()
                        refreshEditorPreview()
                        onShowStatus("Extracted Amazfit background into Studio Editor!", LiquidGlass.C_GREEN)
                    }
                    return@execute
                }

                mainHandler.post {
                    onShowStatus("Blocked unsafe .bin: ${check.reason}", LiquidGlass.C_RED)
                }
            } catch (t: Throwable) {
                mainHandler.post { onShowStatus("Import failed: ${t.message}", LiquidGlass.C_RED) }
            }
        }
    }

    // ── Direct Zero-Brick On-Demand BLE Flasher (Coexists Cleanly with Haylou Fun!) ──

    private fun flashValidatedBinDirect(title: String, binBytes: ByteArray) {
        val check = WatchfaceValidator.validate(binBytes)
        if (!check.valid) {
            onShowStatus("Blocked unsafe watchface: ${check.reason}", LiquidGlass.C_RED)
            return
        }
        onShowStatus("Connecting & flashing $title to Watch 4S...", LiquidGlass.C_ALPINE)
        Watch4sBleService.connectAndFlashDial(
            context = context,
            binBytes = binBytes,
            title = title,
            onDone = { success, msg ->
                mainHandler.post {
                    if (success) {
                        watchStore.activeDialTitle = title
                        onShowStatus("Flashed $title to Watch 4S!", LiquidGlass.C_GREEN)
                    } else {
                        onShowStatus(msg, LiquidGlass.C_AMBER)
                    }
                }
            }
        )
    }

    private fun editCatalogDial(dial: CatalogDial) {
        // Fluid Number templates open straight into the dedicated Fluid Color customizer!
        if (dial.id.startsWith("fluid_")) {
            fluidBgColor = Color.BLACK
            val col = when (dial.id) {
                "fluid_ice_cyan" -> Color.parseColor("#6EE7FF")
                "fluid_warm_cream" -> Color.parseColor("#F5F0E1")
                else -> Color.parseColor("#C8F032")
            }
            fluidH1Color = col; fluidH0Color = col; fluidM1Color = col; fluidM0Color = col
            syncFluidTargetUi()
            setActiveMode(1)
            onShowStatus("Editing ${dial.title} — pick any color via 2D HSV Wheel!", LiquidGlass.C_ALPINE)
            return
        }
        onShowStatus("Opening ${dial.title} in Studio Editor...", LiquidGlass.C_ALPINE)
        ioExecutor.execute {
            try {
                val assetPath = if (dial.binAsset.startsWith("dials/")) dial.binAsset else "dials/${dial.binAsset}"
                val bin = context.assets.open(assetPath).use { it.readBytes() }
                mainHandler.post { openBinInEditor(dial.id, dial.title, bin) }
            } catch (t: Throwable) {
                mainHandler.post { onShowStatus("Could not load ${dial.title}: ${t.message}", LiquidGlass.C_RED) }
            }
        }
    }

    private fun openBinInEditor(templateId: String, title: String, binBytes: ByteArray) {
        ioExecutor.execute {
            try {
                val cfg = WatchfaceStudioCompiler.extractTemplateToConfig(context, templateId, title, binBytes)
                mainHandler.post {
                    editorConfig = cfg
                    editorTapScene = 0
                    selectedLayerKey = when {
                        cfg.tapSwitchEnabled -> "tap_switch"
                        cfg.clockEnabled -> "clock"
                        cfg.handsEnabled -> "hands"
                        else -> "background"
                    }
                    setActiveMode(2)
                    onShowStatus("Loaded $title into Editor — customize any layer & tap Flash!", LiquidGlass.C_GREEN)
                }
            } catch (t: Throwable) {
                mainHandler.post { onShowStatus("Could not unpack template: ${t.message}", LiquidGlass.C_RED) }
            }
        }
    }

    // ── Top Flash Banner & Mode Switcher ─────────────────────────────────────

    private fun buildFlashBanner(): View {
        val card = makeGlassCard().apply {
            visibility = View.GONE
            background = LiquidGlass.tintedGlass(
                context, Color.parseColor("#CC0D2336"), Color.parseColor("#B80A1826"),
                Color.parseColor("#6654C7FC"), 20f
            )
        }
        val top = makeRow()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvFlashBannerTitle = TextView(context).apply {
            text = "Flashing Watchface..."
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        tvFlashBannerMeta = TextView(context).apply {
            text = "Keep Watch 4S awake nearby"
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12f
        }
        col.addView(tvFlashBannerTitle)
        col.addView(tvFlashBannerMeta)
        btnAbortFlash = makeFrostedPill("Cancel") {
            Watch4sBleService.getInstance()?.abortDialFlash("Cancelled by user")
        }
        top.addView(col)
        top.addView(btnAbortFlash)
        card.addView(top)

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = LiquidGlass.well(context, 6f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(10) }
        }
        flashProgFill = View(context).apply {
            background = GradientDrawable().apply { setColor(LiquidGlass.C_ALPINE); cornerRadius = 6f * dp }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.05f)
        }
        flashProgRem = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.95f)
        }
        bar.addView(flashProgFill)
        bar.addView(flashProgRem)
        card.addView(bar)
        flashBannerCard = card
        return card
    }

    private fun buildModeSwitcher(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = LiquidGlass.well(context, 16f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        val labels = arrayOf("Gallery", "Fluid", "Editor", "On Watch")
        modeButtons.clear()
        labels.forEachIndexed { idx, lbl ->
            val btn = TextView(context).apply {
                text = lbl
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(9), dp(6), dp(9))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { setActiveMode(idx) }
            }
            LiquidGlass.attachPressPhysics(btn, false, false)
            modeButtons.add(btn)
            bar.addView(btn)
        }
        return bar
    }

    private fun setActiveMode(mode: Int) {
        activeMode = mode
        galleryContainer?.visibility = if (mode == 0) View.VISIBLE else View.GONE
        fluidContainer?.visibility = if (mode == 1) View.VISIBLE else View.GONE
        editorContainer?.visibility = if (mode == 2) View.VISIBLE else View.GONE
        onWatchContainer?.visibility = if (mode == 3) View.VISIBLE else View.GONE
        modeButtons.forEachIndexed { i, b ->
            val active = (i == mode)
            b.isSelected = active
            b.background = if (active) LiquidGlass.activeChip(context, 12f) else null
            b.setTextColor(if (active) Color.WHITE else LiquidGlass.C_TERTIARY)
        }
        if (mode == 0) refreshGallery()
        if (mode == 1) ensureFluidAtlasAndPreview()
        if (mode == 2) { refreshEditorInspector(); refreshEditorPreview() }
        if (mode == 3) {
            Watch4sBleService.querySlotsIfConnected()
            renderOnWatchSlots(Watch4sBleService.currentState)
        }
    }

    // ── Mode 0: Gallery (Saved Presets + Starter Templates + Bundled Dials) ──

    private fun buildGallerySection(): LinearLayout {
        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // Category filter pills
        val catScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        categoryBarWrap = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        catScroll.addView(categoryBarWrap)
        wrap.addView(catScroll)

        galleryListWrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(galleryListWrap)
        return wrap
    }

    private fun refreshGallery() {
        val catWrap = categoryBarWrap ?: return
        val listWrap = galleryListWrap ?: return
        val saved = WatchfacePresetStore.loadSavedPresets(context)
        val cats = linkedSetOf("All", "Saved (${saved.size})", "Templates")
        for (d in catalog) cats.add(d.category)

        catWrap.removeAllViews()
        for (c in cats) {
            val active = (selectedCategory == c) || (selectedCategory == "Saved" && c.startsWith("Saved"))
            val chip = TextView(context).apply {
                text = c
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (active) Color.WHITE else LiquidGlass.C_SECONDARY)
                isSelected = active
                background = if (active) LiquidGlass.activeChip(context, 14f) else LiquidGlass.frostedPill(context, 14f)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    selectedCategory = if (c.startsWith("Saved")) "Saved" else c
                    refreshGallery()
                }
            }
            LiquidGlass.attachPressPhysics(chip, false, false)
            catWrap.addView(chip)
        }

        listWrap.removeAllViews()

        // 1. Saved User Presets (always at top if any exist)
        if (selectedCategory == "All" || selectedCategory == "Saved") {
            if (saved.isNotEmpty()) {
                listWrap.addView(makeSectionLabel("Your Saved Studio Dials"))
                for (preset in saved) {
                    listWrap.addView(buildConfigCard(preset, isSaved = true))
                }
            } else if (selectedCategory == "Saved") {
                val empty = makeGlassCard()
                empty.addView(TextView(context).apply {
                    text = "No saved custom dials yet — open Editor to build & save your own."
                    setTextColor(LiquidGlass.C_SECONDARY); textSize = 13f
                })
                listWrap.addView(empty)
            }
        }

        // 2. Hardware-verified Bundled Watch 4S Dials (2-column visual thumbnail grid FIRST above the fold!)
        val filtered = catalog.filter {
            selectedCategory == "All" || it.category.equals(selectedCategory, ignoreCase = true)
        }
        if (filtered.isNotEmpty() && selectedCategory != "Saved" && selectedCategory != "Templates") {
            listWrap.addView(makeSectionLabel("Watch 4S Library (${filtered.size})"))
            for (pair in filtered.chunked(2)) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(10)
                    }
                }
                for (i in 0 until 2) {
                    if (i < pair.size) {
                        row.addView(buildCatalogTile(pair[i]).apply {
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (i == 0) marginEnd = dp(8)
                            }
                        })
                    } else {
                        row.addView(View(context).apply {
                            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                        })
                    }
                }
                listWrap.addView(row)
            }
        }

        // 3. Editable Starter Templates (below visual library on All, or immediately on Templates filter)
        if (selectedCategory == "All" || selectedCategory == "Templates") {
            listWrap.addView(makeSectionLabel("Editable Studio Templates"))
            for (tpl in WatchfaceConfig.starterTemplates()) {
                listWrap.addView(buildConfigCard(tpl, isSaved = false))
            }
        }
    }

    private fun buildConfigCard(cfg: WatchfaceConfig, isSaved: Boolean): View {
        val card = makeGlassCard()
        val row = makeRow()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(context).apply {
            text = cfg.name
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        val tags = ArrayList<String>()
        if (cfg.clockEnabled) tags.add("Digital")
        if (cfg.handsEnabled) tags.add("Analog")
        if (cfg.tapSwitchEnabled) tags.add("Tap-Switch")
        if (cfg.animEnabled) tags.add("GIF")
        if (cfg.weatherEnabled) tags.add("Weather")
        col.addView(TextView(context).apply {
            text = tags.joinToString(" · ").ifEmpty { "Custom Artwork" }
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 12f
        })
        row.addView(col)

        val btnEdit = makeFrostedPill("Edit") {
            editorConfig = cfg.deepCopy(
                newId = if (isSaved) cfg.id else "custom_${System.currentTimeMillis()}",
                newName = if (isSaved) cfg.name else "${cfg.name} Copy"
            )
            setActiveMode(2)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        val btnFlash = makeWhitePill("Flash") {
            compileAndFlashConfig(cfg)
        }
        row.addView(btnEdit)
        row.addView(btnFlash)
        card.addView(row)

        if (isSaved) {
            val del = TextView(context).apply {
                text = "Delete saved preset"
                A11y.button(this)
                setTextColor(LiquidGlass.C_RED)
                textSize = 11.5f
                setPadding(0, dp(8), 0, 0)
                setOnClickListener {
                    WatchfacePresetStore.deletePreset(context, cfg.id)
                    refreshGallery()
                    onShowStatus("Deleted ${cfg.name}", LiquidGlass.C_AMBER)
                }
            }
            card.addView(del)
        }
        return card
    }

    private fun buildCatalogTile(dial: CatalogDial): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = LiquidGlass.card(context, 22f)
            setPadding(dp(12), dp(14), dp(12), dp(12))
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(116), dp(116))
            setOnClickListener { editCatalogDial(dial) }
        }
        LiquidGlass.attachPressPhysics(iv, false, false)
        loadAssetPreviewAsync(dial.previewAsset, iv)
        card.addView(iv)
        card.addView(TextView(context).apply {
            text = dial.title
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, dp(8), 0, dp(2))
        })
        card.addView(TextView(context).apply {
            text = "${dial.category} · ${dial.sizeBytes / 1024} KB"
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 10.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        })
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val btnEdit = makeFrostedPill("Edit") { editCatalogDial(dial) }.apply {
            textSize = 12f
            setPadding(dp(6), dp(8), dp(6), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        }
        val btnFlash = makeWhitePill("Flash") {
            ioExecutor.execute {
                try {
                    val assetPath = if (dial.binAsset.startsWith("dials/")) dial.binAsset else "dials/${dial.binAsset}"
                    val bin = context.assets.open(assetPath).use { it.readBytes() }
                    mainHandler.post { flashValidatedBinDirect(dial.title, bin) }
                } catch (t: Throwable) {
                    mainHandler.post { onShowStatus("Failed to load ${dial.title}: ${t.message}", LiquidGlass.C_RED) }
                }
            }
        }.apply {
            textSize = 12f
            setPadding(dp(6), dp(8), dp(6), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnEdit)
        btnRow.addView(btnFlash)
        card.addView(btnRow)
        return card
    }

    // ── Mode 1: Galaxy Watch 6 Fluid Number Studio (with 2D HSV Color Wheel) ─

    private fun buildFluidSection(): LinearLayout {
        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val previewCard = makeGlassCard().apply { gravity = Gravity.CENTER_HORIZONTAL }
        previewCard.addView(TextView(context).apply {
            text = "Galaxy Watch 6 · Fluid Number"
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 16.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        previewCard.addView(TextView(context).apply {
            text = "Tap the watch face to cycle time · Pick any custom color via 2D HSV Wheel"
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(10))
        })

        fluidCanvas = WatchfaceCanvasView(context).apply {
            onCanvasTapped = {
                fluidTimeIdx = (fluidTimeIdx + 1) % fluidSampleTimes.size
                refreshFluidPreview()
            }
        }
        previewCard.addView(fluidCanvas)

        tvFluidMeta = TextView(context).apply {
            text = "Sample 10:08"
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12f
            setPadding(0, dp(6), 0, 0)
        }
        previewCard.addView(tvFluidMeta)
        wrap.addView(previewCard)

        // Preset themes + Target selector + 2D HSV Color Wheel picker
        val ctrlCard = makeGlassCard()
        ctrlCard.addView(makeCardTitle("Quick Fluid Palettes"))
        val palettes = listOf(
            Triple("Acid Lime", Color.BLACK, intArrayOf(Color.parseColor("#C8F032"), Color.parseColor("#C8F032"), Color.parseColor("#C8F032"), Color.parseColor("#C8F032"))),
            Triple("Ice Cyan", Color.BLACK, intArrayOf(Color.parseColor("#6EE7FF"), Color.parseColor("#6EE7FF"), Color.parseColor("#6EE7FF"), Color.parseColor("#6EE7FF"))),
            Triple("Warm Cream", Color.BLACK, intArrayOf(Color.parseColor("#F5F0E1"), Color.parseColor("#F5F0E1"), Color.parseColor("#F5F0E1"), Color.parseColor("#F5F0E1"))),
            Triple("Sunset Split", Color.BLACK, intArrayOf(Color.parseColor("#FF7336"), Color.parseColor("#FF7336"), Color.parseColor("#54C7FC"), Color.parseColor("#54C7FC"))),
            Triple("Quad Neon", Color.parseColor("#05070D"), intArrayOf(Color.parseColor("#FF4571"), Color.parseColor("#FBBF24"), Color.parseColor("#34D399"), Color.parseColor("#54C7FC")))
        )
        val palScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(8), 0, dp(12))
        }
        val palRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((name, bg, cols) in palettes) {
            val pill = makeFrostedPill(name) {
                fluidBgColor = bg
                fluidH1Color = cols[0]; fluidH0Color = cols[1]; fluidM1Color = cols[2]; fluidM0Color = cols[3]
                syncFluidTargetUi()
                refreshFluidPreview()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
            }
            palRow.addView(pill)
        }
        palScroll.addView(palRow)
        ctrlCard.addView(palScroll)

        ctrlCard.addView(makeCardTitle("Choose Zone to Recolor"))
        val targets = listOf(
            0 to "All Digits", 1 to "Hours", 2 to "Minutes", 3 to "Background",
            4 to "H1 (Top-L)", 5 to "H0 (Top-R)", 6 to "M1 (Bot-L)", 7 to "M0 (Bot-R)"
        )
        fluidTargetButtons.clear()
        for (chunk in targets.chunked(4)) {
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            for ((tid, lbl) in chunk) {
                val b = TextView(context).apply {
                    text = lbl
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) }
                    setOnClickListener {
                        fluidTarget = tid
                        syncFluidTargetUi()
                    }
                }
                LiquidGlass.attachPressPhysics(b, false, false)
                fluidTargetButtons[tid] = b
                r.addView(b)
            }
            ctrlCard.addView(r)
        }

        // Open 2D HSV Color Wheel Button
        val pickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = LiquidGlass.well(context, 16f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
            setOnClickListener { openFluidColorWheel() }
        }
        LiquidGlass.attachPressPhysics(pickRow, false, false)
        fluidSwatchPreview = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) }
        }
        val hexCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        hexCol.addView(TextView(context).apply {
            text = "Open 2D HSV Color Wheel"
            setTextColor(LiquidGlass.C_TEXT); textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        tvFluidHexLabel = TextView(context).apply {
            text = "#C8F032"
            setTextColor(LiquidGlass.C_TERTIARY); textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        hexCol.addView(tvFluidHexLabel)
        pickRow.addView(fluidSwatchPreview)
        pickRow.addView(hexCol)
        pickRow.addView(TextView(context).apply { text = "Pick ›"; setTextColor(LiquidGlass.C_ALPINE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD })
        ctrlCard.addView(pickRow)

        btnFluidFlash = makeWhitePill("Compile & Flash Fluid Dial to Watch 4S") {
            compileAndFlashFluid()
        }.apply {
            setPadding(dp(18), dp(14), dp(18), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
        }
        ctrlCard.addView(btnFluidFlash)
        wrap.addView(ctrlCard)
        syncFluidTargetUi()
        return wrap
    }

    private fun getFluidTargetColor(): Int = when (fluidTarget) {
        3 -> fluidBgColor
        2, 6 -> fluidM1Color
        7 -> fluidM0Color
        5 -> fluidH0Color
        else -> fluidH1Color
    }

    private fun applyFluidTargetColor(col: Int) {
        when (fluidTarget) {
            0 -> { fluidH1Color = col; fluidH0Color = col; fluidM1Color = col; fluidM0Color = col }
            1 -> { fluidH1Color = col; fluidH0Color = col }
            2 -> { fluidM1Color = col; fluidM0Color = col }
            3 -> fluidBgColor = col
            4 -> fluidH1Color = col
            5 -> fluidH0Color = col
            6 -> fluidM1Color = col
            7 -> fluidM0Color = col
        }
        syncFluidTargetUi()
        refreshFluidPreview()
    }

    private fun syncFluidTargetUi() {
        for ((tid, b) in fluidTargetButtons) {
            val active = (tid == fluidTarget)
            b.isSelected = active
            b.background = if (active) LiquidGlass.activeChip(context, 10f) else LiquidGlass.well(context, 10f)
            b.setTextColor(if (active) Color.WHITE else LiquidGlass.C_TERTIARY)
        }
        val c = getFluidTargetColor()
        fluidSwatchPreview?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(2), Color.parseColor("#66FFFFFF"))
        }
        tvFluidHexLabel?.text = String.format("#%06X", c and 0xFFFFFF)
    }

    private fun openFluidColorWheel() {
        LiquidColorWheelSheet.show(context, "Fluid Color Picker", getFluidTargetColor(), onOpenSheet) { picked ->
            applyFluidTargetColor(picked)
        }
    }

    private fun ensureFluidAtlasAndPreview() {
        if (fluidAtlasBitmap != null) {
            refreshFluidPreview()
            return
        }
        ioExecutor.execute {
            val atlas = runCatching {
                context.assets.open("dials/fluid_masks.png").use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            mainHandler.post {
                fluidAtlasBitmap = atlas
                if (atlas != null) refreshFluidPreview()
                else tvFluidMeta?.text = "Fluid mask atlas missing"
            }
        }
    }

    private fun refreshFluidPreview() {
        val atlas = fluidAtlasBitmap ?: return
        val digits = fluidSampleTimes[fluidTimeIdx]
        val opts = FluidNumberWatchfaceBuilder.BuildOptions(
            bgColor = fluidBgColor, h1Color = fluidH1Color, h0Color = fluidH0Color,
            m1Color = fluidM1Color, m0Color = fluidM0Color, previewDigits = digits
        )
        ioExecutor.execute {
            val bmp = FluidNumberWatchfaceBuilder.renderCircularPreview(atlas, opts)
            mainHandler.post {
                val old = fluidPreviewBitmap
                fluidPreviewBitmap = bmp
                fluidCanvas?.setPreviewBitmap(bmp)
                old?.recycle()
                tvFluidMeta?.text = "Live preview ${digits[0]}${digits[1]}:${digits[2]}${digits[3]} · Tap dial to cycle"
            }
        }
    }

    private fun compileAndFlashFluid() {
        val atlas = fluidAtlasBitmap ?: return
        btnFluidFlash?.isEnabled = false
        onShowStatus("Compiling custom Fluid Number .bin...", LiquidGlass.C_ALPINE)
        val opts = FluidNumberWatchfaceBuilder.BuildOptions(
            bgColor = fluidBgColor, h1Color = fluidH1Color, h0Color = fluidH0Color,
            m1Color = fluidM1Color, m0Color = fluidM0Color
        )
        ioExecutor.execute {
            try {
                val out = FluidNumberWatchfaceBuilder.compileFromAtlas(atlas, opts)
                out.previewBitmap.recycle()
                mainHandler.post {
                    btnFluidFlash?.isEnabled = true
                    flashValidatedBinDirect("Fluid Custom", out.binBytes)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    btnFluidFlash?.isEnabled = true
                    onShowStatus("Compile failed: ${t.message}", LiquidGlass.C_RED)
                }
            }
        }
    }

    // ── Mode 2: Full Mobile WYSIWYG Watchface Studio Editor ──────────────────

    private fun buildEditorSection(): LinearLayout {
        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // 1. Live Interactive Watch Bezel Canvas + Quick Preview Bar
        val canvasCard = makeGlassCard().apply { gravity = Gravity.CENTER_HORIZONTAL }
        val topRow = makeRow().apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        tvEditorName = TextView(context).apply {
            text = editorConfig.name
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showRenameDialog() }
            A11y.button(this)
            tooltipText = "Rename"
        }
        val btnTemplates = makeFrostedPill("Templates") { showTemplatePickerSheet() }
        topRow.addView(tvEditorName)
        topRow.addView(btnTemplates)
        canvasCard.addView(topRow)

        editorCanvas = WatchfaceCanvasView(context).apply {
            dragEnabled = true
            onDragDelta = { dx, dy, done -> nudgeSelectedLayer(dx, dy, snap = !done) }
            onCanvasTapped = {
                if (editorConfig.tapSwitchEnabled) {
                    editorTapScene = (editorTapScene + 1) % 4
                } else {
                    editorTimeIdx = (editorTimeIdx + 1) % editorSampleTimes.size
                }
                refreshEditorPreview()
            }
        }
        canvasCard.addView(editorCanvas)

        tvEditorMeta = TextView(context).apply {
            text = "Drag canvas to position selected layer · Tap to cycle time"
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        canvasCard.addView(tvEditorMeta)

        // 1px Micro-Nudge D-pad + Simulate Tap + Cycle Time
        val toolsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun miniBtn(lbl: String, onClick: () -> Unit) = makeFrostedPill(lbl, onClick).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
        }
        toolsRow.addView(miniBtn("◀") { nudgeSelectedLayer(-4, 0, false) })
        toolsRow.addView(miniBtn("▲") { nudgeSelectedLayer(0, -4, false) })
        toolsRow.addView(miniBtn("▼") { nudgeSelectedLayer(0, 4, false) })
        toolsRow.addView(miniBtn("▶") { nudgeSelectedLayer(4, 0, false) })
        toolsRow.addView(miniBtn("Center") { centerSelectedLayer() })
        toolsRow.addView(miniBtn("Time ↻") {
            editorTimeIdx = (editorTimeIdx + 1) % editorSampleTimes.size
            refreshEditorPreview()
        })
        canvasCard.addView(toolsRow)
        wrap.addView(canvasCard)

        // 2. Horizontal Layer Strip
        val stripScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        layerStripWrap = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        stripScroll.addView(layerStripWrap)
        wrap.addView(stripScroll)

        // 3. Contextual Layer Inspector Card
        inspectorWrap = makeGlassCard()
        wrap.addView(inspectorWrap)

        // 4. Bottom Action Dock (Flash to Watch 4S + Save Preset + Export .bin / RS5 / .face.zip)
        val dockCard = makeGlassCard()
        btnEditorFlash = makeWhitePill("Compile & Flash to Watch 4S") {
            compileAndFlashConfig(editorConfig)
        }.apply {
            setPadding(dp(18), dp(14), dp(18), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dockCard.addView(btnEditorFlash)

        val secRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val btnSavePreset = makeFrostedPill("Save Preset") {
            WatchfacePresetStore.savePreset(context, editorConfig)
            refreshGallery()
            onShowStatus("Saved \"${editorConfig.name}\" to Gallery!", LiquidGlass.C_GREEN)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        }
        val btnExport = makeFrostedPill("Export .bin / RS5 / ZIP") { showExportSheet() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        secRow.addView(btnSavePreset)
        secRow.addView(btnExport)
        dockCard.addView(secRow)
        wrap.addView(dockCard)

        return wrap
    }

    private fun refreshEditorPreview() {
        tvEditorName?.text = editorConfig.name
        val cfgSnap = editorConfig.deepCopy()
        val (hh, mm, ss) = editorSampleTimes[editorTimeIdx]
        val tapIdx = editorTapScene
        ioExecutor.execute {
            val bmp = WatchfaceStudioCompiler.renderPreview(cfgSnap, hh, mm, ss, tapIdx)
            mainHandler.post {
                val old = editorPreviewBmp
                editorPreviewBmp = bmp
                editorCanvas?.setPreviewBitmap(bmp)
                old?.recycle()
            }
        }
    }

    private fun refreshEditorInspector() {
        val strip = layerStripWrap ?: return
        val insp = inspectorWrap ?: return

        val layers = listOf(
            Triple("background", "BG", true),
            Triple("bezel", "Bezel", editorConfig.bezelEnabled),
            Triple("clock", "Clock", editorConfig.clockEnabled),
            Triple("hands", "Hands", editorConfig.handsEnabled),
            Triple("date", "Date", editorConfig.dateEnabled || editorConfig.weekdayEnabled),
            Triple("weather", "Weather", editorConfig.weatherEnabled || editorConfig.btEnabled),
            Triple("gauges", "Gauge", editorConfig.gaugeEnabled),
            Triple("telemetry", "Stats", editorConfig.telemEnabled),
            Triple("tap_switch", "Tap", editorConfig.tapSwitchEnabled),
            Triple("anim_sprites", "GIF", editorConfig.animEnabled),
            Triple("text_labels", "Text", editorConfig.textLabelEnabled)
        )
        strip.removeAllViews()
        for ((key, lbl, activeOn) in layers) {
            val sel = (selectedLayerKey == key)
            val chip = TextView(context).apply {
                text = if (activeOn) "● $lbl" else lbl
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (sel) Color.WHITE else if (activeOn) LiquidGlass.C_GREEN else LiquidGlass.C_TERTIARY)
                contentDescription = "$lbl layer, ${if (activeOn) "on" else "off"}"
                isSelected = sel
                background = if (sel) LiquidGlass.activeChip(context, 14f) else LiquidGlass.well(context, 14f)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    selectedLayerKey = key
                    refreshEditorInspector()
                }
            }
            LiquidGlass.attachPressPhysics(chip, false, false)
            strip.addView(chip)
        }

        insp.removeAllViews()

        fun addToggle(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
            val r = makeRow().apply { setPadding(0, dp(4), 0, dp(6)) }
            r.addView(TextView(context).apply {
                text = label; setTextColor(LiquidGlass.C_TEXT); textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val sw = Switch(context).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isChecked ->
                    onChanged(isChecked)
                    refreshEditorInspector()
                    refreshEditorPreview()
                }
            }
            r.addView(sw)
            insp.addView(r)
        }

        fun addColorRow(label: String, currentCol: Int, onPicked: (Int) -> Unit) {
            val r = makeRow().apply {
                background = LiquidGlass.well(context, 14f)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
                setOnClickListener {
                    LiquidColorWheelSheet.show(context, label, currentCol, onOpenSheet) { col ->
                        onPicked(col)
                        refreshEditorInspector()
                        refreshEditorPreview()
                    }
                }
            }
            LiquidGlass.attachPressPhysics(r, false, false)
            r.addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(currentCol); setStroke(dp(1), Color.parseColor("#66FFFFFF"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) }
            })
            r.addView(TextView(context).apply {
                text = label; setTextColor(LiquidGlass.C_TEXT); textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(TextView(context).apply {
                text = String.format("#%06X ›", currentCol and 0xFFFFFF)
                setTextColor(LiquidGlass.C_ALPINE); textSize = 12f; typeface = Typeface.MONOSPACE
            })
            insp.addView(r)
        }

        fun addSlider(label: String, minV: Int, maxV: Int, curV: Int, unit: String = "", onVal: (Int) -> Unit) {
            val tv = TextView(context).apply {
                text = "$label: $curV$unit"
                setTextColor(LiquidGlass.C_SECONDARY); textSize = 12f
                setPadding(0, dp(8), 0, dp(2))
            }
            val sb = SeekBar(context).apply {
                max = maxV - minV
                progress = (curV - minV).coerceIn(0, maxV - minV)
                contentDescription = label
                if (Build.VERSION.SDK_INT >= 30) stateDescription = "$curV$unit"
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val v = minV + p
                        tv.text = "$label: $v$unit"
                        if (Build.VERSION.SDK_INT >= 30) s?.stateDescription = "$v$unit"
                        onVal(v)
                        refreshEditorPreview()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            insp.addView(tv)
            insp.addView(sb)
        }

        fun addChipSelector(title: String, items: List<Pair<String, String>>, currentKey: String, onSelect: (String) -> Unit) {
            insp.addView(TextView(context).apply {
                text = title; setTextColor(LiquidGlass.C_TERTIARY); textSize = 11.5f; setPadding(0, dp(8), 0, dp(4))
            })
            val hs = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((k, lbl) in items) {
                val active = (k == currentKey)
                val c = TextView(context).apply {
                    text = lbl; textSize = 12f; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(if (active) Color.WHITE else LiquidGlass.C_SECONDARY)
                    isSelected = active
                    background = if (active) LiquidGlass.activeChip(context, 12f) else LiquidGlass.well(context, 12f)
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
                    setOnClickListener { onSelect(k); refreshEditorInspector(); refreshEditorPreview() }
                }
                LiquidGlass.attachPressPhysics(c, false, false)
                r.addView(c)
            }
            hs.addView(r)
            insp.addView(hs)
        }

        when (selectedLayerKey) {
            "background" -> {
                insp.addView(makeCardTitle("Background Layer"))
                addChipSelector("Mode", listOf("solid" to "Solid", "gradient" to "Gradient", "photo" to "Photo", "omnitrix" to "Omnitrix"), editorConfig.bgMode) {
                    editorConfig.bgMode = it
                }
                when (editorConfig.bgMode) {
                    "photo" -> {
                        val btn = makeWhitePill("Pick Background Photo from Gallery") { onPickPhoto() }.apply {
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                        }
                        insp.addView(btn)
                    }
                    "omnitrix" -> {
                        addChipSelector("Omnitrix Style", listOf("alien_force" to "Alien Force", "os" to "Classic OS", "omniverse" to "Omniverse", "5yl" to "5YL"), editorConfig.omniStyle) {
                            editorConfig.omniStyle = it
                        }
                        addColorRow("Omnitrix Neon Core", editorConfig.omniColor) { editorConfig.omniColor = it }
                    }
                    "gradient" -> {
                        addColorRow("Top Color", editorConfig.bgColor) { editorConfig.bgColor = it }
                        addColorRow("Bottom Color", editorConfig.bgColor2) { editorConfig.bgColor2 = it }
                    }
                    else -> addColorRow("Background Color", editorConfig.bgColor) { editorConfig.bgColor = it }
                }
                addSlider("AMOLED Brightness", 25, 100, editorConfig.bgBrightnessPct, "%") { editorConfig.bgBrightnessPct = it }
                addSlider("Edge Vignette", 0, 75, editorConfig.bgVignettePct, "%") { editorConfig.bgVignettePct = it }
            }
            "bezel" -> {
                addToggle("Bezel & Index Ring", editorConfig.bezelEnabled) { editorConfig.bezelEnabled = it }
                if (editorConfig.bezelEnabled) {
                    addChipSelector("Bezel Style", WatchfaceConfig.BEZEL_STYLES, editorConfig.bezelStyle) { editorConfig.bezelStyle = it }
                    addColorRow("Index Color", editorConfig.bezelColor) { editorConfig.bezelColor = it }
                    addColorRow("Accent / 12h Color", editorConfig.bezelAccentColor) { editorConfig.bezelAccentColor = it }
                    addSlider("Bezel Inset", 0, 38, editorConfig.bezelInset, "px") { editorConfig.bezelInset = it }
                    addToggle("Show 60 Minute Ticks", editorConfig.bezelMinuteTicks) { editorConfig.bezelMinuteTicks = it }
                }
            }
            "clock" -> {
                addToggle("Digital Clock (01 02)", editorConfig.clockEnabled) { editorConfig.clockEnabled = it }
                if (editorConfig.clockEnabled) {
                    addChipSelector("Layout", listOf("horizontal" to "Horizontal HH:MM", "stacked" to "Stacked HH / MM"), editorConfig.clockLayout) { editorConfig.clockLayout = it }
                    addSlider("Font Size", 32, 108, editorConfig.clockFontSize, "px") { editorConfig.clockFontSize = it }
                    addColorRow("Top / Fill Color", editorConfig.clockColor) { editorConfig.clockColor = it }
                    addColorRow("Bottom Gradient Color", editorConfig.clockColor2) { editorConfig.clockColor2 = it }
                    addSlider("Outline Stroke", 0, 8, editorConfig.clockStrokeWidth, "px") { editorConfig.clockStrokeWidth = it }
                    addSlider("Neon Glow", 0, 14, editorConfig.clockGlowRadius, "px") { editorConfig.clockGlowRadius = it }
                    addToggle("Blinking Colon", editorConfig.clockShowColon) { editorConfig.clockShowColon = it }
                    addToggle("Live Seconds (01 18)", editorConfig.clockShowSeconds) { editorConfig.clockShowSeconds = it }
                    addToggle("AM / PM Badge (01 11)", editorConfig.clockShowAmPm) { editorConfig.clockShowAmPm = it }
                    val fontRow = makeRow().apply { setPadding(0, dp(8), 0, 0) }
                    fontRow.addView(makeFrostedPill(if (editorConfig.clockFontPath.isBlank()) "Import Custom .TTF/.OTF Font" else "Change Custom Font") { onPickFont() }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (editorConfig.clockFontPath.isNotBlank()) {
                        fontRow.addView(makeFrostedPill("Reset") {
                            editorConfig.clockFontPath = ""; refreshEditorInspector(); refreshEditorPreview()
                        }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) } })
                    }
                    insp.addView(fontRow)
                }
            }
            "hands" -> {
                addToggle("Analog Hands (01 0A)", editorConfig.handsEnabled) { editorConfig.handsEnabled = it }
                if (editorConfig.handsEnabled) {
                    addChipSelector("Hand Pack", WatchfaceConfig.HAND_STYLES, editorConfig.handsStyle) { editorConfig.handsStyle = it }
                    addColorRow("Hour Hand", editorConfig.handHourColor) { editorConfig.handHourColor = it }
                    addColorRow("Minute Hand", editorConfig.handMinColor) { editorConfig.handMinColor = it }
                    addToggle("Sweep Second Hand", editorConfig.handShowSecond) { editorConfig.handShowSecond = it }
                    if (editorConfig.handShowSecond) addColorRow("Second Hand", editorConfig.handSecColor) { editorConfig.handSecColor = it }
                    addColorRow("Center Cap", editorConfig.handCapColor) { editorConfig.handCapColor = it }
                }
            }
            "date" -> {
                addToggle("Live Date (01 0D/0E/0F)", editorConfig.dateEnabled) { editorConfig.dateEnabled = it }
                addToggle("Live Weekday (01 04)", editorConfig.weekdayEnabled) { editorConfig.weekdayEnabled = it }
                addToggle("Day Window Only (DD)", editorConfig.dateShowDayOnly) { editorConfig.dateShowDayOnly = it }
                if (!editorConfig.dateShowDayOnly) {
                    addToggle("Month Name (DEC vs 12)", editorConfig.dateShowMonthName) { editorConfig.dateShowMonthName = it }
                    addToggle("4-Digit Year (01 10)", editorConfig.dateShowYear) { editorConfig.dateShowYear = it }
                }
                addSlider("Date Font Size", 14, 42, editorConfig.dateFontSize, "px") { editorConfig.dateFontSize = it }
                addColorRow("Date & Weekday Color", editorConfig.dateColor) { editorConfig.dateColor = it }
            }
            "weather" -> {
                addToggle("Live Weather & Temp (01 1B/1C)", editorConfig.weatherEnabled) { editorConfig.weatherEnabled = it }
                if (editorConfig.weatherEnabled) {
                    addSlider("Temp Size", 16, 40, editorConfig.weatherFontSize, "px") { editorConfig.weatherFontSize = it }
                    addColorRow("Weather Color", editorConfig.weatherColor) { editorConfig.weatherColor = it }
                }
                addToggle("Bluetooth Status Icon (01 14)", editorConfig.btEnabled) { editorConfig.btEnabled = it }
                if (editorConfig.btEnabled) addColorRow("Bluetooth Icon Color", editorConfig.btColor) { editorConfig.btColor = it }
            }
            "gauges" -> {
                addToggle("Progress Gauge (01 12 / 01 05)", editorConfig.gaugeEnabled) { editorConfig.gaugeEnabled = it }
                if (editorConfig.gaugeEnabled) {
                    addChipSelector("Metric", listOf("steps" to "Steps", "battery" to "Battery", "calories" to "Calories", "distance" to "Distance", "active" to "Active"), editorConfig.gaugeMetric) { editorConfig.gaugeMetric = it }
                    addChipSelector("Style", listOf("arc" to "Arc 270°", "ring" to "Full Ring", "bar" to "Pill Bar", "native_bar" to "Native Battery"), editorConfig.gaugeStyle) { editorConfig.gaugeStyle = it }
                    addSlider("Gauge Size", 80, 460, editorConfig.gaugeSize, "px") { editorConfig.gaugeSize = it }
                    addSlider("Stroke Thickness", 4, 24, editorConfig.gaugeThickness, "px") { editorConfig.gaugeThickness = it }
                    addColorRow("Fill Color", editorConfig.gaugeColor) { editorConfig.gaugeColor = it }
                    addColorRow("Track Color", editorConfig.gaugeTrackColor) { editorConfig.gaugeTrackColor = it }
                }
            }
            "telemetry" -> {
                addToggle("Live Health Stats", editorConfig.telemEnabled) { editorConfig.telemEnabled = it }
                if (editorConfig.telemEnabled) {
                    addChipSelector("Drag Target on Canvas", listOf("steps" to "Steps", "hr" to "Heart Rate", "batt" to "Battery %"), activeTelemDragTarget) { activeTelemDragTarget = it }
                    addToggle("Steps (01 07)", editorConfig.telemSteps) { editorConfig.telemSteps = it }
                    addToggle("Heart Rate (01 06)", editorConfig.telemHr) { editorConfig.telemHr = it }
                    addToggle("Calories (01 09)", editorConfig.telemCalories) { editorConfig.telemCalories = it }
                    addToggle("Distance km/mi (01 08)", editorConfig.telemDistance) { editorConfig.telemDistance = it }
                    addToggle("Battery % (01 15)", editorConfig.telemBattery) { editorConfig.telemBattery = it }
                    addSlider("Stats Font Size", 14, 38, editorConfig.telemFontSize, "px") { editorConfig.telemFontSize = it }
                    addColorRow("Stats Color", editorConfig.telemColor) { editorConfig.telemColor = it }
                }
            }
            "tap_switch" -> {
                addToggle("Tap-to-Switch Multi-Scene (01 1A)", editorConfig.tapSwitchEnabled) { editorConfig.tapSwitchEnabled = it }
                if (editorConfig.tapSwitchEnabled) {
                    val modes = if (editorConfig.tapSwitchFramePaths.size >= 2) {
                        listOf("custom_images" to "Template Art (${editorConfig.tapSwitchFramePaths.size})", "day_night" to "4x Day/Night", "omnitrix_themes" to "4x Omnitrix")
                    } else {
                        listOf("day_night" to "4x Day/Night Themes", "omnitrix_themes" to "4x Omnitrix Colors")
                    }
                    addChipSelector("Scene Pack", modes, editorConfig.tapSwitchMode) { editorConfig.tapSwitchMode = it }
                    val sceneCount = if (editorConfig.tapSwitchMode == "custom_images" && editorConfig.tapSwitchFramePaths.size >= 2) editorConfig.tapSwitchFramePaths.size else 4
                    insp.addView(makeFrostedPill("Simulate Watch Tap ↻ (Scene ${editorTapScene % sceneCount + 1}/$sceneCount)") {
                        editorTapScene = (editorTapScene + 1) % sceneCount
                        refreshEditorInspector()
                        refreshEditorPreview()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                    })
                }
            }
            "anim_sprites" -> {
                addToggle("Animated GIF / WebP Sprite (01 2E)", editorConfig.animEnabled) { editorConfig.animEnabled = it }
                insp.addView(makeWhitePill("Import Animated GIF / WebP") { onPickGif() }.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                })
                if (editorConfig.animEnabled) {
                    addSlider("Sprite Size", 100, 466, editorConfig.animSize, "px") { editorConfig.animSize = it }
                    addSlider("Frame Count (Budget)", 2, 14, editorConfig.animFrames, "f") { editorConfig.animFrames = it }
                    addSlider("Playback Speed", 1, 12, editorConfig.animFps, " fps") { editorConfig.animFps = it }
                    addToggle("Circular Crop Mask", editorConfig.animCircular) { editorConfig.animCircular = it }
                }
            }
            "text_labels" -> {
                addToggle("Custom Signature / Text", editorConfig.textLabelEnabled) { editorConfig.textLabelEnabled = it }
                if (editorConfig.textLabelEnabled) {
                    val et = EditText(context).apply {
                        setText(editorConfig.textLabel)
                        setTextColor(LiquidGlass.C_TEXT); textSize = 14f
                        background = LiquidGlass.well(context, 12f)
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        isSingleLine = true
                    }
                    val btnSet = makeFrostedPill("Apply Text") {
                        editorConfig.textLabel = et.text?.toString()?.trim() ?: ""
                        refreshEditorPreview()
                    }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) } }
                    val r = makeRow().apply { setPadding(0, dp(6), 0, dp(4)) }
                    r.addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    r.addView(btnSet)
                    insp.addView(r)
                    addSlider("Text Size", 12, 46, editorConfig.textLabelSize, "px") { editorConfig.textLabelSize = it }
                    addColorRow("Text Color", editorConfig.textLabelColor) { editorConfig.textLabelColor = it }
                }
            }
        }
    }

    private fun nudgeSelectedLayer(dx: Int, dy: Int, snap: Boolean) {
        fun move(curX: Int, curY: Int): Pair<Int, Int> {
            var nx = (curX + dx).coerceIn(24, WatchfaceValidator.WATCH_W - 24)
            var ny = (curY + dy).coerceIn(24, WatchfaceValidator.WATCH_H - 24)
            var sx = false; var sy = false
            if (snap) {
                if (abs(nx - 233) <= 8) { nx = 233; sx = true }
                if (abs(ny - 233) <= 8) { ny = 233; sy = true }
            }
            editorCanvas?.setSnapGuides(sx, sy)
            return nx to ny
        }
        when (selectedLayerKey) {
            "clock" -> { val (x, y) = move(editorConfig.clockX, editorConfig.clockY); editorConfig.clockX = x; editorConfig.clockY = y }
            "date" -> { val (x, y) = move(editorConfig.dateX, editorConfig.dateY); editorConfig.dateX = x; editorConfig.dateY = y }
            "weather" -> { val (x, y) = move(editorConfig.weatherX, editorConfig.weatherY); editorConfig.weatherX = x; editorConfig.weatherY = y; editorConfig.weatherTempX = x; editorConfig.weatherTempY = y + 48 }
            "gauges" -> { val (x, y) = move(editorConfig.gaugeX, editorConfig.gaugeY); editorConfig.gaugeX = x; editorConfig.gaugeY = y }
            "anim_sprites" -> { val (x, y) = move(editorConfig.animX, editorConfig.animY); editorConfig.animX = x; editorConfig.animY = y }
            "text_labels" -> { val (x, y) = move(editorConfig.textLabelX, editorConfig.textLabelY); editorConfig.textLabelX = x; editorConfig.textLabelY = y }
            "telemetry" -> when (activeTelemDragTarget) {
                "hr" -> { val (x, y) = move(editorConfig.telemHrX, editorConfig.telemHrY); editorConfig.telemHrX = x; editorConfig.telemHrY = y }
                "batt" -> { val (x, y) = move(editorConfig.telemBattX, editorConfig.telemBattY); editorConfig.telemBattX = x; editorConfig.telemBattY = y }
                else -> { val (x, y) = move(editorConfig.telemStepsX, editorConfig.telemStepsY); editorConfig.telemStepsX = x; editorConfig.telemStepsY = y }
            }
            else -> return
        }
        refreshEditorPreview()
    }

    private fun centerSelectedLayer() {
        when (selectedLayerKey) {
            "clock" -> { editorConfig.clockX = 233; editorConfig.clockY = 233 }
            "date" -> { editorConfig.dateX = 233 }
            "gauges" -> { editorConfig.gaugeX = 233; editorConfig.gaugeY = 233 }
            "anim_sprites" -> { editorConfig.animX = 233; editorConfig.animY = 233 }
            "text_labels" -> { editorConfig.textLabelX = 233 }
            "weather" -> { editorConfig.weatherX = 233; editorConfig.weatherTempX = 233 }
            "telemetry" -> when (activeTelemDragTarget) {
                "hr" -> editorConfig.telemHrX = 233
                "batt" -> editorConfig.telemBattX = 233
                else -> editorConfig.telemStepsX = 233
            }
        }
        refreshEditorPreview()
    }

    private fun showRenameDialog() {
        onOpenSheet("Rename Studio Watchface", "Shown in Saved Gallery & Export filenames") { box, dismiss ->
            val et = EditText(context).apply {
                setText(editorConfig.name)
                setTextColor(LiquidGlass.C_TEXT); textSize = 15f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                background = LiquidGlass.well(context, 14f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            box.addView(et)
            box.addView(makeWhitePill("Save Name") {
                val n = et.text?.toString()?.trim().orEmpty()
                if (n.isNotEmpty()) {
                    editorConfig.name = n
                    tvEditorName?.text = n
                }
                dismiss.run()
            }.apply {
                setPadding(dp(18), dp(13), dp(18), dp(13))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            })
        }
    }

    private fun showTemplatePickerSheet() {
        onOpenSheet("All Editable Templates (${catalog.size + WatchfaceConfig.starterTemplates().size})", "Tap any template to unpack & customize every layer") { box, dismiss ->
            for (dial in catalog) {
                val row = makeRow().apply {
                    background = LiquidGlass.well(context, 16f)
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) }
                    setOnClickListener {
                        dismiss.run()
                        editCatalogDial(dial)
                    }
                }
                LiquidGlass.attachPressPhysics(row, false, false)
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(context).apply {
                    text = dial.title; setTextColor(LiquidGlass.C_TEXT); textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                col.addView(TextView(context).apply {
                    text = dial.category; setTextColor(LiquidGlass.C_TERTIARY); textSize = 11.5f
                })
                row.addView(col)
                row.addView(TextView(context).apply { text = "Edit ›"; setTextColor(LiquidGlass.C_ALPINE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD })
                box.addView(row)
            }
            for (tpl in WatchfaceConfig.starterTemplates()) {
                val row = makeRow().apply {
                    background = LiquidGlass.well(context, 16f)
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) }
                    setOnClickListener {
                        editorConfig = tpl.deepCopy("custom_${System.currentTimeMillis()}", tpl.name)
                        dismiss.run()
                        refreshEditorInspector()
                        refreshEditorPreview()
                        onShowStatus("Loaded template: ${tpl.name}", LiquidGlass.C_ALPINE)
                    }
                }
                LiquidGlass.attachPressPhysics(row, false, false)
                row.addView(TextView(context).apply {
                    text = tpl.name; setTextColor(LiquidGlass.C_TEXT); textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(TextView(context).apply { text = "Edit ›"; setTextColor(LiquidGlass.C_ALPINE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD })
                box.addView(row)
            }
        }
    }

    private fun showExportSheet() {
        onOpenSheet("Export Watchface", "Save hardware-verified files to Downloads/VeloPulse") { box, dismiss ->
            fun addOpt(title: String, sub: String, action: () -> Unit) {
                val r = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = LiquidGlass.well(context, 16f)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
                    setOnClickListener { dismiss.run(); action() }
                }
                LiquidGlass.attachPressPhysics(r, false, false)
                r.addView(TextView(context).apply { text = title; setTextColor(LiquidGlass.C_TEXT); textSize = 14.5f; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) })
                r.addView(TextView(context).apply { text = sub; setTextColor(LiquidGlass.C_TERTIARY); textSize = 12f; setPadding(0, dp(2), 0, 0) })
                box.addView(r)
            }
            addOpt("Watch 4S Binary (.bin)", "466×466 ARGB565-RLE · WatchfaceValidator verified") {
                val snap = editorConfig.deepCopy()
                onShowStatus("Compiling Watch 4S .bin...", LiquidGlass.C_ALPINE)
                ioExecutor.execute {
                    try {
                        val out = WatchfaceStudioCompiler.compileWatch4s(snap)
                        out.previewBitmap.recycle()
                        mainHandler.post {
                            tvEditorMeta?.text = "Verified Watch 4S binary: ${out.binBytes.size / 1024} KB / 960 KB"
                            saveBytesToDownloads("${sanitizeFilename(snap.name)}_watch4s.bin", "application/octet-stream", out.binBytes)
                        }
                    } catch (t: Throwable) {
                        mainHandler.post { onShowStatus("Export failed: ${t.message}", LiquidGlass.C_RED) }
                    }
                }
            }
            addOpt("Haylou RS5 Binary (.bin)", "410×502 LS19 RGB565-RLE with CRC32 header") {
                val snap = editorConfig.deepCopy()
                onShowStatus("Compiling Haylou RS5 .bin...", LiquidGlass.C_ALPINE)
                ioExecutor.execute {
                    try {
                        val bin = WatchfaceStudioCompiler.compileRs5(snap)
                        mainHandler.post {
                            saveBytesToDownloads("${sanitizeFilename(snap.name)}_rs5.bin", "application/octet-stream", bin)
                        }
                    } catch (t: Throwable) {
                        mainHandler.post { onShowStatus("RS5 export failed: ${t.message}", LiquidGlass.C_RED) }
                    }
                }
            }
            addOpt("Shareable Project Bundle (.face.zip)", "Includes config.json + custom photo, font, and GIF assets") {
                val snap = editorConfig.deepCopy()
                ioExecutor.execute {
                    val zip = WatchfacePresetStore.exportFaceZip(snap)
                    mainHandler.post {
                        saveBytesToDownloads("${sanitizeFilename(snap.name)}.face.zip", "application/zip", zip)
                    }
                }
            }
        }
    }

    private fun compileAndFlashConfig(cfg: WatchfaceConfig) {
        val snap = cfg.deepCopy()
        btnEditorFlash?.isEnabled = false
        onShowStatus("Compiling ${snap.name}...", LiquidGlass.C_ALPINE)
        ioExecutor.execute {
            try {
                val out = WatchfaceStudioCompiler.compileWatch4s(snap)
                out.previewBitmap.recycle()
                mainHandler.post {
                    btnEditorFlash?.isEnabled = true
                    tvEditorMeta?.text = "Compiled & verified: ${out.binBytes.size / 1024} KB / 960 KB (${out.validation.flashSectors} sectors)"
                    flashValidatedBinDirect(snap.name, out.binBytes)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    btnEditorFlash?.isEnabled = true
                    onShowStatus("Compile blocked: ${t.message}", LiquidGlass.C_RED)
                }
            }
        }
    }

    // ── Mode 3: On Watch 3-Slot Manager (0xB4 10/12/13 + 0x19) ───────────────

    private fun buildOnWatchSection(): LinearLayout {
        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val hdr = makeGlassCard()
        hdr.addView(makeCardTitle("Watch 4S Installed Watchface Slots"))
        tvOnWatchMeta = TextView(context).apply {
            text = "Tap Refresh Slots to inspect watchfaces on Watch 4S. BLE disconnects automatically after use."
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
            setPadding(0, dp(6), 0, dp(10))
        }
        hdr.addView(tvOnWatchMeta)
        val slotBtnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        slotBtnRow.addView(makeWhitePill("Refresh Slots") {
            Watch4sBleService.connectAndQuerySlots(context)
            onShowStatus("Reading installed slots from Watch 4S...", LiquidGlass.C_ALPINE)
        }.apply {
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        btnDisconnectSlots = makeFrostedPill("Disconnect") {
            Watch4sBleService.requestDisconnect(context)
            onShowStatus("Disconnected — BLE released to Haylou Fun", LiquidGlass.C_GREEN)
        }.apply {
            setTextColor(LiquidGlass.C_AMBER)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        }
        slotBtnRow.addView(btnDisconnectSlots)
        hdr.addView(slotBtnRow)
        wrap.addView(hdr)

        wrap.addView(buildWatchControlsCard())

        slotsListWrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(slotsListWrap)
        return wrap
    }

    private fun buildWatchControlsCard(): LinearLayout {
        val card = makeGlassCard()
        card.addView(makeCardTitle("Watch Controls"))
        card.addView(makeFrostedPill("Find My Watch") {
            onShowStatus("Reaching your watch…", LiquidGlass.C_ALPINE)
            Watch4sBleService.connectAndFindWatch(context) { ok, msg ->
                mainHandler.post { onShowStatus(msg, if (ok) LiquidGlass.C_GREEN else LiquidGlass.C_AMBER) }
            }
        }.apply {
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        })
        val row = makeRow().apply { setPadding(0, dp(10), 0, 0) }
        tvBrightness = TextView(context).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(tvBrightness)
        btnDimmer = makeFrostedPill("−") { stepBrightness(-1) }.apply {
            contentDescription = "Dimmer"
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) }
        }
        btnBrighter = makeFrostedPill("+") { stepBrightness(1) }.apply {
            contentDescription = "Brighter"
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
        row.addView(btnDimmer)
        row.addView(btnBrighter)
        card.addView(row)
        renderBrightness(Watch4sBleService.currentState)
        return card
    }

    private fun stepBrightness(delta: Int) {
        val b = Watch4sBleService.currentState.brightness
        val sent = b != null && Watch4sBleService.setBrightnessIfConnected(b.current + delta) { ok, msg ->
            mainHandler.post { onShowStatus(msg, if (ok) LiquidGlass.C_GREEN else LiquidGlass.C_AMBER) }
        }
        if (!sent) onShowStatus("Watch not ready. Tap Refresh Slots, then try again.", LiquidGlass.C_AMBER)
    }

    private fun renderBrightness(state: Watch4sBleService.LiveState) {
        val b = state.brightness
        val connected = state.connState == Watch4sBleService.ConnState.CONNECTED
        tvBrightness?.text = when {
            b != null -> "Brightness: ${b.current} of ${b.max}"
            connected && state.brightnessChecked -> "Brightness: this watch doesn't report it"
            connected -> "Brightness: asking the watch…"
            else -> "Brightness: tap Refresh Slots to see if your watch supports it"
        }
        for ((btn, usable) in listOf(btnDimmer to (b != null && b.current > b.min), btnBrighter to (b != null && b.current < b.max))) {
            btn?.visibility = if (b != null) View.VISIBLE else View.GONE
            btn?.isEnabled = usable
            btn?.alpha = if (usable) 1f else 0.34f
        }
    }

    private fun renderOnWatchSlots(state: Watch4sBleService.LiveState) {
        renderBrightness(state)
        val wrap = slotsListWrap ?: return
        wrap.removeAllViews()
        val connected = state.connState == Watch4sBleService.ConnState.CONNECTED
        val busy = state.connState == Watch4sBleService.ConnState.CONNECTING || state.connState == Watch4sBleService.ConnState.SCANNING
        val support = state.jieliSupport
        val downloaded = state.downloadedFaceIds
        btnDisconnectSlots?.visibility = if (connected || busy) View.VISIBLE else View.GONE

        tvOnWatchMeta?.text = when {
            busy -> state.statusText
            !connected -> "Idle (zero battery drain). Tap Refresh Slots to briefly connect, inspect free flash & cloud dials, and auto-release BLE."
            support == null && downloaded.isEmpty() -> "Connected to ${state.deviceName}. Loading installed watchfaces..."
            else -> buildString {
                if (support != null) {
                    val freeKb = support.watchFaceMaxSizeBytes / 1024
                    append("Free watchface flash: ${freeKb} KB")
                    append("  ·  Active ID: #${support.displayWatchFace.toString(16).uppercase()}")
                } else {
                    append("Active dial: not reported by the watch")
                    val last = watchStore.activeDialTitle
                    if (last.isNotEmpty()) append(" (last confirmed: $last)")
                }
                append("  ·  Cloud dials: ${downloaded.size}")
            }
        }

        if (downloaded.isNotEmpty()) {
            for ((idx, fid) in downloaded.withIndex()) {
                val isActive = (support != null && support.displayWatchFace == fid)
                val card = makeGlassCard()
                val r = makeRow()
                val c = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                c.addView(TextView(context).apply {
                    text = "Cloud Dial #${idx + 1} · ID #${fid.toString(16).uppercase()}"
                    setTextColor(LiquidGlass.C_TEXT); textSize = 14.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                c.addView(TextView(context).apply {
                    text = if (isActive) "Currently active on Watch 4S" else "Installed on Watch 4S (ID $fid)"
                    setTextColor(if (isActive) LiquidGlass.C_GREEN else LiquidGlass.C_TERTIARY)
                    textSize = 12f
                })
                r.addView(c)
                if (!isActive) {
                    r.addView(makeFrostedPill("Activate") {
                        val sent = Watch4sBleService.activateFaceIfConnected(fid) { ok, msg ->
                            mainHandler.post { onShowStatus(msg, if (ok) LiquidGlass.C_GREEN else LiquidGlass.C_AMBER) }
                        }
                        if (sent) {
                            onShowStatus("Asking the watch to switch to #${fid.toString(16).uppercase()}…", LiquidGlass.C_ALPINE)
                        } else {
                            onShowStatus("Watch not ready. Tap Refresh Slots, then try again.", LiquidGlass.C_AMBER)
                        }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(6)
                        }
                    })
                }
                r.addView(makeFrostedPill("Delete") {
                    if (Watch4sBleService.sendCommandIfConnected(Watch4sProtocol.buildDeleteJieliWatchFaces(intArrayOf(fid)))) {
                        onShowStatus("Asking the watch to delete #${fid.toString(16).uppercase()}…", LiquidGlass.C_AMBER)
                    } else {
                        onShowStatus("Watch not connected. Tap Refresh Slots, then try again.", LiquidGlass.C_AMBER)
                    }
                }.apply { setTextColor(LiquidGlass.C_RED) })
                card.addView(r)
                wrap.addView(card)
            }
        } else if (connected && support != null) {
            val empty = makeGlassCard()
            empty.addView(TextView(context).apply {
                text = "No cloud watchfaces installed yet (${support.watchFaceMaxSizeBytes / 1024} KB free flash ready). Pick any dial in Gallery, Fluid, or Editor and tap Flash."
                setTextColor(LiquidGlass.C_SECONDARY)
                textSize = 12.5f
            })
            wrap.addView(empty)
        }
    }

    // ── Utilities & Catalog Loader ───────────────────────────────────────────

    private fun loadCatalog(): List<CatalogDial> {
        return try {
            val raw = context.assets.open("dials/catalog.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                CatalogDial(
                    id = o.getString("id"),
                    title = o.getString("title"),
                    category = o.optString("category", "Featured"),
                    subtitle = o.optString("subtitle", ""),
                    binAsset = o.getString("binAsset"),
                    previewAsset = o.getString("previewAsset"),
                    sizeBytes = o.optInt("sizeBytes", 0),
                    sectors = o.optInt("sectors", 0)
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun loadAssetPreviewAsync(assetName: String, target: ImageView) {
        ioExecutor.execute {
            val assetPath = if (assetName.startsWith("dials/")) assetName else "dials/$assetName"
            val bmp = runCatching {
                context.assets.open(assetPath).use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            if (bmp != null) {
                mainHandler.post { target.setImageBitmap(bmp) }
            }
        }
    }

    private fun saveBytesToDownloads(filename: String, mime: String, data: ByteArray) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VeloPulse")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(data) }
                    onShowStatus("Saved Downloads/VeloPulse/$filename", LiquidGlass.C_GREEN)
                    return
                }
            }
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "VeloPulse").apply { mkdirs() }
            val out = File(dir, filename)
            out.writeBytes(data)
            onShowStatus("Saved ${out.name}", LiquidGlass.C_GREEN)
        } catch (t: Throwable) {
            onShowStatus("Save failed: ${t.message}", LiquidGlass.C_RED)
        }
    }

    private fun sanitizeFilename(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "velopulse_dial" }

    private fun makeRow() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun makeGlassCard() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = LiquidGlass.card(context, 24f)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
    }

    private fun makeCardTitle(title: String) = TextView(context).apply {
        text = title
        setTextColor(LiquidGlass.C_TERTIARY)
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.03f
        A11y.heading(this)
    }

    private fun makeSectionLabel(title: String) = TextView(context).apply {
        text = title
        setTextColor(LiquidGlass.C_TEXT)
        textSize = 16.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = -0.02f
        A11y.heading(this)
        setPadding(dp(4), dp(16), 0, dp(2))
    }

    private fun makeFrostedPill(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextColor(LiquidGlass.C_TEXT)
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        background = LiquidGlass.frostedPill(context, 16f)
        setPadding(dp(13), dp(8), dp(13), dp(8))
        setOnClickListener { onClick() }
        LiquidGlass.attachPressPhysics(this, false, false)
    }

    private fun makeWhitePill(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextColor(Color.parseColor("#080A0F"))
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        background = LiquidGlass.whitePill(context, 16f)
        setPadding(dp(14), dp(9), dp(14), dp(9))
        setOnClickListener { onClick() }
        LiquidGlass.attachPressPhysics(this, false, false)
    }
}
