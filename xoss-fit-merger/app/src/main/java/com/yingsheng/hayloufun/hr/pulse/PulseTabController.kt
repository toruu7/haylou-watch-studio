package com.yingsheng.hayloufun.hr.pulse

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.yingsheng.hayloufun.hr.A11y
import com.yingsheng.hayloufun.hr.LiquidGlass
import com.yingsheng.hayloufun.hr.PullRefreshScrollView
import com.yingsheng.hayloufun.hr.XossHomeWidgetProvider
import com.yingsheng.hayloufun.hr.watch.Watch4sBleService
import com.yingsheng.hayloufun.hr.watch.Watch4sProtocol
import com.yingsheng.hayloufun.hr.watch.Watch4sStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Unified Apple Liquid Glass Pulse Biometrics Hub inside VeloPulse v5.
 *
 * 6 Sub-pages: Home · Sleep · Recovery · Strain · Workouts · Journal
 * Features:
 *  - Plain-English Daily Executive Coach (3 human takeaways + 7-day trend verdict)
 *  - Visual Goal Progress bars (Steps, Sleep, Strain, 7-day PAI Vitality) + Est. VO2 Max
 *  - Tap-to-explain (?) Liquid Glass Metric Guide sheets on every card
 *  - Direct Watch 4S BLE Sync + Live HR (zero Haylou Fun) merged with Health Connect history
 *  - Dedicated Watch 4S Workouts log with Aerobic Training Effect (TE) & EPOC load
 *  - 100% LiquidGlass surfaces + GlassBottomSheet modals (zero stock AlertDialogs).
 */
