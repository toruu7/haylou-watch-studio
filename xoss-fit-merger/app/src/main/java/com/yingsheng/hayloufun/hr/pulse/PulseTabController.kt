package com.yingsheng.hayloufun.hr.pulse

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.yingsheng.hayloufun.hr.LiquidGlass
import com.yingsheng.hayloufun.hr.PullRefreshScrollView
import com.yingsheng.hayloufun.hr.XossHomeWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Full-featured Pulse Biometrics Hub inside VeloPulse.
 * Provides 5 dedicated sub-pages (Overview · Sleep · Recovery · Strain · Journal)
 * with date navigation (< >), interactive touch-scrub Canvas graphs, 30-night personal
 * baseline bands, HR zones, Energy Bank curve, Weekly Review, and Journal impact correlations.
 */
class PulseTabController(
    private val activity: Activity,
    private val onRequestHealthConnectPermissions: () -> Unit
) {
    private val dp = activity.resources.displayMetrics.density
    private val store = PulseStore(activity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var isSyncing = false
    private var lastAutoSyncMs = 0L

    private var activeSubPage = 0 // 0=Overview, 1=Sleep, 2=Recovery, 3=Strain, 4=Journal
    private var selectedDayIdx = -1
    private var cachedScores: List<PulseDailyScore> = emptyList()
    private var cachedTags: Map<String, Set<String>> = emptyMap()
    private var cachedTagDefs: List<JournalTagDef> = DefaultJournalTags.ALL
    private var cachedCorrs: List<JournalCorrelation> = emptyList()
    private var cachedWeekly: WeeklyReviewStats? = null
    private var cachedRecentNotes: List<Pair<String, String>> = emptyList()
    private var lastLoadedNoteDate: String? = null

    private lateinit var tvSubtitle: TextView
    private lateinit var tvDateNav: TextView
    private lateinit var btnPrevDay: TextView
    private lateinit var btnNextDay: TextView
    private lateinit var btnSyncHc: TextView
    private lateinit var pulseScroll: PullRefreshScrollView
    private val subTabButtons = ArrayList<TextView>(5)
    private val subPageContainers = ArrayList<LinearLayout>(5)

    // Sub-page 0: Overview
    private lateinit var ringsView: PulseRingsView
    private lateinit var tvConfidence: TextView
    private lateinit var tvEnergyAge: TextView
    private lateinit var tvLatestHr: TextView
    private lateinit var btnLiveBleHr: TextView
    private lateinit var intradayHrChart: PulseIntradayHrChartView
    private var liveBleClient: WatchLiveHrBleClient? = null
    private var liveBleBpm: Int? = null
    private lateinit var tvCoachHeadline: TextView
    private lateinit var tvCoachBody: TextView
    private lateinit var strainTargetBar: PulseStrainTargetBarView
    private lateinit var tvHealthStatus: TextView
    private lateinit var tvVitalsRow: TextView
    private lateinit var tvAlertsList: TextView
    private lateinit var energyCurveView: PulseEnergyCurveView
    private lateinit var tvWeeklyReview: TextView

    // Sub-page 1: Sleep
    private lateinit var tvSleepHero: TextView
    private lateinit var tvSleepMeta: TextView
    private lateinit var sleepStagesView: PulseSleepStagesView
    private lateinit var sleepTrendChart: PulseBandChartView

    // Sub-page 2: Recovery
    private lateinit var tvRecHero: TextView
    private lateinit var tvRecBreakdown: TextView
    private lateinit var tvHrvBadge: TextView
    private lateinit var tvHrvMeta: TextView
    private lateinit var hrvBandChart: PulseBandChartView
    private lateinit var tvRhrMeta: TextView
    private lateinit var rhrBandChart: PulseBandChartView

    // Sub-page 3: Strain
    private lateinit var tvStrainHero: TextView
    private lateinit var tvStrainMeta: TextView
    private lateinit var dualTrendChart: PulseTrendChartView
    private lateinit var hrZonesView: PulseHrZonesView

    // Sub-page 4: Journal
    private lateinit var tvJournalDate: TextView
    private lateinit var journalChipContainer: LinearLayout
    private lateinit var etCustomTag: EditText
    private lateinit var btnAddCustomTag: TextView
    private lateinit var etJournalNote: EditText
    private lateinit var btnSaveNote: TextView
    private lateinit var tvSavedNotesList: TextView
    private lateinit var corrBarsView: PulseCorrelationBarsView

    fun buildView(topInsetPx: Int, bottomInsetPx: Int): View {
        pulseScroll = PullRefreshScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), topInsetPx + dp(12), dp(16), bottomInsetPx + dp(116))
            setTopInsetPx(topInsetPx)
            setOnRefreshListener { triggerSyncOrPermissions(manual = true) }
        }
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        // ── Header + Settings + Sync HC ──
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(activity).apply {
            text = "Pulse"
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 30f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -0.03f
        })
        tvSubtitle = TextView(activity).apply {
            text = store.getLastSyncStatus()
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 12f
        }
        titleCol.addView(tvSubtitle)

        val btnSettings = makePillButton("⚙", Color.parseColor("#161A23"), Color.parseColor("#C2C9D6")) {
            showPulseSettingsDialog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        btnSyncHc = makePillButton("Sync HC", Color.parseColor("#172A22"), Color.parseColor("#4ADE80")) {
            triggerSyncOrPermissions(manual = true)
        }
        headerRow.addView(titleCol)
        headerRow.addView(btnSettings)
        headerRow.addView(btnSyncHc)
        root.addView(headerRow)

        // Date navigation bar (< Latest · 2026-12-05 >)
        val dateBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        btnPrevDay = makePillButton("‹", Color.parseColor("#151922"), Color.WHITE) {
            if (selectedDayIdx > 0) { selectedDayIdx--; bindAllPages() }
        }
        tvDateNav = TextView(activity).apply {
            text = "Today"
            setTextColor(Color.parseColor("#D6DCE8"))
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnNextDay = makePillButton("›", Color.parseColor("#151922"), Color.WHITE) {
            if (selectedDayIdx < cachedScores.size - 1) { selectedDayIdx++; bindAllPages() }
        }
        dateBar.addView(btnPrevDay)
        dateBar.addView(tvDateNav)
        dateBar.addView(btnNextDay)
        root.addView(dateBar)

        // ── 5-Page Segmented Switcher (Overview · Sleep · Recovery · Strain · Journal) ──
        val segBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E1016"))
                cornerRadius = 12f * dp
                setStroke(dp(1), Color.parseColor("#232836"))
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6)
            layoutParams = lp
        }
        val names = arrayOf("Home", "Sleep", "Recovery", "Strain", "Journal")
        subTabButtons.clear()
        names.forEachIndexed { idx, lbl ->
            val btn = TextView(activity).apply {
                text = lbl
                textSize = 11.5f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(2), dp(8), dp(2), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { switchSubPage(idx) }
            }
            subTabButtons.add(btn)
            segBar.addView(btn)
        }
        root.addView(segBar)

        // Build all 5 sub-page containers
        subPageContainers.clear()
        subPageContainers.add(buildOverviewPage())
        subPageContainers.add(buildSleepPage())
        subPageContainers.add(buildRecoveryPage())
        subPageContainers.add(buildStrainPage())
        subPageContainers.add(buildJournalPage())
        for (c in subPageContainers) root.addView(c)

        pulseScroll.addView(root)
        switchSubPage(0)
        refreshFromStore()
        return pulseScroll
    }

    fun setTopInsetPx(px: Int) {
        if (::pulseScroll.isInitialized) pulseScroll.setTopInsetPx(px)
    }

    private fun showPulseSettingsDialog() {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val lblHr = TextView(activity).apply {
            text = "Max Heart Rate (bpm) — calibrates HR Zones & Strain"
            textSize = 12.5f
        }
        val etMaxHr = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(store.getUserMaxHr().toString())
        }
        val lblSleep = TextView(activity).apply {
            text = "Daily Sleep Need (minutes, e.g. 480 = 8h, 450 = 7h30m)"
            textSize = 12.5f
            setPadding(0, dp(10), 0, 0)
        }
        val etSleep = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(store.getSleepNeedMin().toString())
        }
        val cbBriefing = CheckBox(activity).apply {
            text = "Morning Readiness notification (once daily)"
            isChecked = store.isMorningBriefingEnabled()
            setPadding(0, dp(10), 0, 0)
        }
        box.addView(lblHr)
        box.addView(etMaxHr)
        box.addView(lblSleep)
        box.addView(etSleep)
        box.addView(cbBriefing)

        AlertDialog.Builder(activity)
            .setTitle("VeloPulse Calibration")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val mh = etMaxHr.text?.toString()?.toIntOrNull()
                val sn = etSleep.text?.toString()?.toIntOrNull()
                if (mh != null) store.setUserMaxHr(mh)
                if (sn != null) store.setSleepNeedMin(sn)
                store.setMorningBriefingEnabled(cbBriefing.isChecked)
                Toast.makeText(activity, "Saved Max HR ${store.getUserMaxHr()} · Sleep ${store.getSleepNeedMin()}m", Toast.LENGTH_SHORT).show()
                refreshFromStore()
            }
            .setNeutralButton("Preview Briefing") { _, _ ->
                val latest = cachedScores.lastOrNull()
                if (latest == null) {
                    Toast.makeText(activity, "Sync Health Connect first", Toast.LENGTH_SHORT).show()
                } else {
                    val sent = PulseNotificationHelper.maybePostMorningBriefing(activity, store, latest, forcePreview = true)
                    Toast.makeText(
                        activity,
                        if (sent) "Sent Morning Readiness notification" else "Enable Notifications permission in Android Settings",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun onDestroy() {
        liveBleClient?.disconnect("Closed")
        scope.cancel()
        try {
            store.close()
        } catch (_: Throwable) {
        }
    }

    private fun switchSubPage(idx: Int) {
        activeSubPage = idx
        subTabButtons.forEachIndexed { i, btn ->
            val active = (i == idx)
            btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#8B93A5"))
            btn.background = if (active) GradientDrawable().apply {
                setColor(Color.parseColor("#1E2433"))
                cornerRadius = 9f * dp
            } else null
        }
        subPageContainers.forEachIndexed { i, cont ->
            cont.visibility = if (i == idx) View.VISIBLE else View.GONE
        }
    }

    // ── Page 0: Overview ─────────────────────────────────────────────────────
    private fun buildOverviewPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        // 1. Rings + Energy Bank + Pulse Age
        val ringsCard = makeGlassCard()
        val rHead = makeRow()
        rHead.addView(makeCardTitle("Readiness Overview").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvConfidence = TextView(activity).apply {
            text = "Calibrating"
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 11f
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = pillBg(Color.parseColor("#181C24"))
        }
        rHead.addView(tvConfidence)
        ringsCard.addView(rHead)
        ringsView = PulseRingsView(activity).apply {
            onRingTapped = { ringIdx -> switchSubPage(ringIdx + 1) } // 0->Sleep, 1->Recovery, 2->Strain
        }
        ringsCard.addView(ringsView)
        tvEnergyAge = TextView(activity).apply {
            setTextColor(Color.parseColor("#B0B8C7"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        ringsCard.addView(tvEnergyAge)
        col.addView(ringsCard)

        // 2. Intraday Heart Rate Curve + On-Demand Watch 4S Live BLE HR (0x180D)
        val hrCard = makeGlassCard()
        val hrHead = makeRow()
        hrHead.addView(makeCardTitle("24h Heart Rate").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvLatestHr = TextView(activity).apply {
            setTextColor(Color.parseColor("#F87171"))
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, 0, dp(8), 0)
        }
        btnLiveBleHr = makePillButton("Live BLE", Color.parseColor("#181C26"), Color.parseColor("#9BA3B2")) {
            if (liveBleClient == null) {
                liveBleClient = WatchLiveHrBleClient(
                    context = activity,
                    onStatus = { connected, label ->
                        btnLiveBleHr.text = if (connected) "● Live" else "Live BLE"
                        btnLiveBleHr.setTextColor(if (connected) Color.parseColor("#4ADE80") else Color.parseColor("#9BA3B2"))
                        btnLiveBleHr.background = pillBg(if (connected) Color.parseColor("#172A22") else Color.parseColor("#181C26"))
                        if (!connected) liveBleBpm = null
                        tvSubtitle.text = label
                        bindAllPages()
                    },
                    onBpm = { bpm ->
                        liveBleBpm = bpm
                        tvLatestHr.text = "● LIVE $bpm bpm"
                        tvLatestHr.setTextColor(Color.parseColor("#4ADE80"))
                    }
                )
            }
            liveBleClient?.toggle()
        }
        hrHead.addView(tvLatestHr)
        hrHead.addView(btnLiveBleHr)
        hrCard.addView(hrHead)
        intradayHrChart = PulseIntradayHrChartView(activity)
        hrCard.addView(intradayHrChart)
        col.addView(hrCard)

        // 3. Strain Coach + Target Band Bar
        val coachCard = makeGlassCard()
        coachCard.addView(makeCardTitle("Daily Strain Coach"))
        tvCoachHeadline = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(4))
        }
        strainTargetBar = PulseStrainTargetBarView(activity)
        tvCoachBody = TextView(activity).apply {
            setTextColor(Color.parseColor("#A0A8B8"))
            textSize = 12.5f
            setPadding(0, dp(4), 0, 0)
        }
        coachCard.addView(tvCoachHeadline)
        coachCard.addView(strainTargetBar)
        coachCard.addView(tvCoachBody)
        col.addView(coachCard)

        // 4. Health Monitor
        val healthCard = makeGlassCard()
        val hHead = makeRow()
        hHead.addView(makeCardTitle("Health Monitor").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvHealthStatus = TextView(activity).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        hHead.addView(tvHealthStatus)
        healthCard.addView(hHead)
        tvVitalsRow = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 13f
            setPadding(0, dp(8), 0, dp(4))
        }
        tvAlertsList = TextView(activity).apply {
            setTextColor(Color.parseColor("#9BA3B2"))
            textSize = 12.5f
        }
        healthCard.addView(tvVitalsRow)
        healthCard.addView(tvAlertsList)
        col.addView(healthCard)

        // 5. Energy Bank Curve
        val energyCard = makeGlassCard()
        energyCard.addView(makeCardTitle("Intraday Energy Bank"))
        energyCurveView = PulseEnergyCurveView(activity)
        energyCard.addView(energyCurveView)
        col.addView(energyCard)

        // 6. Week in Review
        val weekCard = makeGlassCard()
        weekCard.addView(makeCardTitle("Your Week in Review"))
        tvWeeklyReview = TextView(activity).apply {
            setTextColor(Color.parseColor("#C5CCD9"))
            textSize = 12.5f
            setLineSpacing(3 * dp, 1.15f)
            setPadding(0, dp(6), 0, 0)
        }
        weekCard.addView(tvWeeklyReview)
        col.addView(weekCard)

        return col
    }

    // ── Page 1: Sleep ────────────────────────────────────────────────────────
    private fun buildSleepPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val hero = makeGlassCard()
        hero.addView(makeCardTitle("Sleep Performance"))
        tvSleepHero = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 26f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        tvSleepMeta = TextView(activity).apply {
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 12.5f
        }
        hero.addView(tvSleepHero)
        hero.addView(tvSleepMeta)
        col.addView(hero)

        val stageCard = makeGlassCard()
        stageCard.addView(makeCardTitle("Sleep Stage Breakdown"))
        sleepStagesView = PulseSleepStagesView(activity)
        stageCard.addView(sleepStagesView)
        col.addView(stageCard)

        val trendCard = makeGlassCard()
        trendCard.addView(makeCardTitle("14-Night Sleep Duration (min · Shaded = Usual Range)"))
        sleepTrendChart = PulseBandChartView(activity)
        trendCard.addView(sleepTrendChart)
        col.addView(trendCard)

        return col
    }

    // ── Page 2: Recovery & HRV / RHR Baselines ───────────────────────────────
    private fun buildRecoveryPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val hero = makeGlassCard()
        hero.addView(makeCardTitle("Recovery Breakdown"))
        tvRecHero = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 26f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        tvRecBreakdown = TextView(activity).apply {
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 12.5f
            setLineSpacing(3 * dp, 1.1f)
        }
        hero.addView(tvRecHero)
        hero.addView(tvRecBreakdown)
        col.addView(hero)

        val hrvCard = makeGlassCard()
        val hh = makeRow()
        hh.addView(makeCardTitle("HRV Status · 14-Day Usual Range").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvHrvBadge = TextView(activity).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        hh.addView(tvHrvBadge)
        hrvCard.addView(hh)
        tvHrvMeta = TextView(activity).apply {
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 12f
            setPadding(0, dp(4), 0, dp(4))
        }
        hrvBandChart = PulseBandChartView(activity)
        hrvCard.addView(tvHrvMeta)
        hrvCard.addView(hrvBandChart)
        col.addView(hrvCard)

        val rhrCard = makeGlassCard()
        rhrCard.addView(makeCardTitle("Resting Heart Rate · 14-Day Baseline Band"))
        tvRhrMeta = TextView(activity).apply {
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 12f
            setPadding(0, dp(4), 0, dp(4))
        }
        rhrBandChart = PulseBandChartView(activity)
        rhrCard.addView(tvRhrMeta)
        rhrCard.addView(rhrBandChart)
        col.addView(rhrCard)

        return col
    }

    // ── Page 3: Strain & HR Zones ────────────────────────────────────────────
    private fun buildStrainPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val hero = makeGlassCard()
        hero.addView(makeCardTitle("Cardiovascular Strain"))
        tvStrainHero = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 26f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        tvStrainMeta = TextView(activity).apply {
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 12.5f
        }
        hero.addView(tvStrainHero)
        hero.addView(tvStrainMeta)
        col.addView(hero)

        val trendCard = makeGlassCard()
        val th = makeRow()
        th.addView(makeCardTitle("14-Day Recovery vs. Strain").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        th.addView(TextView(activity).apply {
            text = "● Recovery   ● Strain"
            setTextColor(Color.parseColor("#9BA3B2"))
            textSize = 11f
        })
        trendCard.addView(th)
        dualTrendChart = PulseTrendChartView(activity)
        trendCard.addView(dualTrendChart)
        col.addView(trendCard)

        val zoneCard = makeGlassCard()
        zoneCard.addView(makeCardTitle("Heart Rate Zones Distribution"))
        hrZonesView = PulseHrZonesView(activity)
        zoneCard.addView(hrZonesView)
        col.addView(zoneCard)

        return col
    }

    // ── Page 4: Journal & Recovery Correlations ──────────────────────────────
    private fun buildJournalPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val logCard = makeGlassCard()
        tvJournalDate = makeCardTitle("Daily Habit Log")
        logCard.addView(tvJournalDate)
        journalChipContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        logCard.addView(journalChipContainer)

        // Add Custom Habit Tag row
        val customRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        etCustomTag = EditText(activity).apply {
            hint = "Add custom habit (e.g. Creatine, Sauna)..."
            setHintTextColor(Color.parseColor("#6E7687"))
            setTextColor(Color.WHITE)
            textSize = 13f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161A23"))
                cornerRadius = 10f * dp
            }
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        btnAddCustomTag = makePillButton("+ Add", Color.parseColor("#1D2A24"), Color.parseColor("#4ADE80")) {
            val raw = etCustomTag.text?.toString()?.trim() ?: ""
            if (raw.isEmpty()) {
                Toast.makeText(activity, "Type a habit name first", Toast.LENGTH_SHORT).show()
                return@makePillButton
            }
            val activeDate = selectedScore()?.dateIso ?: LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            etCustomTag.setText("")
            scope.launch {
                val created = withContext(Dispatchers.IO) {
                    val def = store.addCustomJournalTag(raw)
                    if (def != null) store.toggleJournalTag(activeDate, def.id)
                    def
                }
                if (created != null) {
                    Toast.makeText(activity, "Added & logged \"${created.label}\"", Toast.LENGTH_SHORT).show()
                    refreshFromStore()
                }
            }
        }
        customRow.addView(etCustomTag)
        customRow.addView(btnAddCustomTag)
        logCard.addView(customRow)

        // Daily Note row
        val noteRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        etJournalNote = EditText(activity).apply {
            hint = "Add note for this day (e.g. leg soreness, travel)..."
            setHintTextColor(Color.parseColor("#6E7687"))
            setTextColor(Color.WHITE)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161A23"))
                cornerRadius = 10f * dp
            }
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        btnSaveNote = makePillButton("Save", Color.parseColor("#2563EB"), Color.WHITE) {
            val d = selectedScore()?.dateIso ?: LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            val txt = etJournalNote.text?.toString()?.trim() ?: ""
            scope.launch {
                withContext(Dispatchers.IO) { store.saveJournalNote(d, txt) }
                lastLoadedNoteDate = d
                val msg = if (txt.isEmpty()) "Cleared note for $d" else "Saved note for $d"
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                refreshFromStore()
            }
        }
        noteRow.addView(etJournalNote)
        noteRow.addView(btnSaveNote)
        logCard.addView(noteRow)

        tvSavedNotesList = TextView(activity).apply {
            setTextColor(Color.parseColor("#A5AEBE"))
            textSize = 12f
            setLineSpacing(3 * dp, 1.15f)
            setPadding(0, dp(10), 0, 0)
        }
        logCard.addView(tvSavedNotesList)
        col.addView(logCard)

        val corrCard = makeGlassCard()
        corrCard.addView(makeCardTitle("Next-Day Recovery Impact (30-Day Correlations)"))
        corrBarsView = PulseCorrelationBarsView(activity)
        corrCard.addView(corrBarsView)
        col.addView(corrCard)

        return col
    }

    // ── Sync & Store Binding ─────────────────────────────────────────────────
    fun onResumeSync() {
        if (isSyncing) return
        val now = System.currentTimeMillis()
        if (now - lastAutoSyncMs < 30_000L && cachedScores.isNotEmpty()) {
            refreshFromStore()
            return
        }
        scope.launch {
            val hasPerm = withContext(Dispatchers.IO) { HealthConnectBridge.hasCoreReadPermissions(activity) }
            if (hasPerm) {
                lastAutoSyncMs = System.currentTimeMillis()
                val days = if (store.isInitialBackfillDone()) 7 else 180
                runSync(days)
            } else {
                refreshFromStore()
            }
        }
    }

    fun onHealthConnectPermissionsResult() {
        lastAutoSyncMs = System.currentTimeMillis()
        runSync(180)
    }

    private fun triggerSyncOrPermissions(manual: Boolean = false) {
        if (isSyncing) return
        scope.launch {
            if (!HealthConnectBridge.isAvailable(activity)) {
                tvSubtitle.text = "Install Google Health Connect from Play Store"
                return@launch
            }
            val hasPerm = withContext(Dispatchers.IO) { HealthConnectBridge.hasCoreReadPermissions(activity) }
            if (!hasPerm) {
                onRequestHealthConnectPermissions()
            } else {
                val days = if (!store.isInitialBackfillDone()) 180 else if (manual) 30 else 7
                runSync(days)
            }
        }
    }

    private fun runSync(daysBack: Int) {
        if (isSyncing) return
        isSyncing = true
        tvSubtitle.text = if (daysBack >= 180) "Backfilling 180d Health Connect..." else "Syncing Health Connect (${daysBack}d)..."
        btnSyncHc.isEnabled = false
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    val r = HealthConnectBridge.syncFromHealthConnect(activity, store, daysBack = daysBack)
                    if (r.ok && daysBack >= 180) store.markInitialBackfillDone()
                    r
                }
                tvSubtitle.text = res.message
                refreshFromStore()
            } finally {
                isSyncing = false
                btnSyncHc.isEnabled = true
            }
        }
    }

    fun refreshFromStore() {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val inputs = store.loadAllDailyInputs()
                val tagsMap = store.loadJournalTagsByDate()
                val tagDefs = store.loadAllJournalTagDefs()
                val recentNotes = store.loadRecentNotes(6)
                val maxHr = store.getUserMaxHr()
                val sleepNeed = store.getSleepNeedMin()
                arrayOf(inputs, tagsMap, tagDefs, recentNotes, maxHr, sleepNeed)
            }
            @Suppress("UNCHECKED_CAST")
            val inputs = loaded[0] as List<DailyBioInput>
            @Suppress("UNCHECKED_CAST")
            val tagsMap = loaded[1] as Map<String, Set<String>>
            @Suppress("UNCHECKED_CAST")
            val tagDefs = loaded[2] as List<JournalTagDef>
            @Suppress("UNCHECKED_CAST")
            val recentNotes = loaded[3] as List<Pair<String, String>>
            val maxHr = loaded[4] as Int
            val sleepNeed = loaded[5] as Int

            val scores = withContext(Dispatchers.Default) {
                PulseScoringEngine.scoreTimeline(inputs, maxHr, sleepNeed)
            }
            val corrs = withContext(Dispatchers.Default) {
                PulseScoringEngine.computeJournalCorrelations(scores, tagsMap, tagDefs)
            }
            val weekly = withContext(Dispatchers.Default) { PulseScoringEngine.computeWeeklyReview(scores) }

            scores.lastOrNull()?.let { latest ->
                val summary = "Rec ${latest.recoveryScore ?: "--"}% · Str ${latest.strainScore21}"
                withContext(Dispatchers.IO) { store.setLatestWidgetSummary(summary) }
                XossHomeWidgetProvider.requestRefreshAll(activity)
                PulseNotificationHelper.maybePostMorningBriefing(activity, store, latest, forcePreview = false)
            }

            cachedScores = scores
            cachedTags = tagsMap
            cachedTagDefs = tagDefs
            cachedRecentNotes = recentNotes
            cachedCorrs = corrs
            cachedWeekly = weekly
            if (selectedDayIdx < 0 || selectedDayIdx >= scores.size) {
                selectedDayIdx = scores.size - 1
            }
            bindAllPages()
        }
    }

    private fun selectedScore(): PulseDailyScore? {
        if (cachedScores.isEmpty()) return null
        return cachedScores[selectedDayIdx.coerceIn(0, cachedScores.size - 1)]
    }

    private fun bindAllPages() {
        val s = selectedScore()
        val todayIso = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val activeDate = s?.dateIso ?: todayIso

        btnPrevDay.alpha = if (selectedDayIdx > 0) 1f else 0.35f
        btnNextDay.alpha = if (selectedDayIdx in 0 until cachedScores.size - 1) 1f else 0.35f
        tvDateNav.text = if (s == null) "No Synced Days"
        else if (selectedDayIdx == cachedScores.size - 1) "Latest · ${s.dateIso}"
        else s.dateIso

        if (s == null) {
            ringsView.setMetrics(null, null, 0, 0.0)
            tvConfidence.text = "No Data"
            tvEnergyAge.text = "Tap Sync HC above to load your Watch 4S data"
            tvLatestHr.text = "-- bpm"
            intradayHrChart.setData(List(24) { null }, null)
            tvCoachHeadline.text = "Connect Health Connect to begin"
            tvCoachBody.text = "Your Watch 4S Sleep, Heart Rate, Steps, and Workouts load automatically."
            strainTargetBar.setTarget(0, 60, 90)
            tvHealthStatus.text = "IDLE"
            tvHealthStatus.setTextColor(Color.parseColor("#9BA3B2"))
            tvVitalsRow.text = "RHR --  ·  HRV --  ·  SpO2 --  ·  Stress --"
            tvAlertsList.text = "100% local on-device scoring."
            energyCurveView.setCurve(emptyList())
            tvWeeklyReview.text = "Sync at least 1 day to see your weekly summary."
        } else {
            // Overview
            ringsView.setMetrics(s.sleepScore, s.recoveryScore, s.strainTargetPct, s.strainScore21)
            tvConfidence.text = when (s.confidence) {
                ScoreConfidence.FULL -> "Full · ${s.baselineDaysUsed}d"
                ScoreConfidence.ESTIMATED_HRV -> "Est. HRV · ${s.baselineDaysUsed}d"
                ScoreConfidence.PARTIAL -> "Partial · ${s.baselineDaysUsed}d"
                ScoreConfidence.CALIBRATING -> "Calibrating (${s.baselineDaysUsed}/3d)"
            }
            val ageStr = s.pulseAgeDeltaYrs?.let { String.format("%+.1fy", it) } ?: "--"
            tvEnergyAge.text = "Energy Bank ${s.energyBank}%  ·  Pulse Age $ageStr  ·  Steps ${s.steps}"
            if (liveBleBpm != null) {
                tvLatestHr.text = "● LIVE $liveBleBpm bpm"
                tvLatestHr.setTextColor(Color.parseColor("#4ADE80"))
            } else {
                tvLatestHr.text = "${s.latestHrBpm ?: "--"} bpm · ${s.minHrBpm ?: "--"}–${s.maxHrBpm ?: "--"}"
                tvLatestHr.setTextColor(Color.parseColor("#F87171"))
            }
            intradayHrChart.setData(s.hourlyHrAvg, s.rhrBpm)

            strainTargetBar.setTarget(s.strainTargetPct, s.strainTargetLowPct, s.strainTargetHighPct)
            if (s.moderateMinRemaining > 0) {
                tvCoachHeadline.text = "Room for more strain (${s.strainTargetPct}% of target)"
                tvCoachBody.text = "Target is ${s.strainTargetLowPct}–${s.strainTargetHighPct}%. About ${s.moderateMinRemaining} min of moderate cycling or activity puts you in range."
            } else {
                tvCoachHeadline.text = "Daily strain target reached (${s.strainTargetPct}%)"
                tvCoachBody.text = "Strain ${s.strainScore21} / 21 is inside or above your ${s.strainTargetLowPct}–${s.strainTargetHighPct}% target band."
            }

            val rhrTxt = s.rhrBpm?.let { "$it bpm" } ?: "--"
            val hrvTxt = s.hrvMs?.let { "$it ms" + if (s.hrvIsEstimated) " (est)" else "" } ?: "--"
            val spo2Txt = s.spo2Pct?.let { "$it%" } ?: "--"
            val stressTxt = s.stressScore?.let { "$it (${s.stressLabel})" } ?: "--"
            tvVitalsRow.text = "RHR $rhrTxt  ·  HRV $hrvTxt  ·  SpO2 $spo2Txt  ·  Stress $stressTxt"

            if (s.healthAlerts.isEmpty()) {
                tvHealthStatus.text = "WITHIN RANGE"
                tvHealthStatus.setTextColor(Color.parseColor("#4ADE80"))
                tvAlertsList.text = "All measured vitals are within your 30-night personal range."
            } else {
                tvHealthStatus.text = "${s.healthAlerts.size} OUT OF RANGE"
                tvHealthStatus.setTextColor(Color.parseColor("#F87171"))
                tvAlertsList.text = s.healthAlerts.joinToString("\n") {
                    "• ${it.metric}: ${it.valueText} (${it.status} vs ${it.rangeText})"
                }
            }
            energyCurveView.setCurve(s.hourlyEnergyCurve)

            val w = cachedWeekly
            tvWeeklyReview.text = if (w == null) "Not enough days yet." else buildString {
                append("Last ${w.daysCount} days summary:\n")
                val rDelta = w.recoveryDeltaVsPrev?.let { if (it >= 0) " (+$it%)" else " ($it%)" } ?: ""
                append("• Avg Recovery: ${w.avgRecovery ?: "--"}%$rDelta   ·   Avg Strain: ${w.avgStrain21}/21\n")
                val slp = w.avgSleepMin?.let { "${it / 60}h ${it % 60}m" } ?: "--"
                append("• Avg Sleep: $slp   ·   Avg RHR: ${w.avgRhr ?: "--"} bpm\n")
                append("• Steps: ${w.totalSteps}   ·   Workouts: ${w.totalWorkouts} (${w.totalWorkoutMin} min)")
            }

            // Sleep page
            val slpTot = s.sleepTotalMin?.let { "${it / 60}h ${it % 60}m" } ?: "--"
            val needStr = "${s.sleepNeedMin / 60}h ${s.sleepNeedMin % 60}m"
            val debtStr = s.sleepDebtMin?.let { if (it >= 0) "+${it}m surplus" else "${it}m debt" } ?: "--"
            tvSleepHero.text = "$slpTot  (${s.sleepScore ?: "--"}%)"
            tvSleepMeta.text = "Need $needStr  ·  $debtStr  ·  Efficiency ${s.sleepEfficiencyPct ?: "--"}%"
            sleepStagesView.setStages(s.sleepTotalMin, s.sleepDeepMin, s.sleepRemMin, s.sleepAwakeMin)
            sleepTrendChart.setSeries(
                cachedScores.map { it.dateIso },
                cachedScores.map { it.sleepTotalMin?.toDouble() },
                s.baselineSleepMin?.minus(35.0),
                s.baselineSleepMin?.plus(35.0),
                "min",
                Color.parseColor("#60A5FA")
            )

            // Recovery page
            tvRecHero.text = "${s.recoveryScore ?: "--"}% Recovery"
            val rhrBase = s.baselineRhr?.let { "${it.toInt()} bpm" } ?: "calibrating"
            tvRecBreakdown.text = "Resting HR: $rhrTxt (30d median $rhrBase)\n" +
                "HRV: $hrvTxt (${s.hrvStatusLabel})  ·  Sleep Score: ${s.sleepScore ?: "--"}%"
            tvHrvBadge.text = s.hrvStatusLabel
            tvHrvBadge.setTextColor(
                when (s.hrvStatusLabel) {
                    "BALANCED" -> Color.parseColor("#4ADE80")
                    "LOW", "UNBALANCED" -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#9BA3B2")
                }
            )
            val hrvRange = if (s.baselineHrvLow != null && s.baselineHrvHigh != null)
                "Usual ${s.baselineHrvLow.toInt()}–${s.baselineHrvHigh.toInt()} ms" else "No native HRV records in Health Connect yet"
            tvHrvMeta.text = "Last night: $hrvTxt  ·  $hrvRange"
            hrvBandChart.setSeries(
                cachedScores.map { it.dateIso },
                cachedScores.map { it.hrvMs?.toDouble() },
                s.baselineHrvLow, s.baselineHrvHigh, "ms", Color.parseColor("#34D399")
            )
            val rhrRange = if (s.baselineRhrLow != null && s.baselineRhrHigh != null)
                "Usual ${s.baselineRhrLow.toInt()}–${s.baselineRhrHigh.toInt()} bpm" else "Calibrating baseline"
            tvRhrMeta.text = "Last night: $rhrTxt  ·  $rhrRange"
            rhrBandChart.setSeries(
                cachedScores.map { it.dateIso },
                cachedScores.map { it.rhrBpm?.toDouble() },
                s.baselineRhrLow, s.baselineRhrHigh, "bpm", Color.parseColor("#F87171")
            )

            // Strain page
            tvStrainHero.text = "${s.strainScore21} / 21"
            tvStrainMeta.text = "${s.strainTargetPct}% of daily target (${s.strainTargetLowPct}–${s.strainTargetHighPct}%)  ·  ${s.workoutsCount} workouts (${s.workoutMinutes} min)  ·  ${s.steps} steps"
            dualTrendChart.setScores(cachedScores)
            hrZonesView.setZones(s.hrZonePct)
        }

        // Journal page (always interactive for activeDate)
        val activeTags = cachedTags[activeDate] ?: emptySet()
        tvJournalDate.text = "Daily Habit Log · $activeDate (${activeTags.size} logged)"
        journalChipContainer.removeAllViews()
        for (chunk in cachedTagDefs.chunked(3)) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.bottomMargin = dp(6)
                layoutParams = lp
            }
            for (tag in chunk) {
                val isOn = activeTags.contains(tag.id)
                val chip = TextView(activity).apply {
                    text = if (isOn) "✓ ${tag.label}" else tag.label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (isOn) Color.WHITE else Color.parseColor("#9BA3B2"))
                    background = pillBg(if (isOn) Color.parseColor("#2563EB") else Color.parseColor("#161922"))
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(5)
                    }
                    setOnClickListener {
                        scope.launch {
                            val nowOn = withContext(Dispatchers.IO) { store.toggleJournalTag(activeDate, tag.id) }
                            Toast.makeText(
                                activity,
                                if (nowOn) "Logged ${tag.label} ($activeDate)" else "Removed ${tag.label}",
                                Toast.LENGTH_SHORT
                            ).show()
                            refreshFromStore()
                        }
                    }
                    if (tag.category == "Custom") {
                        setOnLongClickListener {
                            scope.launch {
                                withContext(Dispatchers.IO) { store.deleteCustomJournalTag(tag.id) }
                                Toast.makeText(activity, "Deleted custom habit \"${tag.label}\"", Toast.LENGTH_SHORT).show()
                                refreshFromStore()
                            }
                            true
                        }
                    }
                }
                row.addView(chip)
            }
            journalChipContainer.addView(row)
        }
        // Only reload EditText when selected date changes (never wipe unsaved typing)
        if (lastLoadedNoteDate != activeDate) {
            lastLoadedNoteDate = activeDate
            scope.launch {
                val note = withContext(Dispatchers.IO) { store.loadJournalNote(activeDate) }
                etJournalNote.setText(note)
            }
        }
        tvSavedNotesList.text = if (cachedRecentNotes.isEmpty()) {
            "No saved notes yet. Hold any custom habit chip to delete it."
        } else {
            "Saved Notes:\n" + cachedRecentNotes.joinToString("\n") { (d, t) -> "• $d: $t" }
        }
        corrBarsView.setCorrelations(cachedCorrs)
    }

    fun exportMergedRideAsync(
        fitFilename: String, title: String?, startMs: Long, endMs: Long,
        hrTimestampsMs: LongArray?, hrBpms: IntArray?
    ) {
        scope.launch(Dispatchers.IO) {
            HealthConnectBridge.writeMergedRideToHealthConnect(
                activity, fitFilename, title, startMs, endMs, hrTimestampsMs, hrBpms
            )
        }
    }

    private fun makeRow(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun makeGlassCard(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#111319"))
            cornerRadius = 18f * dp
            setStroke(dp(1), Color.parseColor("#242936"))
        }
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
    }

    private fun makeCardTitle(title: String): TextView = TextView(activity).apply {
        text = title
        setTextColor(Color.parseColor("#9BA3B2"))
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.03f
    }

    private fun makePillButton(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView = TextView(activity).apply {
        text = label
        setTextColor(fg)
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        background = pillBg(bg)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        setOnClickListener { onClick() }
    }

    private fun pillBg(color: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 999f * dp
    }

    private fun dp(v: Int): Int = (v * dp).toInt()
}
