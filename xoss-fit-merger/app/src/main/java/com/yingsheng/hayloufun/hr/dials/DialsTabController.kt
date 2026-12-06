package com.yingsheng.hayloufun.hr.dials

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * PC-less Haylou Watch 4S Watchface Studio tab inside VeloPulse:
 *   - Library: All 23 bundled, hardware-verified Watch 4S .bin watchfaces with circular previews
 *   - Photo Studio: On-phone 466x466 ARGB565-RLE compiler (Top / Center / Bottom / No Clock)
 *   - Import .bin: Validate & stage any external Watch 4S .bin from phone storage
 *   - Safe Handoff: Every .bin passes WatchfaceValidator before atomic staging to
 *     DialBridgeProvider (content://com.yingsheng.hayloufun.hr.dial/ls25plate.bin).
 */
class DialsTabController(
    private val context: Context,
    private val onPickPhoto: () -> Unit,
    private val onPickBin: () -> Unit,
    private val onShowStatus: (String, Int) -> Unit
) {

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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var rootScroll: ScrollView? = null
    private var rootCol: LinearLayout? = null
    private var stagedTitleTv: TextView? = null
    private var stagedMetaTv: TextView? = null
    private var stagedBadgeTv: TextView? = null
    private var btnOpenHaylou: TextView? = null
    private var btnClearStaged: TextView? = null

    private var modeLibraryBtn: TextView? = null
    private var modeStudioBtn: TextView? = null
    private var libraryContainer: LinearLayout? = null
    private var studioContainer: LinearLayout? = null

    // Photo studio state
    private var selectedPhotoBitmap: Bitmap? = null
    private var previewBitmap: Bitmap? = null
    private var studioPreviewIv: ImageView? = null
    private var studioStatusTv: TextView? = null
    private var btnCompileStage: TextView? = null
    private var clockPosition = WatchfaceBinaryEncoder.ClockPosition.TOP
    private var clockColor = Color.WHITE
    private var brightnessPct = 90
    private val posButtons = LinkedHashMap<WatchfaceBinaryEncoder.ClockPosition, TextView>()
    private val brightButtons = LinkedHashMap<Int, TextView>()
    private val colorSwatches = LinkedHashMap<Int, View>()

    private var catalog: List<CatalogDial> = emptyList()
    private var activeMode = 0 // 0 = Library, 1 = Photo Studio

    private val cCard = Color.parseColor("#CC111622")
    private val cCardRim = Color.parseColor("#24FFFFFF")
    private val cText = Color.parseColor("#F5F7FA")
    private val cMuted = Color.parseColor("#8D98AE")
    private val cAccent = Color.parseColor("#38BDF8")
    private val cGreen = Color.parseColor("#22C55E")
    private val cAmber = Color.parseColor("#F59E0B")
    private val cRed = Color.parseColor("#EF4444")

    fun buildView(topPadPx: Int, bottomPadPx: Int): View {
        catalog = loadCatalog()
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), topPadPx, dp(16), bottomPadPx)
        }
        rootScroll = scroll
        rootCol = col

        // 1. Header
        col.addView(TextView(context).apply {
            text = "Watch 4S Studio"
            setTextColor(cText)
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        col.addView(TextView(context).apply {
            text = "PC-less watchface library & on-phone photo compiler"
            setTextColor(cMuted)
            textSize = 13f
            setPadding(0, dp(2), 0, dp(14))
        })

        // 2. Active Staged Dial Card
        col.addView(buildStagedCard())
        col.addView(spacer(12))

        // 3. Watch 4S 3-Dial Flash Safety Banner
        col.addView(buildSafetyBanner())
        col.addView(spacer(14))

        // 4. Mode Switcher (Library | Photo Studio)
        col.addView(buildModeSwitcher())
        col.addView(spacer(14))

        // 5. Library Section
        val lib = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        libraryContainer = lib
        populateLibraryGrid(lib)
        col.addView(lib)

        // 6. Photo Studio Section
        val studio = buildPhotoStudioSection()
        studio.visibility = View.GONE
        studioContainer = studio
        col.addView(studio)

        scroll.addView(col, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        refreshStagedBanner()
        return scroll
    }

    fun setInsets(topPadPx: Int, bottomPadPx: Int) {
        rootCol?.setPadding(dp(16), topPadPx, dp(16), bottomPadPx)
    }

    fun onPhotoPicked(uri: Uri) {
        studioStatusTv?.text = "Loading photo..."
        ioExecutor.execute {
            try {
                val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                    // Decode with safe downsampling so huge 50MP photos never OOM
                    val raw = stream.readBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 1400 || bounds.outHeight / sample > 1400) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                }
                if (bmp == null) {
                    mainHandler.post {
                        studioStatusTv?.text = "Could not decode selected image."
                        onShowStatus("Could not decode image.", cRed)
                    }
                    return@execute
                }
                mainHandler.post {
                    selectedPhotoBitmap?.recycle()
                    selectedPhotoBitmap = bmp
                    setActiveMode(1)
                    updateStudioPreview()
                    studioStatusTv?.text = "Photo ready (${bmp.width}x${bmp.height}) — customize clock & compile"
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    studioStatusTv?.text = "Error loading photo: ${t.message}"
                    onShowStatus("Photo load failed: ${t.message}", cRed)
                }
            }
        }
    }

    fun onBinPicked(uri: Uri) {
        onShowStatus("Validating Watch 4S .bin...", cAccent)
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
                        if (total > WatchfaceValidator.MAX_WATCH_BIN_BYTES + 4096) {
                            throw IllegalArgumentException("File exceeds Watch 4S 960 KB limit")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalArgumentException("Could not read file")

                val check = WatchfaceValidator.validate(bytes)
                if (!check.valid) {
                    mainHandler.post {
                        onShowStatus("Blocked unsafe .bin: ${check.reason}", cRed)
                    }
                    return@execute
                }
                val fileName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
                    ?.take(28)?.ifBlank { "Imported Dial" } ?: "Imported Dial"
                DialStager.stage(context, fileName, bytes)
                mainHandler.post {
                    refreshStagedBanner()
                    onShowStatus("Validated & staged $fileName (${check.sizeBytes / 1024} KB)", cGreen)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    onShowStatus("Import blocked: ${t.message}", cRed)
                }
            }
        }
    }

    fun onDestroy() {
        ioExecutor.shutdownNow()
        selectedPhotoBitmap?.recycle()
        selectedPhotoBitmap = null
        previewBitmap?.recycle()
        previewBitmap = null
    }

    private fun buildStagedCard(): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(cCard, cCardRim, 20)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        stagedTitleTv = TextView(context).apply {
            text = "No Watchface Staged"
            setTextColor(cText)
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        stagedMetaTv = TextView(context).apply {
            text = "Pick a dial below or build one from a photo"
            setTextColor(cMuted)
            textSize = 12f
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(stagedTitleTv)
        titleCol.addView(stagedMetaTv)

        stagedBadgeTv = TextView(context).apply {
            text = "IDLE"
            setTextColor(cMuted)
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = pillBg(Color.parseColor("#22FFFFFF"), Color.parseColor("#33FFFFFF"))
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        topRow.addView(titleCol)
        topRow.addView(stagedBadgeTv)
        card.addView(topRow)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        btnOpenHaylou = TextView(context).apply {
            text = "Open Haylou Fun to Flash"
            setTextColor(Color.parseColor("#04131E"))
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = pillBg(cAccent, cAccent)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { openHaylouFun() }
        }
        btnClearStaged = TextView(context).apply {
            text = "Clear"
            setTextColor(cMuted)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = pillBg(Color.parseColor("#18FFFFFF"), cCardRim)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                DialStager.clearStaged(context)
                refreshStagedBanner()
                onShowStatus("Cleared staged dial.", cMuted)
            }
        }
        btnRow.addView(btnOpenHaylou)
        btnRow.addView(btnClearStaged)
        card.addView(btnRow)
        return card
    }

    private fun buildSafetyBanner(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(Color.parseColor("#1A22C55E"), Color.parseColor("#4022C55E"), 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addView(TextView(context).apply {
                text = "WATCH 4S FLASH GUARD · 3-DIAL AUTO-FREE ACTIVE"
                setTextColor(cGreen)
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "Every .bin is RLE-verified (<= 960 KB, 466x466) before staging. When all 3 watch slots are full, patched Haylou Fun safely frees the oldest slot automatically. In Haylou Fun, open Watch Faces and tap Install on any cloud dial."
                setTextColor(Color.parseColor("#D1FAE5"))
                textSize = 11.5f
                setPadding(0, dp(3), 0, 0)
            })
        }
    }

    private fun buildModeSwitcher(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = pillBg(Color.parseColor("#AA111622"), cCardRim)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        modeLibraryBtn = TextView(context).apply {
            text = "Dial Library (${catalog.size})"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { setActiveMode(0) }
        }
        modeStudioBtn = TextView(context).apply {
            text = "Photo Studio"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { setActiveMode(1) }
        }
        bar.addView(modeLibraryBtn)
        bar.addView(modeStudioBtn)
        updateModeButtons()
        return bar
    }

    private fun setActiveMode(mode: Int) {
        activeMode = mode
        libraryContainer?.visibility = if (mode == 0) View.VISIBLE else View.GONE
        studioContainer?.visibility = if (mode == 1) View.VISIBLE else View.GONE
        updateModeButtons()
    }

    private fun updateModeButtons() {
        val activeBg = pillBg(Color.parseColor("#32FFFFFF"), Color.parseColor("#50FFFFFF"))
        modeLibraryBtn?.apply {
            background = if (activeMode == 0) activeBg else null
            setTextColor(if (activeMode == 0) cText else cMuted)
        }
        modeStudioBtn?.apply {
            background = if (activeMode == 1) activeBg else null
            setTextColor(if (activeMode == 1) cText else cMuted)
        }
    }

    private fun populateLibraryGrid(parent: LinearLayout) {
        // Import external .bin button at top of Library
        val importBtn = TextView(context).apply {
            text = "Import Custom .bin File from Phone Storage"
            setTextColor(cText)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = cardBg(Color.parseColor("#2238BDF8"), Color.parseColor("#5538BDF8"), 14)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener { onPickBin() }
        }
        parent.addView(importBtn)
        parent.addView(spacer(12))

        var i = 0
        while (i < catalog.size) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val left = buildDialCard(catalog[i])
            left.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            row.addView(left)
            if (i + 1 < catalog.size) {
                val right = buildDialCard(catalog[i + 1])
                right.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
                row.addView(right)
            } else {
                row.addView(View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(6) }
                })
            }
            parent.addView(row)
            parent.addView(spacer(12))
            i += 2
        }
    }

    private fun buildDialCard(dial: CatalogDial): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = cardBg(cCard, cCardRim, 18)
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }

        // Circular watch bezel preview
        val bezel = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(2), Color.parseColor("#44FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(116), dp(116))
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(dp(110), dp(110), Gravity.CENTER)
        }
        loadCircularAssetThumb(dial.previewAsset, iv)
        bezel.addView(iv)
        card.addView(bezel)

        card.addView(TextView(context).apply {
            text = dial.title
            setTextColor(cText)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, dp(9), 0, dp(2))
        })
        card.addView(TextView(context).apply {
            text = "${dial.category} · ${dial.sizeBytes / 1024} KB"
            setTextColor(cMuted)
            textSize = 11f
            gravity = Gravity.CENTER
        })
        card.addView(TextView(context).apply {
            text = "${dial.sectors} flash sectors"
            setTextColor(Color.parseColor("#64748B"))
            textSize = 10.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, dp(8))
        })

        val stageBtn = TextView(context).apply {
            text = "Stage Dial"
            setTextColor(cText)
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = pillBg(Color.parseColor("#2A38BDF8"), Color.parseColor("#6638BDF8"))
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { stageBundledDial(dial) }
        }
        card.addView(stageBtn)
        return card
    }

    private fun buildPhotoStudioSection(): LinearLayout {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(cCard, cCardRim, 20)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Circular live Watch 4S preview
        val bezel = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(3), Color.parseColor("#55FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(208), dp(208)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        studioPreviewIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(dp(198), dp(198), Gravity.CENTER)
        }
        bezel.addView(studioPreviewIv)
        col.addView(bezel)

        studioStatusTv = TextView(context).apply {
            text = "Pick any photo from your gallery to build a custom Watch 4S dial"
            setTextColor(cMuted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(12))
        }
        col.addView(studioStatusTv)

        // Pick photo button
        col.addView(TextView(context).apply {
            text = "Choose Photo from Gallery"
            setTextColor(cText)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = pillBg(Color.parseColor("#26FFFFFF"), Color.parseColor("#44FFFFFF"))
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener { onPickPhoto() }
        })
        col.addView(spacer(14))

        // Clock Position Selector
        col.addView(sectionLabel("CLOCK POSITION"))
        val posRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        posButtons.clear()
        for (pos in WatchfaceBinaryEncoder.ClockPosition.values()) {
            val tv = TextView(context).apply {
                text = pos.label
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    clockPosition = pos
                    refreshStudioControls()
                    updateStudioPreview()
                }
            }
            posButtons[pos] = tv
            posRow.addView(tv)
        }
        col.addView(posRow)
        col.addView(spacer(12))

        // Clock Color Swatches
        col.addView(sectionLabel("CLOCK ACCENT COLOR"))
        val colorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val palette = intArrayOf(
            Color.WHITE,
            Color.parseColor("#22C55E"),
            Color.parseColor("#38BDF8"),
            Color.parseColor("#F59E0B"),
            Color.parseColor("#F43F5E"),
            Color.parseColor("#A78BFA")
        )
        colorSwatches.clear()
        for (c in palette) {
            val dot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                    marginEnd = dp(10)
                }
                setOnClickListener {
                    clockColor = c
                    refreshStudioControls()
                    updateStudioPreview()
                }
            }
            colorSwatches[c] = dot
            colorRow.addView(dot)
        }
        col.addView(colorRow)
        col.addView(spacer(12))

        // AMOLED Brightness
        col.addView(sectionLabel("BACKGROUND BRIGHTNESS (AMOLED LEGIBILITY)"))
        val brightRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        brightButtons.clear()
        for (pct in intArrayOf(100, 90, 75, 60)) {
            val tv = TextView(context).apply {
                text = "$pct%"
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    brightnessPct = pct
                    refreshStudioControls()
                    updateStudioPreview()
                }
            }
            brightButtons[pct] = tv
            brightRow.addView(tv)
        }
        col.addView(brightRow)
        col.addView(spacer(16))

        // Compile & Stage CTA
        btnCompileStage = TextView(context).apply {
            text = "Compile & Stage Watchface"
            setTextColor(Color.parseColor("#04131E"))
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = pillBg(cGreen, cGreen)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { compileAndStagePhoto() }
        }
        col.addView(btnCompileStage)

        refreshStudioControls()
        return col
    }

    private fun refreshStudioControls() {
        for ((pos, tv) in posButtons) {
            val sel = pos == clockPosition
            tv.background = pillBg(
                if (sel) Color.parseColor("#3338BDF8") else Color.parseColor("#14FFFFFF"),
                if (sel) cAccent else cCardRim
            )
            tv.setTextColor(if (sel) cText else cMuted)
        }
        for ((pct, tv) in brightButtons) {
            val sel = pct == brightnessPct
            tv.background = pillBg(
                if (sel) Color.parseColor("#3338BDF8") else Color.parseColor("#14FFFFFF"),
                if (sel) cAccent else cCardRim
            )
            tv.setTextColor(if (sel) cText else cMuted)
        }
        for ((c, dot) in colorSwatches) {
            val sel = c == clockColor
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                setStroke(dp(if (sel) 3 else 1), if (sel) Color.WHITE else Color.parseColor("#44FFFFFF"))
            }
        }
    }

    private fun updateStudioPreview() {
        val src = selectedPhotoBitmap ?: return
        val opts = PhotoWatchfaceBuilder.BuildOptions(
            clockPosition = clockPosition,
            clockColor = clockColor,
            brightnessPct = brightnessPct
        )
        val rendered = PhotoWatchfaceBuilder.renderCircularPreview(src, opts)
        val circular = clipCircle(rendered)
        rendered.recycle()
        previewBitmap?.recycle()
        previewBitmap = circular
        studioPreviewIv?.setImageBitmap(circular)
    }

    private fun compileAndStagePhoto() {
        val src = selectedPhotoBitmap
        if (src == null) {
            onShowStatus("Choose a photo from your gallery first.", cAmber)
            return
        }
        btnCompileStage?.isEnabled = false
        btnCompileStage?.text = "Compiling & Verifying RLE..."
        studioStatusTv?.text = "Encoding 466x466 ARGB565-RLE + running 6-point safety check..."

        val opts = PhotoWatchfaceBuilder.BuildOptions(
            clockPosition = clockPosition,
            clockColor = clockColor,
            brightnessPct = brightnessPct
        )
        ioExecutor.execute {
            try {
                val out = PhotoWatchfaceBuilder.compileFromBitmap(src, opts)
                out.previewBitmap.recycle()
                val label = "Custom Photo (${clockPosition.label})"
                val valRes = DialStager.stage(context, label, out.binBytes)
                mainHandler.post {
                    btnCompileStage?.isEnabled = true
                    btnCompileStage?.text = "Compile & Stage Watchface"
                    studioStatusTv?.text = "Verified & staged: ${valRes.sizeBytes / 1024} KB · ${valRes.flashSectors} sectors"
                    refreshStagedBanner()
                    onShowStatus("Custom watchface ready (${valRes.sizeBytes / 1024} KB)! Open Haylou Fun.", cGreen)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    btnCompileStage?.isEnabled = true
                    btnCompileStage?.text = "Compile & Stage Watchface"
                    studioStatusTv?.text = "Compile failed: ${t.message}"
                    onShowStatus("Compile failed: ${t.message}", cRed)
                }
            }
        }
    }

    private fun stageBundledDial(dial: CatalogDial) {
        onShowStatus("Validating ${dial.title}...", cAccent)
        ioExecutor.execute {
            try {
                val bytes = context.assets.open(dial.binAsset).use { it.readBytes() }
                val res = DialStager.stage(context, dial.title, bytes)
                mainHandler.post {
                    refreshStagedBanner()
                    onShowStatus("Staged ${dial.title} (${res.sizeBytes / 1024} KB) — tap Open Haylou Fun", cGreen)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    onShowStatus("Failed to stage ${dial.title}: ${t.message}", cRed)
                }
            }
        }
    }

    private fun refreshStagedBanner() {
        val info = DialStager.getStagedInfo(context)
        if (info == null) {
            stagedTitleTv?.text = "No Watchface Staged"
            stagedMetaTv?.text = "Pick a dial below or build one from a photo"
            stagedBadgeTv?.text = "IDLE"
            stagedBadgeTv?.setTextColor(cMuted)
            stagedBadgeTv?.background = pillBg(Color.parseColor("#18FFFFFF"), cCardRim)
            btnClearStaged?.visibility = View.GONE
        } else {
            stagedTitleTv?.text = info.name
            stagedMetaTv?.text = "${info.sizeBytes / 1024} KB · ${info.flashSectors} flash sectors · RLE verified"
            stagedBadgeTv?.text = "READY"
            stagedBadgeTv?.setTextColor(cGreen)
            stagedBadgeTv?.background = pillBg(Color.parseColor("#2422C55E"), Color.parseColor("#5522C55E"))
            btnClearStaged?.visibility = View.VISIBLE
        }
    }

    private fun openHaylouFun() {
        val launch = context.packageManager.getLaunchIntentForPackage("com.yingsheng.hayloufun")
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            onShowStatus("In Haylou Fun: tap Install on any cloud dial to flash.", cAccent)
        } else {
            onShowStatus("Patched Haylou Fun is not installed.", cRed)
        }
    }

    private fun loadCatalog(): List<CatalogDial> {
        return try {
            val text = context.assets.open("dials/catalog.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
            val list = ArrayList<CatalogDial>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    CatalogDial(
                        id = o.getString("id"),
                        title = o.getString("title"),
                        category = o.getString("category"),
                        subtitle = o.getString("subtitle"),
                        binAsset = o.getString("binAsset"),
                        previewAsset = o.getString("previewAsset"),
                        sizeBytes = o.getInt("sizeBytes"),
                        sectors = o.getInt("sectors")
                    )
                )
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun loadCircularAssetThumb(assetPath: String, iv: ImageView) {
        ioExecutor.execute {
            try {
                val bmp = context.assets.open(assetPath).use { BitmapFactory.decodeStream(it) } ?: return@execute
                val circ = clipCircle(bmp)
                bmp.recycle()
                mainHandler.post { iv.setImageBitmap(circ) }
            } catch (_: Throwable) {
            }
        }
    }

    private fun clipCircle(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val path = Path().apply { addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW) }
        c.clipPath(path)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(src, null, RectF(0f, 0f, size.toFloat(), size.toFloat()), paint)
        return out
    }

    private fun sectionLabel(title: String): TextView = TextView(context).apply {
        text = title
        setTextColor(cMuted)
        textSize = 10.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(0, 0, 0, dp(6))
    }

    private fun cardBg(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun pillBg(fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(24).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun spacer(hDp: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(hDp))
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density + 0.5f).toInt()
}