class PulseTabController(
    private val activity: Activity,
    private val onRequestHealthConnectPermissions: () -> Unit,
    private val onOpenSheet: (title: String, subtitle: String?, populate: (LinearLayout, Runnable) -> Unit) -> Unit,
    private val onShowStatus: (String, Int) -> Unit
) : Watch4sBleService.Listener {

    private val dp = activity.resources.displayMetrics.density
    private val store = PulseStore(activity)
    private val watchStore = Watch4sStore(activity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var isSyncing = false
    private var lastAutoSyncMs = 0L

    private var activeSubPage = 0 // 0=Home, 1=Sleep, 2=Recovery, 3=Strain, 4=Workouts, 5=Journal
    private var selectedDayIdx = -1
    private var cachedScores: List<PulseDailyScore> = emptyList()
    private var cachedInsights: PulseInsightsEngine.DailyCoachInsight? = null
    private var cachedTags: Map<String, Set<String>> = emptyMap()
    private var cachedTagDefs: List<JournalTagDef> = DefaultJournalTags.ALL
    private var cachedCorrs: List<JournalCorrelation> = emptyList()
    private var cachedWeekly: WeeklyReviewStats? = null
    private var cachedRecentNotes: List<Pair<String, String>> = emptyList()
    private var cachedWorkouts: List<Watch4sStore.StoredWorkout> = emptyList()
    private var lastLoadedNoteDate: String? = null

    private lateinit var tvSubtitle: TextView
    private lateinit var tvDateNav: TextView
    private lateinit var btnPrevDay: TextView
    private lateinit var btnNextDay: TextView
    private lateinit var btnSyncWatch: TextView
    private lateinit var pulseScroll: PullRefreshScrollView
    private val subTabButtons = ArrayList<TextView>(6)
    private val subPageContainers = ArrayList<LinearLayout>(6)

    // Sub-page 0: Home (Overview + Plain-English Coach + Goals)
    private lateinit var tvBriefBadge: TextView
    private lateinit var tvBriefHeadline: TextView
    private lateinit var tvBriefBullets: TextView
    private lateinit var tvTrendBadge: TextView
    private lateinit var tvTrendDetail: TextView
    private lateinit var goalsContainer: LinearLayout
    private lateinit var tvVo2Badge: TextView

    private lateinit var ringsView: PulseRingsView
    private lateinit var tvConfidence: TextView
    private lateinit var tvEnergyAge: TextView
    private lateinit var tvLatestHr: TextView
    private lateinit var btnLiveBleHr: TextView
    private lateinit var intradayHrChart: PulseIntradayHrChartView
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
    private lateinit var tvSleepExplainLine: TextView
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
    private lateinit var tvStrainPaiVo2: TextView
    private lateinit var dualTrendChart: PulseTrendChartView
    private lateinit var hrZonesView: PulseHrZonesView

    // Sub-page 4: Workouts
    private lateinit var tvWorkoutsSummary: TextView
    private lateinit var workoutsListContainer: LinearLayout

    // Sub-page 5: Journal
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
            setPadding(dp(18), topInsetPx + dp(12), dp(18), bottomInsetPx + dp(116))
            setTopInsetPx(topInsetPx)
            setOnRefreshListener { triggerUnifiedSync(manual = true) }
        }
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        // ── Header (Matches Sync / Ride / Cloud Apple Liquid Glass Typography) ──
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(activity).apply {
            text = "Pulse"
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 34f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -0.03f
        })
        tvSubtitle = TextView(activity).apply {
            text = store.getLastSyncStatus()
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 12.5f
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(tvSubtitle)

        val btnSettings = makeFrostedPill("Tune") { showPulseSettingsSheet() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        btnSyncWatch = makeWhitePill("Sync") { triggerUnifiedSync(manual = true) }
        headerRow.addView(titleCol)
        headerRow.addView(btnSettings)
        headerRow.addView(btnSyncWatch)
        root.addView(headerRow)

        // ── Date navigation bar (< Latest · 2026-12-13 >) ──
        val dateBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        btnPrevDay = makeFrostedPill("‹") {
            if (selectedDayIdx > 0) { selectedDayIdx--; bindAllPages() }
        }
        tvDateNav = TextView(activity).apply {
            text = "Today"
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnNextDay = makeFrostedPill("›") {
            if (selectedDayIdx < cachedScores.size - 1) { selectedDayIdx++; bindAllPages() }
        }
        dateBar.addView(btnPrevDay)
        dateBar.addView(tvDateNav)
        dateBar.addView(btnNextDay)
        root.addView(dateBar)

        // ── 6-Page Liquid Glass Segmented Well (scrollable so labels never truncate) ──
        val segScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            background = LiquidGlass.well(activity, 16f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val segRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val names = arrayOf("Home", "Sleep", "Recovery", "Strain", "Workouts", "Journal")
        subTabButtons.clear()
        names.forEachIndexed { idx, lbl ->
            val btn = TextView(activity).apply {
                text = lbl
                textSize = 11.5f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(9), dp(8), dp(9), dp(8))
                setOnClickListener { switchSubPage(idx) }
            }
            LiquidGlass.attachPressPhysics(btn, false, false)
            subTabButtons.add(btn)
            segRow.addView(btn)
        }
        segScroll.addView(segRow)
        root.addView(segScroll)

        // Build all 6 sub-pages
        subPageContainers.clear()
        subPageContainers.add(buildOverviewPage())
        subPageContainers.add(buildSleepPage())
        subPageContainers.add(buildRecoveryPage())
        subPageContainers.add(buildStrainPage())
        subPageContainers.add(buildWorkoutsPage())
        subPageContainers.add(buildJournalPage())
        for (c in subPageContainers) root.addView(c)

        pulseScroll.addView(root)
        switchSubPage(0)
        Watch4sBleService.addListener(this)
        refreshFromStore()
        return pulseScroll
    }

    fun setTopInsetPx(px: Int) {
        if (::pulseScroll.isInitialized) pulseScroll.setTopInsetPx(px)
    }

    override fun onWatchStateChanged(state: Watch4sBleService.LiveState) {
        if (!::tvLatestHr.isInitialized) return
        val liveOn = state.liveHrStreaming
        val connected = state.connState == Watch4sBleService.ConnState.CONNECTED
        if (liveOn) {
            liveBleBpm = state.liveBpm
            btnLiveBleHr.text = if (connected) "Stop Live" else "Cancel Live"
            btnLiveBleHr.setTextColor(LiquidGlass.C_CORAL_START)
            if (connected && state.liveBpm != null) {
                tvLatestHr.text = "● ${state.liveBpm} bpm"
                tvLatestHr.setTextColor(LiquidGlass.C_GREEN)
            } else {
                tvLatestHr.text = "Linking…"
                tvLatestHr.setTextColor(LiquidGlass.C_AMBER)
            }
        } else {
            liveBleBpm = null
            btnLiveBleHr.text = "Live HR"
            btnLiveBleHr.setTextColor(LiquidGlass.C_SECONDARY)
            val s = selectedScore()
            if (s != null) {
                tvLatestHr.text = "${s.latestHrBpm ?: "--"} bpm (${s.minHrBpm ?: "--"}–${s.maxHrBpm ?: "--"})"
            } else {
                tvLatestHr.text = "-- bpm"
            }
            tvLatestHr.setTextColor(LiquidGlass.C_PINK)
        }
    }

    private fun showMetricGuide(guideKey: String) {
        val g = cachedInsights?.guides?.get(guideKey)
        if (g == null) {
            onShowStatus("Sync your watch first to unlock metric insights.", LiquidGlass.C_ALPINE)
            return
        }
        onOpenSheet(g.title, "Plain-English Pulse Guide") { box, _ ->
            fun addBlock(heading: String, body: String, accentColor: Int) {
                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = LiquidGlass.well(activity, 16f)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(10)
                    }
                }
                card.addView(TextView(activity).apply {
                    text = heading
                    setTextColor(accentColor)
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    letterSpacing = 0.04f
                })
                card.addView(TextView(activity).apply {
                    text = body
                    setTextColor(LiquidGlass.C_TEXT)
                    textSize = 13.5f
                    setLineSpacing(3 * dp, 1.15f)
                    setPadding(0, dp(5), 0, 0)
                })
                box.addView(card)
            }
            addBlock("WHAT IT MEANS", g.plainSummary, LiquidGlass.C_ALPINE)
            addBlock("HOW TO READ IT", g.howToRead, LiquidGlass.C_SECONDARY)
            addBlock("YOUR NUMBERS TODAY", g.yourStatus, LiquidGlass.C_GREEN)
            addBlock("WHAT TO DO NEXT", g.nextAction, LiquidGlass.C_AMBER)
        }
    }

    private fun showPulseSettingsSheet() {
        onOpenSheet("Pulse Calibration", "Personalizes Recovery, Strain, Sleep Debt & Step Goals") { box, dismiss ->
            fun label(txt: String) = TextView(activity).apply {
                text = txt
                setTextColor(LiquidGlass.C_SECONDARY)
                textSize = 12.5f
                setPadding(dp(2), dp(10), 0, dp(5))
            }
            fun numInput(initial: String) = EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(initial)
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 15f
                background = LiquidGlass.well(activity, 14f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }

            box.addView(label("Max Heart Rate (bpm) — calibrates HR Zones, Strain & VO2 Max"))
            val etMaxHr = numInput(store.getUserMaxHr().toString())
            box.addView(etMaxHr)

            box.addView(label("Daily Sleep Need (minutes — e.g. 480 = 8h, 450 = 7h30m)"))
            val etSleep = numInput(store.getSleepNeedMin().toString())
            box.addView(etSleep)

            box.addView(label("Daily Step Goal (for Pulse goal progress bar)"))
            val etSteps = numInput(watchStore.goalSteps.toString())
            box.addView(etSteps)

            val briefRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(14), dp(2), dp(10))
            }
            briefRow.addView(TextView(activity).apply {
                text = "Morning Readiness Notification"
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val swBrief = Switch(activity).apply { isChecked = store.isMorningBriefingEnabled() }
            briefRow.addView(swBrief)
            box.addView(briefRow)

            val btnRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            val btnPreview = makeFrostedPill("Test Briefing") {
                val latest = cachedScores.lastOrNull()
                if (latest == null) {
                    onShowStatus("Sync Watch 4S first to preview briefing.", LiquidGlass.C_AMBER)
                } else {
                    val sent = PulseNotificationHelper.maybePostMorningBriefing(activity, store, latest, forcePreview = true)
                    onShowStatus(
                        if (sent) "Sent Morning Readiness notification" else "Allow notifications in Android Settings",
                        if (sent) LiquidGlass.C_GREEN else LiquidGlass.C_AMBER
                    )
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            }
            val btnHc = makeFrostedPill("Health Connect") {
                dismiss.run()
                onRequestHealthConnectPermissions()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            btnRow.addView(btnPreview)
            btnRow.addView(btnHc)
            box.addView(btnRow)

            val btnSave = makeWhitePill("Save Calibration") {
                etMaxHr.text?.toString()?.toIntOrNull()?.let { store.setUserMaxHr(it) }
                etSleep.text?.toString()?.toIntOrNull()?.let { store.setSleepNeedMin(it) }
                etSteps.text?.toString()?.toIntOrNull()?.let { g ->
                    watchStore.goalSteps = g
                }
                store.setMorningBriefingEnabled(swBrief.isChecked)
                dismiss.run()
                onShowStatus("Saved Max HR ${store.getUserMaxHr()} · Sleep ${store.getSleepNeedMin()}m · Steps ${watchStore.goalSteps}", LiquidGlass.C_GREEN)
                refreshFromStore()
            }.apply {
                setPadding(dp(18), dp(13), dp(18), dp(13))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12)
                }
            }
            box.addView(btnSave)
        }
    }

    fun onDestroy() {
        Watch4sBleService.removeListener(this)
        if (Watch4sBleService.currentState.liveHrStreaming) {
            Watch4sBleService.stopLiveHr(activity)
        }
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
            btn.setTextColor(if (active) Color.WHITE else LiquidGlass.C_TERTIARY)
            btn.isSelected = active
            btn.background = if (active) LiquidGlass.activeChip(activity, 12f) else null
        }
        subPageContainers.forEachIndexed { i, cont ->
            cont.visibility = if (i == idx) View.VISIBLE else View.GONE
        }
    }

    // ── Page 0: Home (Plain-English Coach + Goals + Rings + HR + Health + Energy) ──
    private fun buildOverviewPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        // 1. Plain-English Daily Executive Coach Card
        val briefCard = makeGlassCard()
        val bHead = makeRow()
        bHead.addView(makeCardTitle("Today's Plain-English Brief").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvBriefBadge = TextView(activity).apply {
            text = "CALIBRATING"
            setTextColor(LiquidGlass.C_ALPINE)
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = LiquidGlass.frostedPill(activity, 12f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        bHead.addView(tvBriefBadge)
        briefCard.addView(bHead)

        tvBriefHeadline = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 16.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = -0.015f
            setLineSpacing(2 * dp, 1.12f)
            setPadding(0, dp(8), 0, dp(6))
        }
        tvBriefBullets = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 13f
            setLineSpacing(4 * dp, 1.18f)
        }
        briefCard.addView(tvBriefHeadline)
        briefCard.addView(tvBriefBullets)

        // 7-day Progress Trend strip inside Brief card
        val trendWell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = LiquidGlass.well(activity, 14f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        val tRow = makeRow()
        tRow.addView(TextView(activity).apply {
            text = "7-DAY PROGRESS"
            setTextColor(LiquidGlass.C_TERTIARY)
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.05f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvTrendBadge = TextView(activity).apply {
            text = "Calibrating"
            setTextColor(LiquidGlass.C_GREEN)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        tRow.addView(tvTrendBadge)
        tvTrendDetail = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
            setLineSpacing(2 * dp, 1.12f)
        }
        trendWell.addView(tRow)
        trendWell.addView(tvTrendDetail)
        briefCard.addView(trendWell)
        col.addView(briefCard)

        // 2. Daily & Weekly Goals Progress Card (Steps, Sleep, Strain, PAI + VO2 Max)
        val goalsCard = makeGlassCard()
        val gHead = makeRow()
        gHead.addView(makeCardTitle("Your Progress & Goals").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvVo2Badge = TextView(activity).apply {
            text = "VO2 --"
            setTextColor(LiquidGlass.C_ALPINE)
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, 0, dp(8), 0)
        }
        gHead.addView(tvVo2Badge)
        gHead.addView(makeExplainPill("strain"))
        goalsCard.addView(gHead)
        goalsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        goalsCard.addView(goalsContainer)
        col.addView(goalsCard)

        // 3. 3 Readiness Rings + Energy Bank + Pulse Age
        val ringsCard = makeGlassCard()
        val rHead = makeRow()
        rHead.addView(makeCardTitle("Readiness Rings").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvConfidence = TextView(activity).apply {
            text = "Calibrating"
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 11f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = LiquidGlass.well(activity, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        rHead.addView(tvConfidence)
        rHead.addView(makeExplainPill("overview"))
        ringsCard.addView(rHead)
        ringsView = PulseRingsView(activity).apply {
            onRingTapped = { ringIdx -> switchSubPage(ringIdx + 1) } // 0->Sleep, 1->Recovery, 2->Strain
        }
        ringsCard.addView(ringsView)
        tvEnergyAge = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        ringsCard.addView(tvEnergyAge)
        col.addView(ringsCard)

        // 4. 24h Heart Rate Curve + Shared Watch 4S Live BLE HR
        val hrCard = makeGlassCard()
        val hrHead = makeRow()
        hrHead.addView(makeCardTitle("24h Heart Rate").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvLatestHr = TextView(activity).apply {
            setTextColor(LiquidGlass.C_PINK)
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, 0, dp(8), 0)
        }
        btnLiveBleHr = makeFrostedPill("Live HR") {
            if (Watch4sBleService.currentState.liveHrStreaming) {
                Watch4sBleService.stopLiveHr(activity)
                liveBleBpm = null
                onShowStatus("Live HR stopped · BLE released", LiquidGlass.C_GREEN)
            } else {
                Watch4sBleService.startLiveHr(activity)
                onShowStatus("Starting Live HR from Watch 4S...", LiquidGlass.C_ALPINE)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        hrHead.addView(tvLatestHr)
        hrHead.addView(btnLiveBleHr)
        hrHead.addView(makeExplainPill("hr"))
        hrCard.addView(hrHead)
        intradayHrChart = PulseIntradayHrChartView(activity)
        hrCard.addView(intradayHrChart)
        col.addView(hrCard)

        // 5. Daily Strain Coach
        val coachCard = makeGlassCard()
        val cHead = makeRow()
        cHead.addView(makeCardTitle("Daily Strain Sweet Spot").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        cHead.addView(makeExplainPill("strain"))
        coachCard.addView(cHead)
        tvCoachHeadline = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(4))
        }
        strainTargetBar = PulseStrainTargetBarView(activity)
        tvCoachBody = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
            setPadding(0, dp(4), 0, 0)
        }
        coachCard.addView(tvCoachHeadline)
        coachCard.addView(strainTargetBar)
        coachCard.addView(tvCoachBody)
        col.addView(coachCard)

        // 6. Health Monitor
        val healthCard = makeGlassCard()
        val hHead = makeRow()
        hHead.addView(makeCardTitle("Health Monitor").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvHealthStatus = TextView(activity).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, 0, dp(6), 0)
        }
        hHead.addView(tvHealthStatus)
        hHead.addView(makeExplainPill("recovery"))
        healthCard.addView(hHead)
        tvVitalsRow = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 13f
            setPadding(0, dp(8), 0, dp(4))
        }
        tvAlertsList = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
        }
        healthCard.addView(tvVitalsRow)
        healthCard.addView(tvAlertsList)
        col.addView(healthCard)

        // 7. Intraday Energy Bank
        val energyCard = makeGlassCard()
        val eHead = makeRow()
        eHead.addView(makeCardTitle("Intraday Energy Bank").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        eHead.addView(makeExplainPill("energy"))
        energyCard.addView(eHead)
        energyCurveView = PulseEnergyCurveView(activity)
        energyCard.addView(energyCurveView)
        col.addView(energyCard)

        // 8. Week in Review
        val weekCard = makeGlassCard()
        weekCard.addView(makeCardTitle("Your Week in Review"))
        tvWeeklyReview = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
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
        val sHead = makeRow()
        sHead.addView(makeCardTitle("Sleep Performance").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        sHead.addView(makeExplainPill("sleep"))
        hero.addView(sHead)
        tvSleepHero = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 28f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        tvSleepMeta = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
        }
        tvSleepExplainLine = TextView(activity).apply {
            setTextColor(LiquidGlass.C_ALPINE)
            textSize = 12.5f
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(2 * dp, 1.15f)
        }
        hero.addView(tvSleepHero)
        hero.addView(tvSleepMeta)
        hero.addView(tvSleepExplainLine)
        col.addView(hero)

        val stageCard = makeGlassCard()
        stageCard.addView(makeCardTitle("Sleep Stage Breakdown"))
        sleepStagesView = PulseSleepStagesView(activity)
        stageCard.addView(sleepStagesView)
        col.addView(stageCard)

        val trendCard = makeGlassCard()
        trendCard.addView(makeCardTitle("14-Night Sleep Duration (Shaded = Your Normal Range)"))
        sleepTrendChart = PulseBandChartView(activity)
        trendCard.addView(sleepTrendChart)
        col.addView(trendCard)

        return col
    }

    // ── Page 2: Recovery & HRV / RHR Baselines ───────────────────────────────
    private fun buildRecoveryPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val hero = makeGlassCard()
        val rHead = makeRow()
        rHead.addView(makeCardTitle("Recovery Breakdown").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        rHead.addView(makeExplainPill("recovery"))
        hero.addView(rHead)
        tvRecHero = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 28f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        tvRecBreakdown = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
            setLineSpacing(3 * dp, 1.12f)
        }
        hero.addView(tvRecHero)
        hero.addView(tvRecBreakdown)
        col.addView(hero)

        val hrvCard = makeGlassCard()
        val hh = makeRow()
        hh.addView(makeCardTitle("HRV Status · 14-Day Personal Range").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvHrvBadge = TextView(activity).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        hh.addView(tvHrvBadge)
        hrvCard.addView(hh)
        tvHrvMeta = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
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
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12f
            setPadding(0, dp(4), 0, dp(4))
        }
        rhrBandChart = PulseBandChartView(activity)
        rhrCard.addView(tvRhrMeta)
        rhrCard.addView(rhrBandChart)
        col.addView(rhrCard)

        return col
    }

    // ── Page 3: Strain, PAI & HR Zones ───────────────────────────────────────
    private fun buildStrainPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val hero = makeGlassCard()
        val stHead = makeRow()
        stHead.addView(makeCardTitle("Cardiovascular Strain").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        stHead.addView(makeExplainPill("strain"))
        hero.addView(stHead)
        tvStrainHero = TextView(activity).apply {
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 28f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        tvStrainMeta = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
        }
        tvStrainPaiVo2 = TextView(activity).apply {
            setTextColor(LiquidGlass.C_ALPINE)
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        hero.addView(tvStrainHero)
        hero.addView(tvStrainMeta)
        hero.addView(tvStrainPaiVo2)
        col.addView(hero)

        val trendCard = makeGlassCard()
        val th = makeRow()
        th.addView(makeCardTitle("14-Day Recovery vs. Strain").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        th.addView(TextView(activity).apply {
            text = "● Recovery   ● Strain"
            setTextColor(LiquidGlass.C_TERTIARY)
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

    // ── Page 4: Workouts (Health Connect · Aerobic TE + EPOC) ──
    private fun buildWorkoutsPage(): LinearLayout {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val topCard = makeGlassCard()
        topCard.addView(makeCardTitle("Workouts · Aerobic TE & EPOC"))
        tvWorkoutsSummary = TextView(activity).apply {
            text = "Syncs workouts from Health Connect (Haylou Fun & merged XOSS rides) with Aerobic Training Effect and EPOC load."
            setTextColor(LiquidGlass.C_SECONDARY)
            textSize = 12.5f
            setLineSpacing(2 * dp, 1.15f)
            setPadding(0, dp(6), 0, dp(10))
        }
        topCard.addView(tvWorkoutsSummary)
        val btnPullWorkouts = makeWhitePill("Sync Workouts from Health Connect") {
            triggerUnifiedSync(manual = true)
        }.apply {
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        topCard.addView(btnPullWorkouts)
        col.addView(topCard)

        workoutsListContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(workoutsListContainer)
        return col
    }

    // ── Page 5: Journal & Recovery Correlations ──────────────────────────────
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

        val customRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        etCustomTag = EditText(activity).apply {
            hint = "Add custom habit (e.g. Creatine, Sauna)..."
            setHintTextColor(LiquidGlass.C_TERTIARY)
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 13f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            background = LiquidGlass.well(activity, 12f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        }
        btnAddCustomTag = makeFrostedPill("+ Add") {
            val raw = etCustomTag.text?.toString()?.trim() ?: ""
            if (raw.isEmpty()) {
                Toast.makeText(activity, "Type a habit name first", Toast.LENGTH_SHORT).show()
                return@makeFrostedPill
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
                    onShowStatus("Added & logged \"${created.label}\"", LiquidGlass.C_GREEN)
                    refreshFromStore()
                }
            }
        }
        customRow.addView(etCustomTag)
        customRow.addView(btnAddCustomTag)
        logCard.addView(customRow)

        val noteRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        etJournalNote = EditText(activity).apply {
            hint = "Add note for this day (e.g. leg soreness, travel)..."
            setHintTextColor(LiquidGlass.C_TERTIARY)
            setTextColor(LiquidGlass.C_TEXT)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = LiquidGlass.well(activity, 12f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        }
        btnSaveNote = makeWhitePill("Save") {
            val d = selectedScore()?.dateIso ?: LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            val txt = etJournalNote.text?.toString()?.trim() ?: ""
            scope.launch {
                withContext(Dispatchers.IO) { store.saveJournalNote(d, txt) }
                lastLoadedNoteDate = d
                onShowStatus(if (txt.isEmpty()) "Cleared note for $d" else "Saved note for $d", LiquidGlass.C_GREEN)
                refreshFromStore()
            }
        }
        noteRow.addView(etJournalNote)
        noteRow.addView(btnSaveNote)
        logCard.addView(noteRow)

        tvSavedNotesList = TextView(activity).apply {
            setTextColor(LiquidGlass.C_SECONDARY)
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

    // ── Unified Watch 4S + Health Connect Sync ───────────────────────────────
    fun onResumeSync() {
        refreshFromStore()
        if (isSyncing) return
        val now = System.currentTimeMillis()
        if (now - lastAutoSyncMs < 30_000L && cachedScores.isNotEmpty()) return
        scope.launch {
            val hasPerm = withContext(Dispatchers.IO) { HealthConnectBridge.hasCoreReadPermissions(activity) }
            if (hasPerm) {
                lastAutoSyncMs = System.currentTimeMillis()
                val days = if (store.isInitialBackfillDone()) 7 else 180
                runHealthConnectSync(days)
            }
        }
    }

    fun onHealthConnectPermissionsResult() {
        lastAutoSyncMs = System.currentTimeMillis()
        runHealthConnectSync(180)
    }

    private fun triggerUnifiedSync(manual: Boolean = false) {
        // Sync strictly from Android Health Connect (populated by Haylou Fun & XOSS rides)
        // so VeloPulse never fights Haylou Fun for the Watch 4S BLE link.
        scope.launch {
            val hasPerm = withContext(Dispatchers.IO) { HealthConnectBridge.hasCoreReadPermissions(activity) }
            if (hasPerm) {
                val days = if (!store.isInitialBackfillDone()) 180 else if (manual) 30 else 7
                runHealthConnectSync(days)
            } else {
                onRequestHealthConnectPermissions()
            }
        }
    }

    private fun runHealthConnectSync(daysBack: Int) {
        if (isSyncing) return
        isSyncing = true
        btnSyncWatch.isEnabled = false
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
                btnSyncWatch.isEnabled = true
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
                val workouts = watchStore.getWorkouts()
                val stepGoal = watchStore.goalSteps
                arrayOf(inputs, tagsMap, tagDefs, recentNotes, maxHr, sleepNeed, workouts, stepGoal)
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
            @Suppress("UNCHECKED_CAST")
            val workouts = loaded[6] as List<Watch4sStore.StoredWorkout>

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
            cachedWorkouts = workouts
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

    private fun toneColor(tone: PulseInsightsEngine.VerdictTone): Int = when (tone) {
        PulseInsightsEngine.VerdictTone.POSITIVE -> LiquidGlass.C_GREEN
        PulseInsightsEngine.VerdictTone.STEADY -> LiquidGlass.C_ALPINE
        PulseInsightsEngine.VerdictTone.CAUTION -> LiquidGlass.C_AMBER
    }

    private fun bindAllPages() {
        val s = selectedScore()
        val todayIso = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val activeDate = s?.dateIso ?: todayIso

        btnPrevDay.alpha = if (selectedDayIdx > 0) 1f else 0.32f
        btnNextDay.alpha = if (selectedDayIdx in 0 until cachedScores.size - 1) 1f else 0.32f
        tvDateNav.text = if (s == null) "No Synced Days"
        else if (selectedDayIdx == cachedScores.size - 1) "Latest · ${s.dateIso}"
        else s.dateIso

        if (s == null) {
            cachedInsights = null
            tvBriefBadge.text = "HEALTH CONNECT"
            tvBriefBadge.setTextColor(LiquidGlass.C_ALPINE)
            tvBriefHeadline.text = "Tap Sync above to pull your biometrics from Health Connect."
            tvBriefBullets.text = "• Sleep, Heart Rate, Steps, SpO2 & Workouts read directly from Health Connect (synced by Haylou Fun) with zero battery drain.\n• Every score comes with plain-English coaching and personal 30-day baselines."
            tvTrendBadge.text = "Waiting for data"
            tvTrendBadge.setTextColor(LiquidGlass.C_TERTIARY)
            tvTrendDetail.text = "Sync at least 3 days to unlock weekly progress trends."
            tvVo2Badge.text = "VO2 --"
            goalsContainer.removeAllViews()
            ringsView.setMetrics(null, null, 0, 0.0)
            tvConfidence.text = "No Data"
            tvEnergyAge.text = "Sync Watch 4S to unlock Energy Bank & Pulse Age"
            tvLatestHr.text = "-- bpm"
            intradayHrChart.setData(List(24) { null }, null)
            tvCoachHeadline.text = "Waiting for today's telemetry"
            tvCoachBody.text = "Your daily Strain zone automatically adapts to your morning Recovery score."
            strainTargetBar.setTarget(0, 60, 90)
            tvHealthStatus.text = "IDLE"
            tvHealthStatus.setTextColor(LiquidGlass.C_TERTIARY)
            tvVitalsRow.text = "RHR --  ·  HRV --  ·  SpO2 --  ·  Stress --"
            tvAlertsList.text = "100% local on-device scoring."
            energyCurveView.setCurve(emptyList())
            tvWeeklyReview.text = "Sync at least 1 day to see your weekly summary."
        } else {
            val histUpToSelected = cachedScores.subList(0, (selectedDayIdx + 1).coerceIn(1, cachedScores.size))
            val ins = PulseInsightsEngine.buildInsights(
                score = s,
                historyOrdered = histUpToSelected,
                stepGoal = watchStore.goalSteps,
                userMaxHr = store.getUserMaxHr()
            )
            cachedInsights = ins

            // 1. Plain-English Daily Executive Coach + 7-Day Trend
            tvBriefBadge.text = ins.badgeText
            tvBriefBadge.setTextColor(toneColor(ins.badgeTone))
            tvBriefHeadline.text = ins.headline
            tvBriefBullets.text = ins.bullets.joinToString("\n\n") { "• $it" }
            tvTrendBadge.text = ins.trendVerdict.label
            tvTrendBadge.setTextColor(toneColor(ins.trendVerdict.tone))
            tvTrendDetail.text = ins.trendVerdict.detail

            // 2. Goal Progress Bars + VO2 Max
            tvVo2Badge.text = ins.vo2MaxEst?.let { "VO2 ~$it" } ?: "VO2 --"
            renderGoalBars(ins.goals)

            // 3. Rings & Energy
            ringsView.setMetrics(s.sleepScore, s.recoveryScore, s.strainTargetPct, s.strainScore21)
            tvConfidence.text = when (s.confidence) {
                ScoreConfidence.FULL -> "Full · ${s.baselineDaysUsed}d"
                ScoreConfidence.ESTIMATED_HRV -> "Est. HRV · ${s.baselineDaysUsed}d"
                ScoreConfidence.PARTIAL -> "Partial · ${s.baselineDaysUsed}d"
                ScoreConfidence.CALIBRATING -> "Calibrating (${s.baselineDaysUsed}/3d)"
            }
            val ageStr = s.pulseAgeDeltaYrs?.let { String.format("%+.1fy", it) } ?: "--"
            tvEnergyAge.text = "Energy Bank ${s.energyBank}%  ·  Pulse Age $ageStr  ·  PAI ${ins.pai7d}"

            if (liveBleBpm != null) {
                tvLatestHr.text = "● $liveBleBpm bpm"
                tvLatestHr.setTextColor(LiquidGlass.C_GREEN)
            } else {
                tvLatestHr.text = "${s.latestHrBpm ?: "--"} bpm (${s.minHrBpm ?: "--"}–${s.maxHrBpm ?: "--"})"
                tvLatestHr.setTextColor(LiquidGlass.C_PINK)
            }
            intradayHrChart.setData(s.hourlyHrAvg, s.rhrBpm)

            strainTargetBar.setTarget(s.strainTargetPct, s.strainTargetLowPct, s.strainTargetHighPct)
            if (s.moderateMinRemaining > 0) {
                tvCoachHeadline.text = "Room for more effort (${s.strainTargetPct}% of sweet spot)"
                tvCoachBody.text = "Today's target is ${s.strainTargetLowPct}–${s.strainTargetHighPct}%. About ${s.moderateMinRemaining} min of brisk riding or walking puts you right inside."
            } else {
                tvCoachHeadline.text = "Daily Strain sweet spot reached (${s.strainTargetPct}%)"
                tvCoachBody.text = "Strain ${s.strainScore21} / 21 is inside or above your ${s.strainTargetLowPct}–${s.strainTargetHighPct}% optimal band."
            }

            val rhrTxt = s.rhrBpm?.let { "$it bpm" } ?: "--"
            val hrvTxt = s.hrvMs?.let { "$it ms" + if (s.hrvIsEstimated) " (est)" else "" } ?: "--"
            val spo2Txt = s.spo2Pct?.let { "$it%" } ?: "--"
            val stressTxt = s.stressScore?.let { "$it (${s.stressLabel})" } ?: "--"
            tvVitalsRow.text = "RHR $rhrTxt  ·  HRV $hrvTxt  ·  SpO2 $spo2Txt  ·  Stress $stressTxt"

            if (s.healthAlerts.isEmpty()) {
                tvHealthStatus.text = "WITHIN RANGE"
                tvHealthStatus.setTextColor(LiquidGlass.C_GREEN)
                tvAlertsList.text = "All measured vitals sit inside your personal 30-night normal band."
            } else {
                tvHealthStatus.text = "${s.healthAlerts.size} OUT OF RANGE"
                tvHealthStatus.setTextColor(LiquidGlass.C_RED)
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
                val slp = w.avgSleepMin?.let { PulseInsightsEngine.formatHoursMin(it) } ?: "--"
                append("• Avg Sleep: $slp   ·   Avg RHR: ${w.avgRhr ?: "--"} bpm   ·   7d PAI: ${ins.pai7d}\n")
                append("• Steps: ${PulseInsightsEngine.fmtInt(w.totalSteps)}   ·   Workouts: ${w.totalWorkouts} (${w.totalWorkoutMin} min)")
            }

            // Sleep page
            val slpTot = s.sleepTotalMin?.let { PulseInsightsEngine.formatHoursMin(it) } ?: "--"
            val needStr = PulseInsightsEngine.formatHoursMin(s.sleepNeedMin)
            val debtStr = s.sleepDebtMin?.let { if (it >= 0) "+${it}m surplus" else "${it}m debt" } ?: "--"
            tvSleepHero.text = "$slpTot  (${s.sleepScore ?: "--"}%)"
            tvSleepMeta.text = "Need $needStr  ·  $debtStr  ·  Efficiency ${s.sleepEfficiencyPct ?: "--"}%"
            tvSleepExplainLine.text = ins.bullets.getOrNull(1) ?: ""
            sleepStagesView.setStages(s.sleepTotalMin, s.sleepDeepMin, s.sleepRemMin, s.sleepAwakeMin)
            sleepTrendChart.setSeries(
                cachedScores.map { it.dateIso },
                cachedScores.map { it.sleepTotalMin?.toDouble() },
                s.baselineSleepMin?.minus(35.0),
                s.baselineSleepMin?.plus(35.0),
                "min",
                LiquidGlass.C_ALPINE
            )

            // Recovery page
            tvRecHero.text = "${s.recoveryScore ?: "--"}% Recovery"
            val rhrBase = s.baselineRhr?.let { "${it.toInt()} bpm" } ?: "calibrating"
            tvRecBreakdown.text = "${ins.bullets.firstOrNull() ?: ""}\n" +
                "RHR: $rhrTxt (30d median $rhrBase)  ·  HRV: $hrvTxt  ·  Sleep: ${s.sleepScore ?: "--"}%"
            tvHrvBadge.text = s.hrvStatusLabel
            tvHrvBadge.setTextColor(
                when {
                    s.hrvStatusLabel.contains("BALANCED") -> LiquidGlass.C_GREEN
                    s.hrvStatusLabel.contains("LOW") || s.hrvStatusLabel.contains("UNBALANCED") -> LiquidGlass.C_AMBER
                    else -> LiquidGlass.C_TERTIARY
                }
            )
            val hrvRange = if (s.baselineHrvLow != null && s.baselineHrvHigh != null)
                "Usual ${s.baselineHrvLow.toInt()}–${s.baselineHrvHigh.toInt()} ms" else "Calibrating personal HRV band"
            tvHrvMeta.text = "Last night: $hrvTxt  ·  $hrvRange"
            hrvBandChart.setSeries(
                cachedScores.map { it.dateIso },
                cachedScores.map { it.hrvMs?.toDouble() },
                s.baselineHrvLow, s.baselineHrvHigh, "ms", LiquidGlass.C_GREEN
            )
            val rhrRange = if (s.baselineRhrLow != null && s.baselineRhrHigh != null)
                "Usual ${s.baselineRhrLow.toInt()}–${s.baselineRhrHigh.toInt()} bpm" else "Calibrating baseline"
            tvRhrMeta.text = "Last night: $rhrTxt  ·  $rhrRange"
            rhrBandChart.setSeries(
                cachedScores.map { it.dateIso },
                cachedScores.map { it.rhrBpm?.toDouble() },
                s.baselineRhrLow, s.baselineRhrHigh, "bpm", LiquidGlass.C_PINK
            )

            // Strain page
            tvStrainHero.text = "${s.strainScore21} / 21"
            tvStrainMeta.text = "${s.strainTargetPct}% of daily target (${s.strainTargetLowPct}–${s.strainTargetHighPct}%)  ·  ${s.workoutsCount} workouts (${s.workoutMinutes}m)  ·  ${PulseInsightsEngine.fmtInt(s.steps)} steps"
            tvStrainPaiVo2.text = "7-Day PAI Vitality: ${ins.pai7d} / 100   ·   Est. VO2 Max: ${ins.vo2MaxEst ?: "--"} (${ins.vo2Label})"
            dualTrendChart.setScores(cachedScores)
            hrZonesView.setZones(s.hrZonePct)
        }

        // Workouts page
        renderWorkoutsList()

        // Journal page
        val activeTags = cachedTags[activeDate] ?: emptySet()
        tvJournalDate.text = "Daily Habit Log · $activeDate (${activeTags.size} logged)"
        journalChipContainer.removeAllViews()
        for (chunk in cachedTagDefs.chunked(3)) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            }
            for (tag in chunk) {
                val isOn = activeTags.contains(tag.id)
                val chip = TextView(activity).apply {
                    text = if (isOn) "✓ ${tag.label}" else tag.label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (isOn) Color.WHITE else LiquidGlass.C_SECONDARY)
                    contentDescription = tag.label
                    isSelected = isOn
                    background = if (isOn) LiquidGlass.activeChip(activity, 14f) else LiquidGlass.well(activity, 14f)
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) }
                    setOnClickListener {
                        scope.launch {
                            val nowOn = withContext(Dispatchers.IO) { store.toggleJournalTag(activeDate, tag.id) }
                            onShowStatus(if (nowOn) "Logged ${tag.label} ($activeDate)" else "Removed ${tag.label}", LiquidGlass.C_ALPINE)
                            refreshFromStore()
                        }
                    }
                    if (tag.category == "Custom") {
                        setOnLongClickListener {
                            scope.launch {
                                withContext(Dispatchers.IO) { store.deleteCustomJournalTag(tag.id) }
                                onShowStatus("Deleted custom habit \"${tag.label}\"", LiquidGlass.C_AMBER)
                                refreshFromStore()
                            }
                            true
                        }
                    }
                }
                LiquidGlass.attachPressPhysics(chip, false, false)
                row.addView(chip)
            }
            journalChipContainer.addView(row)
        }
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

    private fun renderGoalBars(goals: List<PulseInsightsEngine.GoalProgress>) {
        goalsContainer.removeAllViews()
        for (g in goals) {
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val top = makeRow()
            top.addView(TextView(activity).apply {
                text = g.title
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(TextView(activity).apply {
                text = "${g.currentText}  ·  ${g.targetText}"
                setTextColor(LiquidGlass.C_SECONDARY)
                textSize = 12f
                fontFeatureSettings = "tnum"
            })
            item.addView(top)

            // Progress bar track + fill
            val track = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                background = LiquidGlass.well(activity, 5f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
                    topMargin = dp(5)
                    bottomMargin = dp(4)
                }
            }
            val fillFrac = (g.pct.coerceIn(0, 100)) / 100f
            val fillView = View(activity).apply {
                background = GradientDrawable().apply {
                    setColor(toneColor(g.tone))
                    cornerRadius = 5f * dp
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, fillFrac.coerceAtLeast(0.02f))
            }
            val remView = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (1f - fillFrac).coerceAtLeast(0f))
            }
            track.addView(fillView)
            track.addView(remView)
            item.addView(track)

            val sub = makeRow()
            sub.addView(TextView(activity).apply {
                text = g.statusText
                setTextColor(toneColor(g.tone))
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            sub.addView(TextView(activity).apply {
                text = "${g.pct}%"
                setTextColor(LiquidGlass.C_TERTIARY)
                textSize = 11f
                fontFeatureSettings = "tnum"
            })
            item.addView(sub)
            goalsContainer.addView(item)
        }
    }

    private fun renderWorkoutsList() {
        workoutsListContainer.removeAllViews()
        if (cachedWorkouts.isEmpty()) {
            val emptyCard = makeGlassCard()
            emptyCard.addView(TextView(activity).apply {
                text = "No workouts synced yet"
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            emptyCard.addView(TextView(activity).apply {
                text = "Tap Sync Workouts above to load recent exercises from Health Connect with Aerobic TE & EPOC scores."
                setTextColor(LiquidGlass.C_SECONDARY)
                textSize = 12.5f
                setPadding(0, dp(4), 0, 0)
            })
            workoutsListContainer.addView(emptyCard)
            return
        }
        val fmt = SimpleDateFormat("EEE, MMM d · HH:mm", Locale.getDefault())
        for (w in cachedWorkouts) {
            val card = makeGlassCard()
            val head = makeRow()
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleCol.addView(TextView(activity).apply {
                text = Watch4sProtocol.sportName(w.sportType)
                setTextColor(LiquidGlass.C_TEXT)
                textSize = 16f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            titleCol.addView(TextView(activity).apply {
                text = fmt.format(Date(w.startEpochMs))
                setTextColor(LiquidGlass.C_TERTIARY)
                textSize = 11.5f
            })
            head.addView(titleCol)

            val teColor = when {
                w.aeroTe >= 4.0 -> LiquidGlass.C_CORAL_START
                w.aeroTe >= 3.0 -> LiquidGlass.C_GREEN
                else -> LiquidGlass.C_ALPINE
            }
            head.addView(TextView(activity).apply {
                text = String.format(Locale.US, "TE %.1f · EPOC %d", w.aeroTe, w.epocLoad)
                setTextColor(teColor)
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = LiquidGlass.well(activity, 12f)
                setPadding(dp(10), dp(5), dp(10), dp(5))
            })
            card.addView(head)

            val durMin = (w.durationSec / 60).coerceAtLeast(1)
            val distKm = w.distanceMeters / 1000.0
            val hrPart = if (w.avgHr > 0) "Avg ${w.avgHr} / Peak ${w.maxHr} bpm" else "HR not recorded"
            card.addView(TextView(activity).apply {
                text = String.format(Locale.US, "%d min  ·  %.2f km  ·  %d kcal  ·  %s", durMin, distKm, w.caloriesKcal, hrPart)
                setTextColor(LiquidGlass.C_SECONDARY)
                textSize = 12.5f
                setPadding(0, dp(8), 0, 0)
            })
            if (w.sportType in setOf(2, 18, 22, 23)) {
                card.addView(TextView(activity).apply {
                    text = "✓ HR automatically available in Ride tab for XOSS FIT merge"
                    setTextColor(LiquidGlass.C_GREEN)
                    textSize = 11.5f
                    setPadding(0, dp(4), 0, 0)
                })
            }
            workoutsListContainer.addView(card)
        }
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
        background = LiquidGlass.card(activity, 24f)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
    }

    private fun makeCardTitle(title: String): TextView = TextView(activity).apply {
        text = title
        setTextColor(LiquidGlass.C_TERTIARY)
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.03f
        A11y.heading(this)
    }

    private fun makeExplainPill(guideKey: String): TextView = TextView(activity).apply {
        text = "?"
        contentDescription = "What does this mean?"
        setTextColor(LiquidGlass.C_ALPINE)
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        background = LiquidGlass.frostedPill(activity, 12f)
        setPadding(dp(9), dp(3), dp(9), dp(3))
        setOnClickListener { showMetricGuide(guideKey) }
        LiquidGlass.attachPressPhysics(this, false, false)
    }

    private fun makeFrostedPill(label: String, onClick: () -> Unit): TextView = TextView(activity).apply {
        text = label
        setTextColor(LiquidGlass.C_TEXT)
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        background = LiquidGlass.frostedPill(activity, 16f)
        setPadding(dp(13), dp(8), dp(13), dp(8))
        setOnClickListener { onClick() }
        LiquidGlass.attachPressPhysics(this, false, false)
    }

    private fun makeWhitePill(label: String, onClick: () -> Unit): TextView = TextView(activity).apply {
        text = label
        setTextColor(Color.parseColor("#080A0F"))
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        background = LiquidGlass.whitePill(activity, 16f)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
        LiquidGlass.attachPressPhysics(this, false, false)
    }

    private fun dp(v: Int): Int = (v * dp).toInt()
}
