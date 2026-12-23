package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * XOSS FIT Merger v3.3 — Apple Liquid Glass + Luma Obsidian 3-Tab Companion App:
 *   - Parallax GPU-blurred AmbientBackdropView behind translucent frosted Liquid Glass cards
 *   - 120Hz Choreographer spring-driven FluidTabPager (Sync · Ride · Cloud) + Liquid Glass capsule bar
 *   - Frosted swipe-to-dismiss GlassBottomSheets replacing all stock AlertDialogs & Spinners
 *   - Interactive chart scrubbing, offline HR/Speed GPS route map, PNG Share Cards,
 *     Auto-Align HR offset, XOSS BLE battery & live transfer progress, Pull-to-Refresh,
 *     Recent Rides archive, Weekly/Monthly totals + live Intervals.icu CTL/ATL/TSB,
 *     Home Privacy Crop, and Smart Ride Titles.
 */
public final class MainActivity extends Activity {

    private static final int REQ_PICK_FIT = 1001;
    private static final int REQ_IMPORT_HR_BACKUP = 1002;
    private static final int REQ_BLE_PERMS = 1003;
    private static final int REQ_PICK_AGPS = 1004;
    private static final int REQ_PICK_STITCH_FIT = 1005;
    private static final int REQ_HEALTH_CONNECT = 1006;
    private static final int REQ_PICK_DIAL_PHOTO = 1007;
    private static final int REQ_PICK_DIAL_BIN = 1008;
    private static final int REQ_PICK_DIAL_FONT = 1009;
    private static final int REQ_PICK_DIAL_GIF = 1010;
    private static final String APP_PREFS = "xoss_merger_prefs";
    private static final String K_AUTO_UPLOAD = "auto_upload_on_share";

    public static final String EXTRA_OPEN_TAB = "open_tab";

    // Unified 3 Primary Tabs: Pulse | Ride (Sync · Inspect · Cloud) | Studio
    private static final int TAB_PULSE = 0;
    private static final int TAB_RIDE = 1;
    private static final int TAB_STUDIO = 2;

    // 3 Sub-views inside Tab 1 (Ride Hub)
    private static final int SUB_SYNC = 0;
    private static final int SUB_INSPECT = 1;
    private static final int SUB_CLOUD = 2;

    private static boolean passiveScanArmedOnce = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat fmtDateTime = new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());
    private final SimpleDateFormat fmtFileDate = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US);
    private final DecelerateInterpolator easeOut = new DecelerateInterpolator(2.2f);

    private boolean pendingAutoUpload = false;
    private int pendingPermAction = 0;
    private boolean reducedMotion = false;
    private String lastSessionsSignature = "";

    private byte[] currentRawFit;
    private String currentFitFilename = "";
    private FitHrInjector.FitSummary currentFitSummary;
    private List<HrAligner.HrSession> hrSessions = new ArrayList<>();
    private int selectedSessionIdx = -1;
    private long manualOffsetSec = 0L;
    private FitHrInjector.MergeResult currentMerge;
    private WeatherProtocol.RideWeather currentWeather;
    private long currentWeatherRideTs = 0L;
    private long lastUploadedActivityId = 0L;
    private boolean userEditedTitle = false;

    // Root layers for Liquid Glass backdrop blur & modal sheets
    private FrameLayout rootHost;
    private FrameLayout mainContentLayer;
    private AmbientBackdropView ambientBackdrop;
    private FluidTabPager tabPager;
    private AppleFloatingTabBar floatingTabBar;
    private PullRefreshScrollView syncScrollView;
    private final LinearLayout[] tabRoots = new LinearLayout[3];
    private final View[] rideSubViews = new View[3];
    private final TextView[] rideSubButtons = new TextView[3];
    private LinearLayout rideHubHeaderWrap;
    private int activeRideSubTab = SUB_SYNC;
    private com.yingsheng.hayloufun.hr.pulse.PulseTabController pulseTabController;
    private View pulseTabView;
    private com.yingsheng.hayloufun.hr.dials.DialsTabController dialsTabController;
    private View dialsTabView;
    private LinearLayout globalTopStrip;
    private LinearLayout globalWatchPill;
    private View globalWatchDot;
    private TextView tvGlobalWatchPill;
    private final com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Listener globalWatchListener =
            state -> mainHandler.post(() -> updateGlobalWatchPill(state));
    private GlassBottomSheet activeSheet;

    // Tab 0: Sync views
    private TextView tvSyncSubtitle;
    private LinearLayout heroReadyBanner;
    private TextView tvHeroReadySub;
    private View dotXossStatus;
    private TextView tvXossDevice;
    private TextView tvXossBatteryBadge;
    private TextView tvXossStatus;
    private LinearLayout progressWrap;
    private View progressFill;
    private TextView tvProgressPct;
    private TextView btnSyncXoss;
    private Switch swAutoBle;
    private LinearLayout recentRidesList;
    private TextView btnSeeAllRides;
    private TextView tvOverviewFit;
    private TextView tvOverviewHr;

    // Tab 1: Ride views
    private TextView btnFitToolsTop;
    private TextView btnShareCardTop;
    private TextView segChartTab;
    private TextView segRouteTab;
    private TextView btnRouteColorMode;
    private boolean showingRouteMap = false;
    private LinearLayout metricGrid;
    private TextView tvMetricDist;
    private TextView tvMetricTime;
    private TextView tvMetricHr;
    private TextView tvMetricElev;
    private TextView tvMetricSpeed;
    private TextView tvMetricLoad;
    private HrSparklineView sparklineView;
    private RideRouteMapView routeMapView;
    private TextView tvMetrics;
    private TextView tvOffsetInfo;
    private final TextView[] segOffsetButtons = new TextView[5];
    private TextView btnAutoAlignHr;
    private LinearLayout insightsSectionWrap;
    private TextView tvWeatherBadge;
    private TextView tvRoutePrBanner;
    private LinearLayout insightsBody;
    private TextView tvFitInfo;
    private TextView tvSelectedHrSession;
    private TextView tvSessionInfo;
    private TextView btnQuickUploadRide;

    // Tab 2: Cloud views
    private TextView segTrain7d;
    private TextView segTrain30d;
    private boolean trainingMonthMode = false;
    private TextView tvTrainKm;
    private TextView tvTrainTime;
    private TextView tvTrainAscent;
    private TextView tvTrainTrimp;
    private WeeklyBarsView weeklyBarsView;
    private LinearLayout wellnessRow;
    private TextView tvCtlVal;
    private TextView tvAtlVal;
    private TextView tvTsbVal;
    private EditText etRideTitle;
    private TextView btnUploadStrava;
    private TextView btnViewStrava;
    private TextView tvIntervalsStatus;
    private TextView btnUploadIntervals;
    private LinearLayout maintenanceCard;
    private TextView tvMaintDueBadge;
    private TextView tvPrivacyStatus;
    private TextView btnSaveLocal;

    // Transient floating Liquid Glass status capsule
    private TextView tvStatusPill;
    private final Runnable hideStatusRunnable = () -> {
        if (tvStatusPill != null) {
            tvStatusPill.animate().alpha(0f).translationY(dp(6)).setDuration(200)
                    .setInterpolator(easeOut)
                    .withEndAction(() -> tvStatusPill.setVisibility(View.GONE))
                    .start();
        }
    };

    private final BroadcastReceiver sessionUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (HrExportReceiver.ACTION_SESSIONS_UPDATED.equals(act)) {
                lastSessionsSignature = "";
                reloadSessions(true);
                refreshXossBleCard();
                refreshRecentRides();
                refreshTrainingSummary();
                refreshMaintenanceCard();
                showStatus("Received Watch 4S heart rate session.", LiquidGlass.C_GREEN);
            } else if (XossBleSyncService.ACTION_SYNC_STATE.equals(act)) {
                String st = intent.getStringExtra(XossBleSyncService.EXTRA_STATUS);
                String fitPath = intent.getStringExtra(XossBleSyncService.EXTRA_SYNCED_FIT_PATH);
                String mergedName = intent.getStringExtra(XossBleSyncService.EXTRA_MERGED_FILE);
                int pct = intent.getIntExtra(XossBleSyncService.EXTRA_PROGRESS_PCT, -1);
                updateTransferProgressBar(pct);
                refreshXossBleCard();
                refreshRecentRides();
                refreshTrainingSummary();
                refreshMaintenanceCard();
                if (st != null && !st.isEmpty() && pct < 0) {
                    showStatus(st, LiquidGlass.C_TEXT);
                }
                File toLoad = null;
                if (mergedName != null && !mergedName.isEmpty()) {
                    File mf = new File(XossSyncStore.getReadyDir(MainActivity.this), mergedName);
                    if (mf.isFile()) toLoad = mf;
                }
                if (toLoad == null && fitPath != null && !fitPath.isEmpty()) {
                    File f = new File(fitPath);
                    if (f.isFile()) toLoad = f;
                }
                if (toLoad != null) {
                    loadFitFromFile(toLoad);
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        reducedMotion = isReducedMotionEnabled();
        XossSyncStore.ensureNotificationChannels(this);
        buildUi();
        reloadSessions(false);
        refreshStravaHeader();
        refreshXossBleCard();
        refreshRecentRides();
        refreshIntervalsCard();
        refreshMaintenanceCard();
        refreshPrivacyCard();
        refreshTrainingSummary();
        refreshWellnessAsync(false);
        if (!passiveScanArmedOnce && XossSyncStore.isPaired(this) && XossSyncStore.isAutoBleEnabled(this)
                && XossBleSyncService.hasBlePermissions(this)) {
            passiveScanArmedOnce = true;
            XossBleSyncService.updatePassiveScanRegistration(this);
        }
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reducedMotion = isReducedMotionEnabled();
        if (tabPager != null) tabPager.setReducedMotion(reducedMotion);
        IntentFilter filter = new IntentFilter();
        filter.addAction(HrExportReceiver.ACTION_SESSIONS_UPDATED);
        filter.addAction(XossBleSyncService.ACTION_SYNC_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(sessionUpdateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(sessionUpdateReceiver, filter);
        }
        reloadSessionsIfChanged();
        refreshStravaHeader();
        refreshXossBleCard();
        refreshRecentRides();
        refreshIntervalsCard();
        refreshMaintenanceCard();
        refreshPrivacyCard();
        refreshTrainingSummary();
        refreshWellnessAsync(false);
        if (pulseTabController != null) pulseTabController.onResumeSync();
        XossHomeWidgetProvider.requestRefreshAll(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(sessionUpdateReceiver);
        } catch (IllegalArgumentException ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (activeSheet != null && activeSheet.isShowing()) {
            activeSheet.dismiss();
            return;
        }
        if (tabPager != null && tabPager.getCurrentPage() != TAB_PULSE) {
            tabPager.setCurrentPage(TAB_PULSE, true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.removeListener(globalWatchListener);
        if (pulseTabController != null) pulseTabController.onDestroy();
        if (dialsTabController != null) dialsTabController.onDestroy();
        // Guarantee zero lingering background Watch 4S BLE service or notification when app closes
        if (!com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.getCurrentState().getFlashingDial()) {
            com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.requestDisconnect(this);
        }
        mainHandler.removeCallbacks(hideStatusRunnable);
        executor.shutdownNow();
    }

    private boolean isReducedMotionEnabled() {
        try {
            return Settings.Global.getFloat(
                    getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f) == 0.0f;
        } catch (Throwable t) {
            return false;
        }
    }

    // ── Liquid Glass UI Building Helpers ──────────────────────────────────────

    private int dp(float v) {
        return LiquidGlass.dp(this, v);
    }

    private int hairlinePx() {
        return LiquidGlass.hairlinePx(this);
    }

    private void setControlEnabled(View v, boolean enabled) {
        if (v == null) return;
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1.0f : 0.34f);
    }

    private TextView makeWhitePill(String label, boolean large) {
        TextView tv = makeBasePill(label, Color.parseColor("#080A0F"), large);
        tv.setBackground(LiquidGlass.whitePill(this, large ? 17f : 18f));
        return tv;
    }

    private TextView makeFrostedPill(String label, boolean large) {
        TextView tv = makeBasePill(label, LiquidGlass.C_TEXT, large);
        tv.setBackground(LiquidGlass.frostedPill(this, large ? 17f : 18f));
        return tv;
    }

    private TextView makeCoralPill(String label, boolean large) {
        TextView tv = makeBasePill(label, Color.WHITE, large);
        tv.setBackground(LiquidGlass.coralGradient(this, large ? 17f : 18f));
        return tv;
    }

    private TextView makeBasePill(String label, int textColor, boolean large) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(large ? 16f : 13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        if (large) {
            tv.setPadding(dp(20), dp(15), dp(20), dp(15));
            tv.setMinHeight(dp(52));
        } else {
            tv.setPadding(dp(14), dp(8), dp(14), dp(8));
            tv.setMinHeight(dp(35));
        }
        LiquidGlass.attachPressPhysics(tv, large, reducedMotion);
        return tv;
    }

    private TextView makeTextAction(String label, int color) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(color);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(13), dp(8), dp(13));
        LiquidGlass.attachPressPhysics(tv, false, reducedMotion);
        return tv;
    }

    private TextView makeSectionHeading(String title, boolean first) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(LiquidGlass.C_TEXT);
        tv.setTextSize(17.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setLetterSpacing(-0.02f);
        A11y.heading(tv);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(first ? 2 : 22);
        lp.bottomMargin = dp(10);
        lp.leftMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makePageHeader(String titleText, View rightView, TextView[] subtitleOut) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(18);
        header.setLayoutParams(hlp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(titleText);
        tvTitle.setTextColor(LiquidGlass.C_TEXT);
        tvTitle.setTextSize(34f);
        tvTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvTitle.setLetterSpacing(-0.03f);
        col.addView(tvTitle);

        if (subtitleOut != null) {
            TextView tvSub = new TextView(this);
            tvSub.setTextColor(LiquidGlass.C_TERTIARY);
            tvSub.setTextSize(13f);
            tvSub.setPadding(0, dp(3), 0, 0);
            col.addView(tvSub);
            subtitleOut[0] = tvSub;
        }
        header.addView(col);

        if (rightView != null) {
            header.addView(rightView);
        }
        return header;
    }

    private LinearLayout makeGlassCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(LiquidGlass.card(this, 24f));
        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private View makeInsetDivider() {
        View v = new View(this);
        v.setBackgroundColor(LiquidGlass.C_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hairlinePx());
        lp.leftMargin = dp(16);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout makeMetricCell(String label, int valueColor, TextView[] outRef, int idx) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cell.setPadding(dp(2), dp(4), dp(4), dp(4));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(LiquidGlass.C_TERTIARY);
        tvLbl.setTextSize(11.5f);
        cell.addView(tvLbl);

        TextView tvVal = new TextView(this);
        tvVal.setText("—");
        tvVal.setTextColor(valueColor);
        tvVal.setTextSize(17.5f);
        tvVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvVal.setFontFeatureSettings("tnum");
        tvVal.setLetterSpacing(-0.015f);
        tvVal.setPadding(0, dp(2), 0, 0);
        cell.addView(tvVal);

        outRef[idx] = tvVal;
        return cell;
    }

    private ScrollView makeTabScrollContainer(int tabIndex, boolean pullToRefresh) {
        ScrollView sv;
        if (pullToRefresh) {
            PullRefreshScrollView prv = new PullRefreshScrollView(this);
            prv.setOnRefreshListener(() -> {
                if (XossSyncStore.isPaired(MainActivity.this)) {
                    startSyncXossFlow();
                } else {
                    showStatus("Pair your XOSS G+ Gen2 first.", LiquidGlass.C_AMBER);
                    startPairXossFlow();
                }
            });
            syncScrollView = prv;
            sv = prv;
        } else {
            sv = new ScrollView(this);
            sv.setBackgroundColor(Color.TRANSPARENT);
            sv.setFillViewport(true);
            sv.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
            sv.setVerticalScrollBarEnabled(false);
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(116));
        sv.addView(content);
        tabRoots[tabIndex] = content;
        return sv;
    }

    // ── Main Frame + Ambient Gradient Mesh + 3 Swipeable Tabs + Liquid Glass Bar ─

    private void buildUi() {
        rootHost = new FrameLayout(this);
        rootHost.setBackgroundColor(LiquidGlass.C_BG_OLED);

        mainContentLayer = new FrameLayout(this);
        rootHost.addView(mainContentLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. Parallax GPU-blurred Atmospheric Gradient Mesh behind translucent glass surfaces
        ambientBackdrop = new AmbientBackdropView(this);
        mainContentLayer.addView(ambientBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. 120Hz Apple Fluid Swipe Pager hosting 3 unified tabs: Pulse | Ride | Studio
        tabPager = new FluidTabPager(this);
        tabPager.setReducedMotion(reducedMotion);

        // Tab 0: Pulse (Biometrics, Plain-English Coach, Workouts, Journal)
        pulseTabController = new com.yingsheng.hayloufun.hr.pulse.PulseTabController(
                this,
                () -> {
                    com.yingsheng.hayloufun.hr.pulse.HealthConnectBridge.INSTANCE.requestPermissions(
                            this, REQ_HEALTH_CONNECT);
                    return kotlin.Unit.INSTANCE;
                },
                (title, subtitle, populate) -> {
                    openKotlinSheet(title, subtitle, populate);
                    return kotlin.Unit.INSTANCE;
                },
                (msg, color) -> {
                    showStatus(msg, color);
                    return kotlin.Unit.INSTANCE;
                });
        pulseTabView = pulseTabController.buildView(dp(64), dp(12));
        tabPager.addView(pulseTabView);

        // Tab 1: Ride Hub (Unified Sync · Inspect · Cloud under one Liquid Glass segment bar)
        tabPager.addView(buildRideHubTab());

        // Tab 2: Studio (Full Mobile Watchface Studio + Fluid Color + Direct BLE Flash + On Watch Slots)
        dialsTabController = new com.yingsheng.hayloufun.hr.dials.DialsTabController(
                this,
                () -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("image/*");
                    startActivityForResult(pick, REQ_PICK_DIAL_PHOTO);
                    return kotlin.Unit.INSTANCE;
                },
                () -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("*/*");
                    startActivityForResult(pick, REQ_PICK_DIAL_BIN);
                    return kotlin.Unit.INSTANCE;
                },
                () -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("*/*");
                    startActivityForResult(pick, REQ_PICK_DIAL_FONT);
                    return kotlin.Unit.INSTANCE;
                },
                () -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("image/*");
                    startActivityForResult(pick, REQ_PICK_DIAL_GIF);
                    return kotlin.Unit.INSTANCE;
                },
                (title, subtitle, populate) -> {
                    openKotlinSheet(title, subtitle, populate);
                    return kotlin.Unit.INSTANCE;
                },
                (msg, color) -> {
                    showStatus(msg, color);
                    return kotlin.Unit.INSTANCE;
                });
        dialsTabView = dialsTabController.buildView(dp(68), dp(112));
        tabPager.addView(dialsTabView);

        mainContentLayer.addView(tabPager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 3. Top status-bar scroll-edge fade scrim
        final View topEdgeScrim = new View(this);
        topEdgeScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#FA040508"), Color.parseColor("#DC040508"), Color.parseColor("#00040508")}));
        final FrameLayout.LayoutParams topScrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72), Gravity.TOP);
        mainContentLayer.addView(topEdgeScrim, topScrimLp);

        // 3b. Persistent Global Top Strip: VeloPulse monogram + Live Watch 4S Status Pill ([● 84%])
        globalTopStrip = new LinearLayout(this);
        globalTopStrip.setOrientation(LinearLayout.HORIZONTAL);
        globalTopStrip.setGravity(Gravity.CENTER_VERTICAL);
        globalTopStrip.setPadding(dp(20), dp(6), dp(18), dp(4));

        TextView tvBrand = new TextView(this);
        tvBrand.setText("VELOPULSE");
        tvBrand.setTextColor(LiquidGlass.C_TERTIARY);
        tvBrand.setTextSize(11f);
        tvBrand.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvBrand.setLetterSpacing(0.14f);
        tvBrand.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        globalTopStrip.addView(tvBrand);

        globalWatchPill = new LinearLayout(this);
        globalWatchPill.setOrientation(LinearLayout.HORIZONTAL);
        globalWatchPill.setGravity(Gravity.CENTER_VERTICAL);
        globalWatchPill.setBackground(LiquidGlass.frostedPill(this, 16f));
        globalWatchPill.setPadding(dp(11), dp(5), dp(12), dp(5));
        globalWatchPill.setVisibility(View.GONE);
        LiquidGlass.attachPressPhysics(globalWatchPill, false, reducedMotion);
        globalWatchPill.setOnClickListener(v -> onActiveWatchPillTapped());

        globalWatchDot = new View(this);
        GradientDrawable dotGd = new GradientDrawable();
        dotGd.setShape(GradientDrawable.OVAL);
        dotGd.setColor(LiquidGlass.C_TERTIARY);
        globalWatchDot.setBackground(dotGd);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.rightMargin = dp(6);
        globalWatchDot.setLayoutParams(dlp);
        globalWatchPill.addView(globalWatchDot);

        tvGlobalWatchPill = new TextView(this);
        tvGlobalWatchPill.setText("Watch 4S");
        tvGlobalWatchPill.setTextColor(LiquidGlass.C_TEXT);
        tvGlobalWatchPill.setTextSize(11.5f);
        tvGlobalWatchPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvGlobalWatchPill.setFontFeatureSettings("tnum");
        globalWatchPill.addView(tvGlobalWatchPill);
        globalTopStrip.addView(globalWatchPill);

        final FrameLayout.LayoutParams topStripLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        topStripLp.topMargin = dp(28);
        mainContentLayer.addView(globalTopStrip, topStripLp);
        com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.addListener(globalWatchListener);

        // 4. Bottom scroll-edge fade scrim behind floating Liquid Glass tab bar
        final View bottomEdgeScrim = new View(this);
        bottomEdgeScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.parseColor("#FF040508"), Color.parseColor("#E6040508"), Color.parseColor("#00040508")}));
        final FrameLayout.LayoutParams botScrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(116), Gravity.BOTTOM);
        mainContentLayer.addView(bottomEdgeScrim, botScrimLp);

        // 5. Floating transient Liquid Glass status capsule
        tvStatusPill = new TextView(this);
        tvStatusPill.setBackground(LiquidGlass.statusCapsule(this));
        tvStatusPill.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        tvStatusPill.setTextColor(LiquidGlass.C_TEXT);
        tvStatusPill.setTextSize(12.5f);
        tvStatusPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvStatusPill.setGravity(Gravity.CENTER);
        tvStatusPill.setPadding(dp(16), dp(9), dp(16), dp(9));
        tvStatusPill.setVisibility(View.GONE);
        final FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusLp.bottomMargin = dp(86);
        statusLp.leftMargin = dp(24);
        statusLp.rightMargin = dp(24);
        mainContentLayer.addView(tvStatusPill, statusLp);

        // 6. Floating Liquid Glass Bottom Capsule Tab Bar
        floatingTabBar = new AppleFloatingTabBar(this);
        final FrameLayout.LayoutParams tabBarLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        tabBarLp.leftMargin = dp(12);
        tabBarLp.rightMargin = dp(12);
        tabBarLp.bottomMargin = dp(12);
        final FrameLayout tabBarHost = new FrameLayout(this);
        tabBarHost.addView(floatingTabBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tabBarHost.addView(floatingTabBar.createScreenReaderRow(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(66)));
        mainContentLayer.addView(tabBarHost, tabBarLp);

        // Single source of truth: pager scroll drives both floating glass tab bar & ambient gradient parallax
        tabPager.setOnProgressListener(new FluidTabPager.OnProgressListener() {
            @Override
            public void onScrollProgress(float progress, int settledPage) {
                floatingTabBar.setScrollProgress(progress);
                ambientBackdrop.setScrollProgress(progress);
            }

            @Override
            public void onPageSettled(int page) {
                floatingTabBar.setScrollProgress(page);
                ambientBackdrop.setScrollProgress(page);
            }
        });
        floatingTabBar.setOnTabSelectedListener(index -> tabPager.setCurrentPage(index, true));

        // Edge-to-edge WindowInsets for status bar + persistent top strip + gesture nav pill
        if (Build.VERSION.SDK_INT >= 30) {
            rootHost.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                int topBelowStrip = sys.top + dp(44);
                int botPad = sys.bottom + dp(112);

                topStripLp.topMargin = sys.top + dp(2);
                globalTopStrip.setLayoutParams(topStripLp);

                if (rideHubHeaderWrap != null) {
                    rideHubHeaderWrap.setPadding(dp(18), topBelowStrip, dp(18), dp(8));
                }
                for (LinearLayout root : tabRoots) {
                    if (root != null) root.setPadding(dp(18), dp(4), dp(18), botPad);
                }
                if (pulseTabView != null) {
                    pulseTabView.setPadding(dp(18), topBelowStrip, dp(18), botPad);
                }
                if (pulseTabController != null) pulseTabController.setTopInsetPx(topBelowStrip);
                if (dialsTabController != null) dialsTabController.setInsets(topBelowStrip, botPad);
                if (syncScrollView != null) syncScrollView.setTopInsetPx(dp(4));

                topScrimLp.height = sys.top + dp(48);
                topEdgeScrim.setLayoutParams(topScrimLp);

                botScrimLp.height = sys.bottom + dp(116);
                bottomEdgeScrim.setLayoutParams(botScrimLp);

                tabBarLp.bottomMargin = sys.bottom + dp(12);
                tabBarHost.setLayoutParams(tabBarLp);

                statusLp.bottomMargin = sys.bottom + dp(86);
                tvStatusPill.setLayoutParams(statusLp);
                return insets;
            });
        }

        setContentView(rootHost);
    }

    // ── Unified Tab 1: Ride Hub (Wraps Sync · Inspect · Cloud under 3-segment Liquid Glass switcher) ─

    private View buildRideHubTab() {
        LinearLayout hub = new LinearLayout(this);
        hub.setOrientation(LinearLayout.VERTICAL);

        rideHubHeaderWrap = new LinearLayout(this);
        rideHubHeaderWrap.setOrientation(LinearLayout.VERTICAL);
        rideHubHeaderWrap.setPadding(dp(18), dp(68), dp(18), dp(8));

        LinearLayout segWell = new LinearLayout(this);
        segWell.setOrientation(LinearLayout.HORIZONTAL);
        segWell.setBackground(LiquidGlass.well(this, 16f));
        segWell.setPadding(dp(4), dp(4), dp(4), dp(4));

        String[] segLabels = {"Sync", "Inspect", "Cloud"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView b = new TextView(this);
            b.setText(segLabels[i]);
            b.setTextSize(13f);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(8), dp(9), dp(8), dp(9));
            b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LiquidGlass.attachPressPhysics(b, false, reducedMotion);
            b.setOnClickListener(v -> selectRideSubTab(idx));
            rideSubButtons[i] = b;
            segWell.addView(b);
        }
        rideHubHeaderWrap.addView(segWell);
        hub.addView(rideHubHeaderWrap);

        FrameLayout stack = new FrameLayout(this);
        stack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        rideSubViews[SUB_SYNC] = buildSyncTab();
        rideSubViews[SUB_INSPECT] = buildRideTab();
        rideSubViews[SUB_CLOUD] = buildCloudTab();
        for (int i = 0; i < 3; i++) {
            stack.addView(rideSubViews[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        hub.addView(stack);
        selectRideSubTab(SUB_SYNC);
        return hub;
    }

    private void selectRideSubTab(int subIdx) {
        activeRideSubTab = subIdx;
        for (int i = 0; i < 3; i++) {
            if (rideSubViews[i] != null) {
                rideSubViews[i].setVisibility(i == subIdx ? View.VISIBLE : View.GONE);
            }
            if (rideSubButtons[i] != null) {
                boolean active = (i == subIdx);
                rideSubButtons[i].setSelected(active);
                rideSubButtons[i].setBackground(active ? LiquidGlass.activeChip(this, 12f) : null);
                rideSubButtons[i].setTextColor(active ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void openKotlinSheet(
            String title,
            String subtitle,
            kotlin.jvm.functions.Function2<?, ?, kotlin.Unit> populate) {
        final GlassBottomSheet sheet = openSheet(title, subtitle);
        ((kotlin.jvm.functions.Function2<LinearLayout, Runnable, kotlin.Unit>) populate)
                .invoke(sheet.getContentContainer(), sheet::dismiss);
        sheet.show();
    }

    private void updateGlobalWatchPill(com.yingsheng.hayloufun.hr.watch.Watch4sBleService.LiveState st) {
        if (globalWatchPill == null || tvGlobalWatchPill == null || globalWatchDot == null) return;
        boolean active = st.getFlashingDial()
                || st.getLiveHrStreaming()
                || st.getConnState() != com.yingsheng.hayloufun.hr.watch.Watch4sBleService.ConnState.DISCONNECTED;
        if (!active) {
            globalWatchPill.setVisibility(View.GONE);
            return;
        }
        globalWatchPill.setVisibility(View.VISIBLE);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        if (st.getFlashingDial()) {
            dot.setColor(LiquidGlass.C_ALPINE);
            tvGlobalWatchPill.setText("Flash " + st.getFlashProgressPct() + "%");
        } else if (st.getLiveHrStreaming()) {
            if (st.getLiveBpm() != null && st.getLiveBpm() > 0) {
                dot.setColor(LiquidGlass.C_GREEN);
                tvGlobalWatchPill.setText(st.getLiveBpm() + " bpm · Stop");
            } else {
                dot.setColor(LiquidGlass.C_AMBER);
                tvGlobalWatchPill.setText("Live HR · Stop");
            }
        } else if (st.getConnState() == com.yingsheng.hayloufun.hr.watch.Watch4sBleService.ConnState.CONNECTED) {
            dot.setColor(LiquidGlass.C_GREEN);
            tvGlobalWatchPill.setText("BLE Active · Disconnect");
        } else {
            dot.setColor(LiquidGlass.C_AMBER);
            tvGlobalWatchPill.setText("Linking · Cancel");
        }
        globalWatchDot.setBackground(dot);
    }

    private void onActiveWatchPillTapped() {
        com.yingsheng.hayloufun.hr.watch.Watch4sBleService.LiveState st =
                com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.getCurrentState();
        if (st.getFlashingDial()) {
            tabPager.setCurrentPage(TAB_STUDIO, true);
        } else if (st.getLiveHrStreaming()) {
            com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.stopLiveHr(this);
            showStatus("Live HR stopped · BLE released", LiquidGlass.C_GREEN);
        } else {
            com.yingsheng.hayloufun.hr.watch.Watch4sBleService.Companion.requestDisconnect(this);
            showStatus("Disconnected · BLE released to Haylou Fun", LiquidGlass.C_GREEN);
        }
    }

    // ── Ride Hub Sub-0: Sync (Pull-to-Refresh, XOSS Battery, Live Progress, Recent Rides) ─

    private View buildSyncTab() {
        ScrollView sv = makeTabScrollContainer(SUB_SYNC, true);
        LinearLayout root = tabRoots[SUB_SYNC];

        TextView btnStravaQuick = makeFrostedPill("Strava Web", false);
        btnStravaQuick.setOnClickListener(v -> openFreeStravaWebUploader(null, null));

        TextView[] subHolder = new TextView[1];
        root.addView(makePageHeader("Sync", btnStravaQuick, subHolder));
        tvSyncSubtitle = subHolder[0];

        // Conditional Merged Ride Ready Banner (Sunset Coral Liquid Glass)
        heroReadyBanner = new LinearLayout(this);
        heroReadyBanner.setOrientation(LinearLayout.HORIZONTAL);
        heroReadyBanner.setGravity(Gravity.CENTER_VERTICAL);
        heroReadyBanner.setBackground(LiquidGlass.coralGradient(this, 22f));
        heroReadyBanner.setPadding(dp(18), dp(15), dp(18), dp(15));
        LinearLayout.LayoutParams hrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hrlp.bottomMargin = dp(18);
        heroReadyBanner.setLayoutParams(hrlp);
        heroReadyBanner.setVisibility(View.GONE);
        LiquidGlass.attachPressPhysics(heroReadyBanner, true, reducedMotion);

        LinearLayout heroCol = new LinearLayout(this);
        heroCol.setOrientation(LinearLayout.VERTICAL);
        heroCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvHeroTitle = new TextView(this);
        tvHeroTitle.setText("Merged Ride Ready");
        tvHeroTitle.setTextColor(Color.WHITE);
        tvHeroTitle.setTextSize(16f);
        tvHeroTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        heroCol.addView(tvHeroTitle);

        tvHeroReadySub = new TextView(this);
        tvHeroReadySub.setTextColor(Color.parseColor("#FFE4D9"));
        tvHeroReadySub.setTextSize(12.5f);
        tvHeroReadySub.setPadding(0, dp(2), 0, 0);
        heroCol.addView(tvHeroReadySub);
        heroReadyBanner.addView(heroCol);

        TextView tvHeroGo = new TextView(this);
        tvHeroGo.setText("Upload ›");
        tvHeroGo.setTextColor(Color.WHITE);
        tvHeroGo.setTextSize(15f);
        tvHeroGo.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        heroReadyBanner.addView(tvHeroGo);

        heroReadyBanner.setOnClickListener(v -> {
            File latest = XossSyncStore.getLatestReadyFit(MainActivity.this);
            if (latest != null) {
                openFreeStravaWebUploader(latest.getName(), "Auto-merged ride ready");
            }
        });
        root.addView(heroReadyBanner);

        // Bike Computer Glass Surface
        root.addView(makeSectionHeading("Bike Computer", true));
        LinearLayout cardBle = makeGlassCard();

        LinearLayout bleTopRow = new LinearLayout(this);
        bleTopRow.setOrientation(LinearLayout.HORIZONTAL);
        bleTopRow.setGravity(Gravity.CENTER_VERTICAL);
        bleTopRow.setPadding(dp(16), dp(16), dp(14), dp(14));

        dotXossStatus = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(LiquidGlass.C_TERTIARY);
        dotXossStatus.setBackground(dotBg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dlp.rightMargin = dp(11);
        dotXossStatus.setLayoutParams(dlp);
        bleTopRow.addView(dotXossStatus);

        LinearLayout xossTextCol = new LinearLayout(this);
        xossTextCol.setOrientation(LinearLayout.VERTICAL);
        xossTextCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        xossTextCol.setPadding(0, 0, dp(10), 0);

        LinearLayout nameLine = new LinearLayout(this);
        nameLine.setOrientation(LinearLayout.HORIZONTAL);
        nameLine.setGravity(Gravity.CENTER_VERTICAL);

        tvXossDevice = new TextView(this);
        tvXossDevice.setTextColor(LiquidGlass.C_TEXT);
        tvXossDevice.setTextSize(16.5f);
        tvXossDevice.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        nameLine.addView(tvXossDevice);

        tvXossBatteryBadge = new TextView(this);
        tvXossBatteryBadge.setTextSize(11f);
        tvXossBatteryBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvXossBatteryBadge.setFontFeatureSettings("tnum");
        tvXossBatteryBadge.setPadding(dp(7), dp(2), dp(7), dp(2));
        tvXossBatteryBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(8);
        tvXossBatteryBadge.setLayoutParams(blp);
        nameLine.addView(tvXossBatteryBadge);
        xossTextCol.addView(nameLine);

        tvXossStatus = new TextView(this);
        tvXossStatus.setTextColor(LiquidGlass.C_TERTIARY);
        tvXossStatus.setTextSize(12.5f);
        tvXossStatus.setLineSpacing(dp(2), 1.0f);
        tvXossStatus.setPadding(0, dp(3), 0, 0);
        xossTextCol.addView(tvXossStatus);
        bleTopRow.addView(xossTextCol);

        btnSyncXoss = makeWhitePill("Sync", false);
        btnSyncXoss.setOnClickListener(v -> startSyncXossFlow());
        bleTopRow.addView(btnSyncXoss);
        cardBle.addView(bleTopRow);

        // Live Inline YMODEM Download Progress Bar (hidden until active transfer)
        progressWrap = new LinearLayout(this);
        progressWrap.setOrientation(LinearLayout.HORIZONTAL);
        progressWrap.setGravity(Gravity.CENTER_VERTICAL);
        progressWrap.setPadding(dp(16), 0, dp(16), dp(14));
        progressWrap.setVisibility(View.GONE);

        FrameLayout progressTrack = new FrameLayout(this);
        progressTrack.setBackground(LiquidGlass.well(this, 4f));
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(0, dp(7), 1f);
        ptlp.rightMargin = dp(10);
        progressTrack.setLayoutParams(ptlp);

        progressFill = new View(this);
        GradientDrawable progGrad = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{LiquidGlass.C_ALPINE, LiquidGlass.C_CORAL_START});
        progGrad.setCornerRadius(dp(4));
        progressFill.setBackground(progGrad);
        progressTrack.addView(progressFill, new FrameLayout.LayoutParams(dp(12), ViewGroup.LayoutParams.MATCH_PARENT));
        progressWrap.addView(progressTrack);

        tvProgressPct = new TextView(this);
        tvProgressPct.setTextColor(LiquidGlass.C_ALPINE);
        tvProgressPct.setTextSize(11.5f);
        tvProgressPct.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvProgressPct.setFontFeatureSettings("tnum");
        progressWrap.addView(tvProgressPct);
        cardBle.addView(progressWrap);

        cardBle.addView(makeInsetDivider());

        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(dp(16), dp(13), dp(14), dp(13));

        LinearLayout autoCol = new LinearLayout(this);
        autoCol.setOrientation(LinearLayout.VERTICAL);
        autoCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoCol.setPadding(0, 0, dp(10), 0);

        TextView tvAutoTitle = new TextView(this);
        tvAutoTitle.setText("Background Auto-Sync");
        tvAutoTitle.setTextColor(LiquidGlass.C_TEXT);
        tvAutoTitle.setTextSize(15f);
        autoCol.addView(tvAutoTitle);

        TextView tvAutoSub = new TextView(this);
        tvAutoSub.setText("Opportunistic BLE · pull down to refresh anytime");
        tvAutoSub.setTextColor(LiquidGlass.C_TERTIARY);
        tvAutoSub.setTextSize(12f);
        tvAutoSub.setPadding(0, dp(2), 0, 0);
        autoCol.addView(tvAutoSub);
        autoRow.addView(autoCol);

        swAutoBle = new Switch(this);
        swAutoBle.setContentDescription(tvAutoTitle.getText());
        swAutoBle.setChecked(XossSyncStore.isAutoBleEnabled(this));
        swAutoBle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            buttonView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            XossSyncStore.setAutoBleEnabled(MainActivity.this, isChecked);
            if (isChecked) {
                if (ensureBlePermissions(3)) {
                    XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                }
            } else {
                XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
            }
        });
        autoRow.addView(swAutoBle);
        cardBle.addView(autoRow);

        cardBle.addView(makeInsetDivider());

        LinearLayout bleUtilRow = new LinearLayout(this);
        bleUtilRow.setOrientation(LinearLayout.HORIZONTAL);
        bleUtilRow.setPadding(dp(6), dp(4), dp(6), dp(4));

        TextView btnPair = makeTextAction("Pair Unit", LiquidGlass.C_TEXT);
        btnPair.setOnClickListener(v -> startPairXossFlow());
        bleUtilRow.addView(btnPair, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(LiquidGlass.C_DIVIDER);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        bleUtilRow.addView(vDiv, vdlp);

        TextView btnHeadUnit = makeTextAction("Head Unit", LiquidGlass.C_ALPINE);
        btnHeadUnit.setOnClickListener(v -> startHeadUnitFlow());
        bleUtilRow.addView(btnHeadUnit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv2 = new View(this);
        vDiv2.setBackgroundColor(LiquidGlass.C_DIVIDER);
        LinearLayout.LayoutParams vdlp2 = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp2.gravity = Gravity.CENTER_VERTICAL;
        bleUtilRow.addView(vDiv2, vdlp2);

        TextView btnSkipOld = makeTextAction("Skip Old", LiquidGlass.C_TERTIARY);
        btnSkipOld.setOnClickListener(v -> showSkipOldRidesSheet());
        bleUtilRow.addView(btnSkipOld, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardBle.addView(bleUtilRow);
        root.addView(cardBle);

        // Workspace Glass Surface (Quick Pick + Watch 4S HR status)
        root.addView(makeSectionHeading("Workspace", false));
        LinearLayout cardOverview = makeGlassCard();

        LinearLayout ovFitRow = new LinearLayout(this);
        ovFitRow.setOrientation(LinearLayout.HORIZONTAL);
        ovFitRow.setGravity(Gravity.CENTER_VERTICAL);
        ovFitRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout ovFitCol = new LinearLayout(this);
        ovFitCol.setOrientation(LinearLayout.VERTICAL);
        ovFitCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ovFitCol.setPadding(0, 0, dp(10), 0);

        TextView tvOvFitTitle = new TextView(this);
        tvOvFitTitle.setText("XOSS Ride File");
        tvOvFitTitle.setTextColor(LiquidGlass.C_TEXT);
        tvOvFitTitle.setTextSize(15f);
        ovFitCol.addView(tvOvFitTitle);

        tvOverviewFit = new TextView(this);
        tvOverviewFit.setText("No .fit loaded — sync or pick a ride");
        tvOverviewFit.setTextColor(LiquidGlass.C_TERTIARY);
        tvOverviewFit.setTextSize(12.5f);
        tvOverviewFit.setPadding(0, dp(2), 0, 0);
        ovFitCol.addView(tvOverviewFit);
        ovFitRow.addView(ovFitCol);

        TextView btnOvPick = makeFrostedPill("Pick .fit", false);
        btnOvPick.setOnClickListener(v -> openFitPicker());
        ovFitRow.addView(btnOvPick);
        cardOverview.addView(ovFitRow);

        cardOverview.addView(makeInsetDivider());

        LinearLayout ovHrRow = new LinearLayout(this);
        ovHrRow.setOrientation(LinearLayout.HORIZONTAL);
        ovHrRow.setGravity(Gravity.CENTER_VERTICAL);
        ovHrRow.setPadding(dp(16), dp(14), dp(14), dp(14));
        LiquidGlass.attachPressPhysics(ovHrRow, false, reducedMotion);
        ovHrRow.setOnClickListener(v -> {
            selectRideSubTab(SUB_INSPECT);
            tabPager.setCurrentPage(TAB_RIDE, true);
        });

        LinearLayout ovHrCol = new LinearLayout(this);
        ovHrCol.setOrientation(LinearLayout.VERTICAL);
        ovHrCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvOvHrTitle = new TextView(this);
        tvOvHrTitle.setText("Watch 4S Heart Rate");
        tvOvHrTitle.setTextColor(LiquidGlass.C_TEXT);
        tvOvHrTitle.setTextSize(15f);
        ovHrCol.addView(tvOvHrTitle);

        tvOverviewHr = new TextView(this);
        tvOverviewHr.setText("Checking saved Watch 4S sessions...");
        tvOverviewHr.setTextColor(LiquidGlass.C_TERTIARY);
        tvOverviewHr.setTextSize(12.5f);
        tvOverviewHr.setPadding(0, dp(2), 0, 0);
        ovHrCol.addView(tvOverviewHr);
        ovHrRow.addView(ovHrCol);

        TextView tvGoRide = new TextView(this);
        tvGoRide.setText("Ride ›");
        tvGoRide.setTextColor(LiquidGlass.C_SECONDARY);
        tvGoRide.setTextSize(14f);
        tvGoRide.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        ovHrRow.addView(tvGoRide);
        cardOverview.addView(ovHrRow);
        root.addView(cardOverview);

        // Recent Rides Local Archive Card
        LinearLayout recentHdr = new LinearLayout(this);
        recentHdr.setOrientation(LinearLayout.HORIZONTAL);
        recentHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rhlp.topMargin = dp(22);
        rhlp.bottomMargin = dp(10);
        recentHdr.setLayoutParams(rhlp);

        TextView tvRecTitle = new TextView(this);
        tvRecTitle.setText("Recent Rides");
        tvRecTitle.setTextColor(LiquidGlass.C_TEXT);
        tvRecTitle.setTextSize(17.5f);
        tvRecTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvRecTitle.setLetterSpacing(-0.02f);
        tvRecTitle.setPadding(dp(4), 0, 0, 0);
        recentHdr.addView(tvRecTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnSeeAllRides = makeFrostedPill("See All", false);
        btnSeeAllRides.setVisibility(View.GONE);
        btnSeeAllRides.setOnClickListener(v -> showAllRecentRidesSheet());
        recentHdr.addView(btnSeeAllRides);
        root.addView(recentHdr);

        recentRidesList = makeGlassCard();
        root.addView(recentRidesList);

        return sv;
    }

    // ── Tab 1: Ride (Interactive Scrub Chart, GPS Map, Auto-Align, Share Card) ──

    private View buildRideTab() {
        ScrollView sv = makeTabScrollContainer(SUB_INSPECT, false);
        LinearLayout root = tabRoots[SUB_INSPECT];

        LinearLayout topBtns = new LinearLayout(this);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        topBtns.setGravity(Gravity.CENTER_VERTICAL);

        btnFitToolsTop = makeFrostedPill("Tools", false);
        btnFitToolsTop.setPadding(dp(11), dp(8), dp(11), dp(8));
        setControlEnabled(btnFitToolsTop, false);
        btnFitToolsTop.setOnClickListener(v -> showFitToolsSheet());
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttlp.rightMargin = dp(6);
        btnFitToolsTop.setLayoutParams(ttlp);
        topBtns.addView(btnFitToolsTop);

        btnShareCardTop = makeFrostedPill("Share", false);
        btnShareCardTop.setPadding(dp(11), dp(8), dp(11), dp(8));
        setControlEnabled(btnShareCardTop, false);
        btnShareCardTop.setOnClickListener(v -> showShareCardSheet());
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.rightMargin = dp(6);
        btnShareCardTop.setLayoutParams(shlp);
        topBtns.addView(btnShareCardTop);

        TextView btnPickTop = makeWhitePill("Pick .fit", false);
        btnPickTop.setPadding(dp(12), dp(8), dp(12), dp(8));
        btnPickTop.setOnClickListener(v -> openFitPicker());
        topBtns.addView(btnPickTop);

        root.addView(makePageHeader("Ride", topBtns, null));

        // Telemetry Liquid Glass Surface
        LinearLayout cardPreview = makeGlassCard();
        cardPreview.setPadding(dp(14), dp(14), dp(14), dp(14));

        // View switcher: Chart | Route + color mode pill
        LinearLayout vizBar = new LinearLayout(this);
        vizBar.setOrientation(LinearLayout.HORIZONTAL);
        vizBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vblp.bottomMargin = dp(10);
        vizBar.setLayoutParams(vblp);

        LinearLayout modeSeg = new LinearLayout(this);
        modeSeg.setOrientation(LinearLayout.HORIZONTAL);
        modeSeg.setBackground(LiquidGlass.well(this, 12f));
        modeSeg.setPadding(dp(3), dp(3), dp(3), dp(3));

        segChartTab = makeMiniSegment("Chart", true);
        segRouteTab = makeMiniSegment("Route", false);
        segChartTab.setOnClickListener(v -> setRideVisualMode(false));
        segRouteTab.setOnClickListener(v -> setRideVisualMode(true));
        modeSeg.addView(segChartTab);
        modeSeg.addView(segRouteTab);
        vizBar.addView(modeSeg);

        View spacer = new View(this);
        vizBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        btnRouteColorMode = makeFrostedPill("HR Zones", false);
        btnRouteColorMode.setVisibility(View.GONE);
        btnRouteColorMode.setOnClickListener(v -> {
            if (routeMapView == null) return;
            int next = routeMapView.getColorMode() == RideRouteMapView.MODE_HR
                    ? RideRouteMapView.MODE_SPEED : RideRouteMapView.MODE_HR;
            routeMapView.setColorMode(next);
            btnRouteColorMode.setText(next == RideRouteMapView.MODE_HR ? "HR Zones" : "Speed");
        });
        vizBar.addView(btnRouteColorMode);
        cardPreview.addView(vizBar);

        // 3x2 Tabular Metric Grid
        metricGrid = new LinearLayout(this);
        metricGrid.setOrientation(LinearLayout.VERTICAL);
        metricGrid.setVisibility(View.GONE);
        LinearLayout.LayoutParams mglp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mglp.bottomMargin = dp(10);
        metricGrid.setLayoutParams(mglp);

        TextView[] refs = new TextView[6];
        LinearLayout rowA = new LinearLayout(this);
        rowA.setOrientation(LinearLayout.HORIZONTAL);
        rowA.addView(makeMetricCell("Distance", LiquidGlass.C_TEXT, refs, 0));
        rowA.addView(makeMetricCell("Moving", LiquidGlass.C_TEXT, refs, 1));
        rowA.addView(makeMetricCell("Avg HR", LiquidGlass.C_PINK, refs, 2));
        metricGrid.addView(rowA);

        LinearLayout rowB = new LinearLayout(this);
        rowB.setOrientation(LinearLayout.HORIZONTAL);
        rowB.setPadding(0, dp(8), 0, 0);
        rowB.addView(makeMetricCell("Elevation", LiquidGlass.C_ALPINE, refs, 3));
        rowB.addView(makeMetricCell("Avg Speed", LiquidGlass.C_TEXT, refs, 4));
        rowB.addView(makeMetricCell("Load", LiquidGlass.C_GREEN, refs, 5));
        metricGrid.addView(rowB);

        tvMetricDist = refs[0];
        tvMetricTime = refs[1];
        tvMetricHr = refs[2];
        tvMetricElev = refs[3];
        tvMetricSpeed = refs[4];
        tvMetricLoad = refs[5];
        cardPreview.addView(metricGrid);

        // Stacked Chart / Offline Route Map Container (Recessed Liquid Glass Well)
        FrameLayout vizFrame = new FrameLayout(this);
        vizFrame.setBackground(LiquidGlass.well(this, 16f));
        LinearLayout.LayoutParams vflp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(210));
        vflp.bottomMargin = dp(10);
        vizFrame.setLayoutParams(vflp);

        sparklineView = new HrSparklineView(this);
        vizFrame.addView(sparklineView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        routeMapView = new RideRouteMapView(this);
        routeMapView.setVisibility(View.GONE);
        vizFrame.addView(routeMapView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        cardPreview.addView(vizFrame);

        tvMetrics = new TextView(this);
        tvMetrics.setText("Pick a .fit file or sync XOSS to inspect elevation, route, and heart rate.");
        tvMetrics.setTextColor(LiquidGlass.C_SECONDARY);
        tvMetrics.setTextSize(13f);
        tvMetrics.setFontFeatureSettings("tnum");
        cardPreview.addView(tvMetrics);

        tvOffsetInfo = new TextView(this);
        tvOffsetInfo.setTextColor(LiquidGlass.C_TERTIARY);
        tvOffsetInfo.setTextSize(12f);
        tvOffsetInfo.setFontFeatureSettings("tnum");
        tvOffsetInfo.setPadding(0, dp(3), 0, dp(10));
        cardPreview.addView(tvOffsetInfo);

        // Clock Offset Segmented Control + One-Tap Auto-Align HR
        LinearLayout alignRow = new LinearLayout(this);
        alignRow.setOrientation(LinearLayout.HORIZONTAL);
        alignRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout segTrack = new LinearLayout(this);
        segTrack.setOrientation(LinearLayout.HORIZONTAL);
        segTrack.setBackground(LiquidGlass.well(this, 12f));
        segTrack.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stlp.rightMargin = dp(8);
        segTrack.setLayoutParams(stlp);

        String[] segLabels = {"−10s", "−1s", "Auto", "+1s", "+10s"};
        final long[] segDeltas = {-10L, -1L, 0L, 1L, 10L};
        for (int i = 0; i < segLabels.length; i++) {
            final long delta = segDeltas[i];
            TextView seg = new TextView(this);
            seg.setText(segLabels[i]);
            seg.setTextColor(LiquidGlass.C_TEXT);
            seg.setTextSize(12.5f);
            seg.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            seg.setFontFeatureSettings("tnum");
            seg.setGravity(Gravity.CENTER);
            seg.setPadding(dp(2), dp(8), dp(2), dp(8));
            seg.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LiquidGlass.attachPressPhysics(seg, false, reducedMotion);
            seg.setOnClickListener(v -> {
                if (delta == 0L) manualOffsetSec = 0L;
                else manualOffsetSec += delta;
                updateSegmentedOffsetVisual();
                recomputeMerge();
            });
            segOffsetButtons[i] = seg;
            segTrack.addView(seg);
        }
        updateSegmentedOffsetVisual();
        alignRow.addView(segTrack);

        btnAutoAlignHr = makeFrostedPill("Snap HR", false);
        setControlEnabled(btnAutoAlignHr, false);
        btnAutoAlignHr.setOnClickListener(v -> runAutoAlignOffset());
        alignRow.addView(btnAutoAlignHr);
        cardPreview.addView(alignRow);
        root.addView(cardPreview);

        // Ride Insights Surface (Weather, Repeat-Route PR, Best Splits, Peak HR, Decoupling, Climbs)
        insightsSectionWrap = new LinearLayout(this);
        insightsSectionWrap.setOrientation(LinearLayout.VERTICAL);
        insightsSectionWrap.setVisibility(View.GONE);

        LinearLayout insHdr = new LinearLayout(this);
        insHdr.setOrientation(LinearLayout.HORIZONTAL);
        insHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ihlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ihlp.topMargin = dp(22);
        ihlp.bottomMargin = dp(10);
        insHdr.setLayoutParams(ihlp);

        TextView tvInsTitle = new TextView(this);
        tvInsTitle.setText("Insights");
        tvInsTitle.setTextColor(LiquidGlass.C_TEXT);
        tvInsTitle.setTextSize(17.5f);
        tvInsTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvInsTitle.setLetterSpacing(-0.02f);
        tvInsTitle.setPadding(dp(4), 0, 0, 0);
        insHdr.addView(tvInsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvWeatherBadge = new TextView(this);
        tvWeatherBadge.setTextColor(LiquidGlass.C_ALPINE);
        tvWeatherBadge.setTextSize(11.5f);
        tvWeatherBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvWeatherBadge.setFontFeatureSettings("tnum");
        tvWeatherBadge.setBackground(LiquidGlass.frostedPill(this, 11f));
        tvWeatherBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        tvWeatherBadge.setSingleLine(true);
        tvWeatherBadge.setEllipsize(TextUtils.TruncateAt.END);
        tvWeatherBadge.setVisibility(View.GONE);
        insHdr.addView(tvWeatherBadge);
        insightsSectionWrap.addView(insHdr);

        LinearLayout cardInsights = makeGlassCard();
        cardInsights.setPadding(dp(14), dp(14), dp(14), dp(14));

        tvRoutePrBanner = new TextView(this);
        tvRoutePrBanner.setTextSize(12.5f);
        tvRoutePrBanner.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvRoutePrBanner.setFontFeatureSettings("tnum");
        tvRoutePrBanner.setPadding(dp(12), dp(8), dp(12), dp(8));
        tvRoutePrBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.bottomMargin = dp(10);
        tvRoutePrBanner.setLayoutParams(prlp);
        cardInsights.addView(tvRoutePrBanner);

        insightsBody = new LinearLayout(this);
        insightsBody.setOrientation(LinearLayout.VERTICAL);
        cardInsights.addView(insightsBody);

        insightsSectionWrap.addView(cardInsights);
        root.addView(insightsSectionWrap);

        // Sources Liquid Glass Card (with custom Frosted Bottom Sheet Session Selector — zero stock Spinner!)
        root.addView(makeSectionHeading("Sources", false));
        LinearLayout cardSources = makeGlassCard();

        LinearLayout fitMetaBox = new LinearLayout(this);
        fitMetaBox.setOrientation(LinearLayout.VERTICAL);
        fitMetaBox.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView tvFitLbl = new TextView(this);
        tvFitLbl.setText("Loaded FIT File");
        tvFitLbl.setTextColor(LiquidGlass.C_TEXT);
        tvFitLbl.setTextSize(15f);
        tvFitLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        fitMetaBox.addView(tvFitLbl);

        tvFitInfo = new TextView(this);
        tvFitInfo.setText("No .fit file loaded yet.");
        tvFitInfo.setTextColor(LiquidGlass.C_TERTIARY);
        tvFitInfo.setTextSize(12.5f);
        tvFitInfo.setLineSpacing(dp(2), 1.0f);
        tvFitInfo.setPadding(0, dp(3), 0, 0);
        fitMetaBox.addView(tvFitInfo);
        cardSources.addView(fitMetaBox);

        cardSources.addView(makeInsetDivider());

        LinearLayout hrBox = new LinearLayout(this);
        hrBox.setOrientation(LinearLayout.VERTICAL);
        hrBox.setPadding(dp(16), dp(14), dp(14), dp(12));

        LinearLayout hrHeader = new LinearLayout(this);
        hrHeader.setOrientation(LinearLayout.HORIZONTAL);
        hrHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvHrLabel = new TextView(this);
        tvHrLabel.setText("Watch 4S Heart Rate");
        tvHrLabel.setTextColor(LiquidGlass.C_TEXT);
        tvHrLabel.setTextSize(15f);
        tvHrLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        hrHeader.addView(tvHrLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnRefreshHr = makeFrostedPill("Refresh", false);
        btnRefreshHr.setOnClickListener(v -> {
            lastSessionsSignature = "";
            reloadSessions(true);
        });
        hrHeader.addView(btnRefreshHr);
        hrBox.addView(hrHeader);

        // Frosted Glass Session Selector Trigger (opens GlassBottomSheet picker)
        LinearLayout sessionPickerRow = new LinearLayout(this);
        sessionPickerRow.setOrientation(LinearLayout.HORIZONTAL);
        sessionPickerRow.setGravity(Gravity.CENTER_VERTICAL);
        sessionPickerRow.setBackground(LiquidGlass.well(this, 13f));
        sessionPickerRow.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        splp.topMargin = dp(10);
        sessionPickerRow.setLayoutParams(splp);
        LiquidGlass.attachPressPhysics(sessionPickerRow, false, reducedMotion);
        sessionPickerRow.setOnClickListener(v -> showHrSessionPickerSheet());

        tvSelectedHrSession = new TextView(this);
        tvSelectedHrSession.setText("No Watch 4S HR sessions yet");
        tvSelectedHrSession.setTextColor(LiquidGlass.C_TEXT);
        tvSelectedHrSession.setTextSize(13.5f);
        tvSelectedHrSession.setFontFeatureSettings("tnum");
        tvSelectedHrSession.setSingleLine(true);
        tvSelectedHrSession.setEllipsize(TextUtils.TruncateAt.END);
        sessionPickerRow.addView(tvSelectedHrSession, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvChev = new TextView(this);
        tvChev.setText("▾");
        tvChev.setTextColor(LiquidGlass.C_SECONDARY);
        tvChev.setTextSize(14f);
        tvChev.setPadding(dp(8), 0, 0, 0);
        sessionPickerRow.addView(tvChev);
        hrBox.addView(sessionPickerRow);

        tvSessionInfo = new TextView(this);
        tvSessionInfo.setTextColor(LiquidGlass.C_TERTIARY);
        tvSessionInfo.setTextSize(12f);
        tvSessionInfo.setFontFeatureSettings("tnum");
        tvSessionInfo.setPadding(dp(2), dp(8), dp(2), dp(2));
        hrBox.addView(tvSessionInfo);
        cardSources.addView(hrBox);

        cardSources.addView(makeInsetDivider());

        LinearLayout hrLinks = new LinearLayout(this);
        hrLinks.setOrientation(LinearLayout.HORIZONTAL);
        hrLinks.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnOpenHaylou = makeTextAction("Open Haylou Fun", LiquidGlass.C_TEXT);
        btnOpenHaylou.setOnClickListener(v -> {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.yingsheng.hayloufun");
            if (launch != null) startActivity(launch);
            else Toast.makeText(MainActivity.this, "Haylou Fun is not installed", Toast.LENGTH_SHORT).show();
        });
        hrLinks.addView(btnOpenHaylou, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(LiquidGlass.C_DIVIDER);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        hrLinks.addView(vDiv, vdlp);

        TextView btnRestore = makeTextAction("Restore Backup", LiquidGlass.C_TERTIARY);
        btnRestore.setOnClickListener(v -> openBackupPicker());
        hrLinks.addView(btnRestore, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardSources.addView(hrLinks);
        root.addView(cardSources);

        btnQuickUploadRide = makeCoralPill("Upload to Strava (Free)", true);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.topMargin = dp(18);
        btnQuickUploadRide.setLayoutParams(qlp);
        setControlEnabled(btnQuickUploadRide, false);
        btnQuickUploadRide.setOnClickListener(v -> onUploadStravaClicked());
        root.addView(btnQuickUploadRide);

        return sv;
    }

    private TextView makeMiniSegment(String label, boolean active) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(active ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setPadding(dp(14), dp(6), dp(14), dp(6));
        tv.setSelected(active);
        if (active) tv.setBackground(LiquidGlass.activeChip(this, 9f));
        LiquidGlass.attachPressPhysics(tv, false, reducedMotion);
        return tv;
    }

    private void setRideVisualMode(boolean showRoute) {
        showingRouteMap = showRoute;
        if (sparklineView != null) sparklineView.setVisibility(showRoute ? View.GONE : View.VISIBLE);
        if (routeMapView != null) routeMapView.setVisibility(showRoute ? View.VISIBLE : View.GONE);
        if (btnRouteColorMode != null) btnRouteColorMode.setVisibility(showRoute ? View.VISIBLE : View.GONE);
        if (segChartTab != null && segRouteTab != null) {
            segChartTab.setSelected(!showRoute);
            segRouteTab.setSelected(showRoute);
            segChartTab.setBackground(showRoute ? null : LiquidGlass.activeChip(this, 9f));
            segChartTab.setTextColor(showRoute ? LiquidGlass.C_TERTIARY : LiquidGlass.C_TEXT);
            segRouteTab.setBackground(showRoute ? LiquidGlass.activeChip(this, 9f) : null);
            segRouteTab.setTextColor(showRoute ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
        }
    }

    // ── Tab 2: Cloud (Weekly/Monthly Totals, CTL/ATL/TSB, Smart Titles, Privacy) ─

    private View buildCloudTab() {
        ScrollView sv = makeTabScrollContainer(SUB_CLOUD, false);
        LinearLayout root = tabRoots[SUB_CLOUD];

        root.addView(makePageHeader("Cloud", null, null));

        // 1. Weekly / Monthly Training Summary + Intervals.icu CTL/ATL/TSB
        LinearLayout trHdr = new LinearLayout(this);
        trHdr.setOrientation(LinearLayout.HORIZONTAL);
        trHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams thlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        thlp.topMargin = dp(2);
        thlp.bottomMargin = dp(10);
        trHdr.setLayoutParams(thlp);

        TextView tvTrTitle = new TextView(this);
        tvTrTitle.setText("Training");
        tvTrTitle.setTextColor(LiquidGlass.C_TEXT);
        tvTrTitle.setTextSize(17.5f);
        tvTrTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTrTitle.setPadding(dp(4), 0, 0, 0);
        trHdr.addView(tvTrTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout periodSeg = new LinearLayout(this);
        periodSeg.setOrientation(LinearLayout.HORIZONTAL);
        periodSeg.setBackground(LiquidGlass.well(this, 12f));
        periodSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        segTrain7d = makeMiniSegment("7 Days", true);
        segTrain30d = makeMiniSegment("30 Days", false);
        segTrain7d.setOnClickListener(v -> { trainingMonthMode = false; updateTrainingPeriodTabs(); refreshTrainingSummary(); });
        segTrain30d.setOnClickListener(v -> { trainingMonthMode = true; updateTrainingPeriodTabs(); refreshTrainingSummary(); });
        periodSeg.addView(segTrain7d);
        periodSeg.addView(segTrain30d);
        trHdr.addView(periodSeg);
        root.addView(trHdr);

        LinearLayout cardTrain = makeGlassCard();
        cardTrain.setPadding(dp(14), dp(14), dp(14), dp(14));

        TextView[] trRefs = new TextView[4];
        LinearLayout trStatsRow = new LinearLayout(this);
        trStatsRow.setOrientation(LinearLayout.HORIZONTAL);
        trStatsRow.addView(makeMetricCell("Distance", LiquidGlass.C_TEXT, trRefs, 0));
        trStatsRow.addView(makeMetricCell("Hours", LiquidGlass.C_TEXT, trRefs, 1));
        trStatsRow.addView(makeMetricCell("Ascent", LiquidGlass.C_ALPINE, trRefs, 2));
        trStatsRow.addView(makeMetricCell("TRIMP", LiquidGlass.C_GREEN, trRefs, 3));
        tvTrainKm = trRefs[0];
        tvTrainTime = trRefs[1];
        tvTrainAscent = trRefs[2];
        tvTrainTrimp = trRefs[3];
        cardTrain.addView(trStatsRow);

        weeklyBarsView = new WeeklyBarsView(this);
        LinearLayout.LayoutParams wblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wblp.topMargin = dp(8);
        weeklyBarsView.setLayoutParams(wblp);
        cardTrain.addView(weeklyBarsView);

        // Live Intervals.icu CTL / ATL / TSB Fitness Strip (visible when Intervals.icu connected)
        wellnessRow = new LinearLayout(this);
        wellnessRow.setOrientation(LinearLayout.HORIZONTAL);
        wellnessRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams welp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        welp.topMargin = dp(10);
        wellnessRow.setLayoutParams(welp);

        TextView[] wRefs = new TextView[3];
        wellnessRow.addView(makeWellnessChip("Fitness CTL", LiquidGlass.C_ALPINE, wRefs, 0));
        wellnessRow.addView(makeWellnessChip("Fatigue ATL", LiquidGlass.C_PINK, wRefs, 1));
        wellnessRow.addView(makeWellnessChip("Form TSB", LiquidGlass.C_GREEN, wRefs, 2));
        tvCtlVal = wRefs[0];
        tvAtlVal = wRefs[1];
        tvTsbVal = wRefs[2];
        cardTrain.addView(wellnessRow);
        root.addView(cardTrain);

        // 2. Strava Export Surface with One-Tap Smart Ride Title Chips
        root.addView(makeSectionHeading("Strava", false));
        LinearLayout cardStrava = makeGlassCard();

        LinearLayout ctaBox = new LinearLayout(this);
        ctaBox.setOrientation(LinearLayout.VERTICAL);
        ctaBox.setPadding(dp(16), dp(14), dp(16), dp(14));

        etRideTitle = new EditText(this);
        etRideTitle.setHint("Ride title (optional)");
        etRideTitle.setHintTextColor(LiquidGlass.C_TERTIARY);
        etRideTitle.setTextColor(LiquidGlass.C_TEXT);
        etRideTitle.setTextSize(14.5f);
        etRideTitle.setSingleLine(true);
        etRideTitle.setBackground(LiquidGlass.well(this, 13f));
        etRideTitle.setPadding(dp(14), dp(11), dp(14), dp(11));
        etRideTitle.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) userEditedTitle = true;
        });
        ctaBox.addView(etRideTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // One-Tap Smart Title Preset Chips (locks out parent tab pager while scrolling chips horizontally)
        HorizontalScrollView chipScroll = new HorizontalScrollView(this) {
            @Override
            public boolean onInterceptTouchEvent(android.view.MotionEvent ev) {
                if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return super.onInterceptTouchEvent(ev);
            }
        };
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cslp.topMargin = dp(9);
        cslp.bottomMargin = dp(13);
        chipScroll.setLayoutParams(cslp);

        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] presets = {"Auto", "Zone 2", "Commute", "Climb", "Intervals", "Group Ride"};
        for (int i = 0; i < presets.length; i++) {
            final String preset = presets[i];
            TextView chip = makeFrostedPill(preset, false);
            chip.setTextSize(12f);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            chip.setMinHeight(dp(30));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) clp.leftMargin = dp(7);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> applyTitlePreset(preset));
            chipRow.addView(chip);
        }
        chipScroll.addView(chipRow);
        ctaBox.addView(chipScroll);

        btnUploadStrava = makeCoralPill("Upload to Strava (Free)", true);
        setControlEnabled(btnUploadStrava, false);
        btnUploadStrava.setOnClickListener(v -> onUploadStravaClicked());
        ctaBox.addView(btnUploadStrava);

        btnViewStrava = makeBasePill("Open Uploaded Ride on Strava", Color.parseColor("#04120C"), true);
        btnViewStrava.setBackground(LiquidGlass.tintedGlass(this,
                Color.parseColor("#4ADE80"), Color.parseColor("#22C55E"), Color.parseColor("#80FFFFFF"), 17f));
        btnViewStrava.setVisibility(View.GONE);
        LinearLayout.LayoutParams vslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vslp.topMargin = dp(10);
        btnViewStrava.setLayoutParams(vslp);
        btnViewStrava.setOnClickListener(v -> {
            if (lastUploadedActivityId > 0L) {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://www.strava.com/activities/" + lastUploadedActivityId)));
            }
        });
        ctaBox.addView(btnViewStrava);
        cardStrava.addView(ctaBox);

        cardStrava.addView(makeInsetDivider());

        LinearLayout autoUpRow = new LinearLayout(this);
        autoUpRow.setOrientation(LinearLayout.HORIZONTAL);
        autoUpRow.setGravity(Gravity.CENTER_VERTICAL);
        autoUpRow.setPadding(dp(16), dp(13), dp(14), dp(13));

        LinearLayout autoUpCol = new LinearLayout(this);
        autoUpCol.setOrientation(LinearLayout.VERTICAL);
        autoUpCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoUpCol.setPadding(0, 0, dp(10), 0);

        TextView tvAuTitle = new TextView(this);
        tvAuTitle.setText("Auto-Open Uploader on Share");
        tvAuTitle.setTextColor(LiquidGlass.C_TEXT);
        tvAuTitle.setTextSize(15f);
        autoUpCol.addView(tvAuTitle);

        TextView tvAuSub = new TextView(this);
        tvAuSub.setText("Opens Strava Web when HR overlap ≥ 70%");
        tvAuSub.setTextColor(LiquidGlass.C_TERTIARY);
        tvAuSub.setTextSize(12f);
        tvAuSub.setPadding(0, dp(2), 0, 0);
        autoUpCol.addView(tvAuSub);
        autoUpRow.addView(autoUpCol);

        Switch swAutoUpload = new Switch(this);
        swAutoUpload.setContentDescription(tvAuTitle.getText());
        swAutoUpload.setChecked(isAutoUploadEnabled());
        swAutoUpload.setOnCheckedChangeListener((buttonView, isChecked) -> {
            buttonView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(K_AUTO_UPLOAD, isChecked).apply();
        });
        autoUpRow.addView(swAutoUpload);
        cardStrava.addView(autoUpRow);

        cardStrava.addView(makeInsetDivider());

        LinearLayout extraRow = new LinearLayout(this);
        extraRow.setOrientation(LinearLayout.HORIZONTAL);
        extraRow.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnWebUpload = makeTextAction("Open in Chrome", LiquidGlass.C_SECONDARY);
        btnWebUpload.setOnClickListener(v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/upload/select"))));
        extraRow.addView(btnWebUpload, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(LiquidGlass.C_DIVIDER);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        extraRow.addView(vDiv, vdlp);

        TextView btnApiOpt = makeTextAction("Strava API (Paid)", LiquidGlass.C_TERTIARY);
        btnApiOpt.setOnClickListener(v -> showStravaSetupSheet());
        extraRow.addView(btnApiOpt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardStrava.addView(extraRow);
        root.addView(cardStrava);

        // 3. Intervals.icu Free Cloud Surface
        root.addView(makeSectionHeading("Intervals.icu", false));
        LinearLayout cardIcu = makeGlassCard();

        LinearLayout icuRow = new LinearLayout(this);
        icuRow.setOrientation(LinearLayout.HORIZONTAL);
        icuRow.setGravity(Gravity.CENTER_VERTICAL);
        icuRow.setPadding(dp(16), dp(15), dp(14), dp(15));

        LinearLayout icuCol = new LinearLayout(this);
        icuCol.setOrientation(LinearLayout.VERTICAL);
        icuCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        icuCol.setPadding(0, 0, dp(8), 0);

        TextView tvIcuTitle = new TextView(this);
        tvIcuTitle.setText("Free Analytics & Backup");
        tvIcuTitle.setTextColor(LiquidGlass.C_TEXT);
        tvIcuTitle.setTextSize(15f);
        icuCol.addView(tvIcuTitle);

        tvIntervalsStatus = new TextView(this);
        tvIntervalsStatus.setTextColor(LiquidGlass.C_TERTIARY);
        tvIntervalsStatus.setTextSize(12f);
        tvIntervalsStatus.setPadding(0, dp(2), 0, 0);
        icuCol.addView(tvIntervalsStatus);
        icuRow.addView(icuCol);

        TextView btnIcuSetup = makeFrostedPill("Setup", false);
        btnIcuSetup.setOnClickListener(v -> showIntervalsSetupSheet());
        icuRow.addView(btnIcuSetup);

        btnUploadIntervals = makeWhitePill("Upload", false);
        setControlEnabled(btnUploadIntervals, false);
        LinearLayout.LayoutParams uilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uilp.leftMargin = dp(8);
        btnUploadIntervals.setLayoutParams(uilp);
        btnUploadIntervals.setOnClickListener(v -> onUploadIntervalsClicked());
        icuRow.addView(btnUploadIntervals);
        cardIcu.addView(icuRow);
        root.addView(cardIcu);

        // 4. Bike Maintenance & Component Odometer Surface
        LinearLayout maintHdr = new LinearLayout(this);
        maintHdr.setOrientation(LinearLayout.HORIZONTAL);
        maintHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mhlp.topMargin = dp(22);
        mhlp.bottomMargin = dp(10);
        maintHdr.setLayoutParams(mhlp);

        TextView tvMaintTitle = new TextView(this);
        tvMaintTitle.setText("Bike Maintenance");
        tvMaintTitle.setTextColor(LiquidGlass.C_TEXT);
        tvMaintTitle.setTextSize(17.5f);
        tvMaintTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvMaintTitle.setLetterSpacing(-0.02f);
        tvMaintTitle.setPadding(dp(4), 0, 0, 0);
        maintHdr.addView(tvMaintTitle);

        tvMaintDueBadge = new TextView(this);
        tvMaintDueBadge.setTextColor(Color.WHITE);
        tvMaintDueBadge.setTextSize(10.5f);
        tvMaintDueBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvMaintDueBadge.setBackground(LiquidGlass.coralGradient(this, 9f));
        tvMaintDueBadge.setPadding(dp(7), dp(2), dp(7), dp(2));
        tvMaintDueBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dblp.leftMargin = dp(8);
        tvMaintDueBadge.setLayoutParams(dblp);
        maintHdr.addView(tvMaintDueBadge);

        View mSpacer = new View(this);
        maintHdr.addView(mSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnManageMaint = makeFrostedPill("Manage", false);
        btnManageMaint.setOnClickListener(v -> showMaintenanceSheet());
        maintHdr.addView(btnManageMaint);
        root.addView(maintHdr);

        maintenanceCard = makeGlassCard();
        root.addView(maintenanceCard);

        // 5. Privacy & Local Archive Surface
        root.addView(makeSectionHeading("Privacy & Archive", false));
        LinearLayout cardLocal = makeGlassCard();

        // Home Privacy Crop row
        LinearLayout privRow = new LinearLayout(this);
        privRow.setOrientation(LinearLayout.HORIZONTAL);
        privRow.setGravity(Gravity.CENTER_VERTICAL);
        privRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout privCol = new LinearLayout(this);
        privCol.setOrientation(LinearLayout.VERTICAL);
        privCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        privCol.setPadding(0, 0, dp(8), 0);

        TextView tvPrivTitle = new TextView(this);
        tvPrivTitle.setText("Home Privacy Crop");
        tvPrivTitle.setTextColor(LiquidGlass.C_TEXT);
        tvPrivTitle.setTextSize(15f);
        privCol.addView(tvPrivTitle);

        tvPrivacyStatus = new TextView(this);
        tvPrivacyStatus.setTextColor(LiquidGlass.C_TERTIARY);
        tvPrivacyStatus.setTextSize(12f);
        tvPrivacyStatus.setPadding(0, dp(2), 0, 0);
        privCol.addView(tvPrivacyStatus);
        privRow.addView(privCol);

        TextView btnPrivCfg = makeFrostedPill("Configure", false);
        btnPrivCfg.setOnClickListener(v -> showPrivacyCropSheet());
        privRow.addView(btnPrivCfg);
        cardLocal.addView(privRow);

        cardLocal.addView(makeInsetDivider());

        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        saveRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout saveCol = new LinearLayout(this);
        saveCol.setOrientation(LinearLayout.VERTICAL);
        saveCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvSaveTitle = new TextView(this);
        tvSaveTitle.setText("Save Merged .fit");
        tvSaveTitle.setTextColor(LiquidGlass.C_TEXT);
        tvSaveTitle.setTextSize(15f);
        saveCol.addView(tvSaveTitle);

        TextView tvSaveSub = new TextView(this);
        tvSaveSub.setText("Downloads/XOSS_Merged/");
        tvSaveSub.setTextColor(LiquidGlass.C_TERTIARY);
        tvSaveSub.setTextSize(12f);
        tvSaveSub.setPadding(0, dp(2), 0, 0);
        saveCol.addView(tvSaveSub);
        saveRow.addView(saveCol);

        btnSaveLocal = makeFrostedPill("Save", false);
        setControlEnabled(btnSaveLocal, false);
        btnSaveLocal.setOnClickListener(v -> onSaveLocalClicked());
        saveRow.addView(btnSaveLocal);
        cardLocal.addView(saveRow);

        cardLocal.addView(makeInsetDivider());

        LinearLayout restRow = new LinearLayout(this);
        restRow.setOrientation(LinearLayout.HORIZONTAL);
        restRow.setGravity(Gravity.CENTER_VERTICAL);
        restRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout restCol = new LinearLayout(this);
        restCol.setOrientation(LinearLayout.VERTICAL);
        restCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvRestTitle = new TextView(this);
        tvRestTitle.setText("Restore HR Backup");
        tvRestTitle.setTextColor(LiquidGlass.C_TEXT);
        tvRestTitle.setTextSize(15f);
        restCol.addView(tvRestTitle);

        TextView tvRestSub = new TextView(this);
        tvRestSub.setText("Downloads/XOSS_Merged/hr_backups/");
        tvRestSub.setTextColor(LiquidGlass.C_TERTIARY);
        tvRestSub.setTextSize(12f);
        tvRestSub.setPadding(0, dp(2), 0, 0);
        restCol.addView(tvRestSub);
        restRow.addView(restCol);

        TextView btnRest = makeFrostedPill("Restore", false);
        btnRest.setOnClickListener(v -> openBackupPicker());
        restRow.addView(btnRest);
        cardLocal.addView(restRow);
        root.addView(cardLocal);

        return sv;
    }

    private LinearLayout makeWellnessChip(String label, int valColor, TextView[] out, int idx) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(LiquidGlass.well(this, 13f));
        box.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx > 0) lp.leftMargin = dp(8);
        box.setLayoutParams(lp);

        TextView tvL = new TextView(this);
        tvL.setText(label);
        tvL.setTextColor(LiquidGlass.C_TERTIARY);
        tvL.setTextSize(10.5f);
        box.addView(tvL);

        TextView tvV = new TextView(this);
        tvV.setText("—");
        tvV.setTextColor(valColor);
        tvV.setTextSize(16f);
        tvV.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvV.setFontFeatureSettings("tnum");
        tvV.setPadding(0, dp(2), 0, 0);
        box.addView(tvV);

        out[idx] = tvV;
        return box;
    }

    private void updateTrainingPeriodTabs() {
        if (segTrain7d == null || segTrain30d == null) return;
        segTrain7d.setSelected(!trainingMonthMode);
        segTrain30d.setSelected(trainingMonthMode);
        segTrain7d.setBackground(trainingMonthMode ? null : LiquidGlass.activeChip(this, 9f));
        segTrain7d.setTextColor(trainingMonthMode ? LiquidGlass.C_TERTIARY : LiquidGlass.C_TEXT);
        segTrain30d.setBackground(trainingMonthMode ? LiquidGlass.activeChip(this, 9f) : null);
        segTrain30d.setTextColor(trainingMonthMode ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
    }

    // ── Frosted Bottom Sheet Factory & All Modal Flows ────────────────────────

    private GlassBottomSheet openSheet(String title, String subtitle) {
        if (activeSheet != null && activeSheet.isShowing()) {
            activeSheet.dismiss();
        }
        GlassBottomSheet sheet = new GlassBottomSheet(
                this, rootHost, mainContentLayer, title, subtitle, reducedMotion);
        activeSheet = sheet;
        sheet.setOnDismissListener(() -> {
            if (activeSheet == sheet) activeSheet = null;
        });
        return sheet;
    }

    private void showHrSessionPickerSheet() {
        GlassBottomSheet sheet = openSheet("Watch 4S Heart Rate",
                hrSessions.isEmpty() ? "Record Spinning on Watch 4S and sync Haylou Fun" : hrSessions.size() + " saved workout session(s)");
        LinearLayout box = sheet.getContentContainer();

        if (hrSessions.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No Watch 4S HR sessions saved yet. Open Haylou Fun to sync your watch, or restore a JSON backup.");
            empty.setTextColor(LiquidGlass.C_SECONDARY);
            empty.setTextSize(14f);
            empty.setPadding(dp(4), dp(8), dp(4), dp(16));
            box.addView(empty);
        } else {
            LinearLayout listCard = makeGlassCard();
            for (int i = 0; i < hrSessions.size(); i++) {
                final int idx = i;
                HrAligner.HrSession s = hrSessions.get(i);
                if (i > 0) listCard.addView(makeInsetDivider());

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(13), dp(16), dp(13));
                LiquidGlass.attachPressPhysics(row, false, reducedMotion);
                row.setOnClickListener(v -> {
                    selectedSessionIdx = idx;
                    manualOffsetSec = 0L;
                    updateSegmentedOffsetVisual();
                    updateSelectedSessionDetails();
                    recomputeMerge();
                    sheet.dismiss();
                });

                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView t1 = new TextView(this);
                t1.setText(fmtDateTime.format(new Date(s.startTimeMs)) + " · " + s.sportTypeName());
                t1.setTextColor(LiquidGlass.C_TEXT);
                t1.setTextSize(14.5f);
                t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                col.addView(t1);

                TextView t2 = new TextView(this);
                t2.setText(String.format(Locale.US, "Avg %d bpm · %d–%d bpm · %d pts",
                        s.avgValidBpm(), s.minValidBpm(), s.maxValidBpm(), s.validSampleCount()));
                t2.setTextColor(LiquidGlass.C_TERTIARY);
                t2.setTextSize(12f);
                t2.setFontFeatureSettings("tnum");
                t2.setPadding(0, dp(2), 0, 0);
                col.addView(t2);
                row.addView(col);

                if (idx == selectedSessionIdx) {
                    TextView chk = new TextView(this);
                    chk.setText("✓");
                    chk.setTextColor(LiquidGlass.C_GREEN);
                    chk.setTextSize(17f);
                    chk.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    row.addView(chk);
                }
                listCard.addView(row);
            }
            box.addView(listCard);
        }
        sheet.show();
    }

    private void showShareCardSheet() {
        if (currentFitSummary == null) return;
        GlassBottomSheet sheet = openSheet("Share Ride Card", "High-res 1080×1350 PNG via Share Sheet");
        LinearLayout box = sheet.getContentContainer();

        TextView desc = new TextView(this);
        desc.setText("Choose Dark Liquid Glass for chat/feeds or Transparent Sticker to drop directly over a ride photo in Stories.");
        desc.setTextColor(LiquidGlass.C_SECONDARY);
        desc.setTextSize(13.5f);
        desc.setPadding(dp(4), 0, dp(4), dp(16));
        box.addView(desc);

        TextView btnGlass = makeCoralPill("Dark Liquid Glass Card", true);
        btnGlass.setOnClickListener(v -> {
            sheet.dismiss();
            exportAndShareCard(false);
        });
        box.addView(btnGlass);

        TextView btnSticker = makeWhitePill("Transparent Story Sticker", true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        btnSticker.setLayoutParams(slp);
        btnSticker.setOnClickListener(v -> {
            sheet.dismiss();
            exportAndShareCard(true);
        });
        box.addView(btnSticker);

        sheet.show();
    }

    private void exportAndShareCard(final boolean transparentSticker) {
        if (currentFitSummary == null) return;
        final FitHrInjector.FitSummary sum = currentFitSummary;
        final FitHrInjector.MergeResult mr = currentMerge;
        final String title = etRideTitle != null && etRideTitle.getText() != null
                ? etRideTitle.getText().toString().trim() : "";
        final int avg = mr != null ? mr.avgBpm : sum.nativeAvgBpm;
        final int max = mr != null ? mr.maxBpm : sum.nativeMaxBpm;
        final int[] hrSpark = mr != null ? mr.sparklineBpm : sum.nativeHrSparklineBpm;
        final int[] routeHr = mr != null ? mr.routeMergedHr : sum.routeNativeHr;
        final FitHrInjector.RideAnalytics an = mr != null ? mr.analytics : sum.nativeAnalytics;
        final WeatherProtocol.RideWeather weatherSnap = currentWeather;

        showStatus("Rendering ride card...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                final Uri uri = RideCardExporter.exportRideCard(
                        MainActivity.this, title, sum, avg, max, hrSpark, routeHr, an, weatherSnap, transparentSticker);
                runOnUiThread(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("image/png");
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Share Ride Card"));
                    showStatus("Ride card ready to share.", LiquidGlass.C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Card export failed: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    private void showAllRecentRidesSheet() {
        List<RideArchiveStore.RideRecord> all = RideArchiveStore.loadAll(this);
        GlassBottomSheet sheet = openSheet("Recent Rides", all.size() + " archived ride(s)");
        LinearLayout box = sheet.getContentContainer();

        LinearLayout listCard = makeGlassCard();
        for (int i = 0; i < all.size(); i++) {
            if (i > 0) listCard.addView(makeInsetDivider());
            listCard.addView(buildRecentRideRow(all.get(i), sheet));
        }
        box.addView(listCard);
        sheet.show();
    }

    private void showSkipOldRidesSheet() {
        GlassBottomSheet sheet = openSheet("Skip Old Rides on XOSS?",
                "Marks existing rides on your head unit as already synced");
        LinearLayout box = sheet.getContentContainer();

        TextView msg = new TextView(this);
        msg.setText("Clears pending files and updates your XOSS baseline to right now. Only new rides recorded after now will sync automatically.");
        msg.setTextColor(LiquidGlass.C_SECONDARY);
        msg.setTextSize(14f);
        msg.setPadding(dp(4), 0, dp(4), dp(18));
        box.addView(msg);

        TextView btnConfirm = makeCoralPill("Skip Old Rides", true);
        btnConfirm.setOnClickListener(v -> {
            int cleared = XossSyncStore.clearPendingFits(MainActivity.this);
            File latestReady = XossSyncStore.getLatestReadyFit(MainActivity.this);
            if (latestReady != null) {
                XossSyncStore.markUploadedReadyFile(MainActivity.this, latestReady.getName());
            }
            XossSyncStore.resetBaselineToNow(MainActivity.this);
            XossSyncStore.setLastStatus(MainActivity.this,
                    "Cleared " + cleared + " cached ride(s). Existing XOSS rides will be skipped.", false);
            refreshXossBleCard();
            if (XossSyncStore.isPaired(MainActivity.this)
                    && XossBleSyncService.hasBlePermissions(MainActivity.this)) {
                XossBleSyncService.requestSync(MainActivity.this, false);
            }
            sheet.dismiss();
        });
        box.addView(btnConfirm);
        sheet.show();
    }

    private void showPrivacyCropSheet() {
        GlassBottomSheet sheet = openSheet("Home Privacy Crop",
                "Trims start & end GPS points on export without altering originals");
        LinearLayout box = sheet.getContentContainer();

        LinearLayout card = makeGlassCard();
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        toggleRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        TextView tvEn = new TextView(this);
        tvEn.setText("Enable Privacy Crop");
        tvEn.setTextColor(LiquidGlass.C_TEXT);
        tvEn.setTextSize(15f);
        tvEn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        toggleRow.addView(tvEn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Switch sw = new Switch(this);
        sw.setContentDescription(tvEn.getText());
        sw.setChecked(PrivacyCropStore.isEnabled(this));
        sw.setOnCheckedChangeListener((b, c) -> {
            b.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            PrivacyCropStore.setEnabled(MainActivity.this, c);
            refreshPrivacyCard();
        });
        toggleRow.addView(sw);
        card.addView(toggleRow);

        card.addView(makeInsetDivider());

        // Home point info + 1-tap "Use Current Ride Start"
        LinearLayout homeRow = new LinearLayout(this);
        homeRow.setOrientation(LinearLayout.VERTICAL);
        homeRow.setPadding(dp(16), dp(14), dp(16), dp(14));

        final TextView tvHomeVal = new TextView(this);
        tvHomeVal.setText("Home point: " + PrivacyCropStore.formatHomeCoords(this));
        tvHomeVal.setTextColor(LiquidGlass.C_SECONDARY);
        tvHomeVal.setTextSize(13f);
        tvHomeVal.setFontFeatureSettings("tnum");
        homeRow.addView(tvHomeVal);

        LinearLayout homeBtns = new LinearLayout(this);
        homeBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams hblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hblp.topMargin = dp(10);
        homeBtns.setLayoutParams(hblp);

        TextView btnSetFromRide = makeWhitePill("Use Loaded Ride Start", false);
        boolean hasRideGps = currentFitSummary != null && !Double.isNaN(currentFitSummary.startLatDeg);
        setControlEnabled(btnSetFromRide, hasRideGps);
        btnSetFromRide.setOnClickListener(v -> {
            if (currentFitSummary != null && !Double.isNaN(currentFitSummary.startLatDeg)) {
                PrivacyCropStore.saveHomeLocation(MainActivity.this,
                        currentFitSummary.startLatDeg, currentFitSummary.startLonDeg);
                PrivacyCropStore.setEnabled(MainActivity.this, true);
                sw.setChecked(true);
                tvHomeVal.setText("Home point: " + PrivacyCropStore.formatHomeCoords(MainActivity.this));
                refreshPrivacyCard();
                showStatus("Saved home privacy zone from ride start.", LiquidGlass.C_GREEN);
            }
        });
        homeBtns.addView(btnSetFromRide, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClearHome = makeFrostedPill("Clear", false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(8);
        btnClearHome.setLayoutParams(clp);
        btnClearHome.setOnClickListener(v -> {
            PrivacyCropStore.clearHomeLocation(MainActivity.this);
            tvHomeVal.setText("Home point: Not set");
            refreshPrivacyCard();
        });
        homeBtns.addView(btnClearHome);
        homeRow.addView(homeBtns);
        card.addView(homeRow);

        card.addView(makeInsetDivider());

        // Radius chips: 200m | 350m | 500m
        LinearLayout radBox = new LinearLayout(this);
        radBox.setOrientation(LinearLayout.VERTICAL);
        radBox.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView tvRad = new TextView(this);
        tvRad.setText("Home Radius");
        tvRad.setTextColor(LiquidGlass.C_TERTIARY);
        tvRad.setTextSize(12f);
        radBox.addView(tvRad);

        final int[] radOptions = {200, 350, 500};
        final TextView[] radViews = new TextView[radOptions.length];
        LinearLayout radTrack = new LinearLayout(this);
        radTrack.setOrientation(LinearLayout.HORIZONTAL);
        radTrack.setBackground(LiquidGlass.well(this, 12f));
        radTrack.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams rtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rtlp.topMargin = dp(8);
        radTrack.setLayoutParams(rtlp);
        int curRad = PrivacyCropStore.getRadiusMeters(this);
        for (int i = 0; i < radOptions.length; i++) {
            final int rv = radOptions[i];
            TextView tv = makeMiniSegment(rv + "m", Math.abs(curRad - rv) <= 60);
            tv.setGravity(Gravity.CENTER);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tv.setOnClickListener(v -> {
                PrivacyCropStore.setRadiusMeters(MainActivity.this, rv);
                for (int j = 0; j < radViews.length; j++) {
                    boolean sel = (radOptions[j] == rv);
                    radViews[j].setSelected(sel);
                    radViews[j].setBackground(sel ? LiquidGlass.activeChip(MainActivity.this, 9f) : null);
                    radViews[j].setTextColor(sel ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
                }
                refreshPrivacyCard();
            });
            radViews[i] = tv;
            radTrack.addView(tv);
        }
        radBox.addView(radTrack);
        card.addView(radBox);

        card.addView(makeInsetDivider());

        // Start/End Time Trim chips: 0s | 30s | 60s
        LinearLayout trimBox = new LinearLayout(this);
        trimBox.setOrientation(LinearLayout.VERTICAL);
        trimBox.setPadding(dp(16), dp(12), dp(16), dp(14));
        TextView tvTr = new TextView(this);
        tvTr.setText("Start & End Time Trim");
        tvTr.setTextColor(LiquidGlass.C_TERTIARY);
        tvTr.setTextSize(12f);
        trimBox.addView(tvTr);

        final int[] trimOptions = {0, 30, 60};
        final TextView[] trimViews = new TextView[trimOptions.length];
        LinearLayout trimTrack = new LinearLayout(this);
        trimTrack.setOrientation(LinearLayout.HORIZONTAL);
        trimTrack.setBackground(LiquidGlass.well(this, 12f));
        trimTrack.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttlp.topMargin = dp(8);
        trimTrack.setLayoutParams(ttlp);
        int curTrim = PrivacyCropStore.getTrimSeconds(this);
        for (int i = 0; i < trimOptions.length; i++) {
            final int tvSec = trimOptions[i];
            TextView tv = makeMiniSegment(tvSec == 0 ? "Off" : (tvSec + "s"), curTrim == tvSec);
            tv.setGravity(Gravity.CENTER);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tv.setOnClickListener(v -> {
                PrivacyCropStore.setTrimSeconds(MainActivity.this, tvSec);
                for (int j = 0; j < trimViews.length; j++) {
                    boolean sel = (trimOptions[j] == tvSec);
                    trimViews[j].setSelected(sel);
                    trimViews[j].setBackground(sel ? LiquidGlass.activeChip(MainActivity.this, 9f) : null);
                    trimViews[j].setTextColor(sel ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
                }
                refreshPrivacyCard();
            });
            trimViews[i] = tv;
            trimTrack.addView(tv);
        }
        trimBox.addView(trimTrack);
        card.addView(trimBox);

        box.addView(card);
        sheet.show();
    }

    private EditText makeSheetInput(String hint, String value, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(LiquidGlass.C_TERTIARY);
        et.setTextColor(LiquidGlass.C_TEXT);
        et.setTextSize(14.5f);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setText(value);
        et.setBackground(LiquidGlass.well(this, 13f));
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
        return et;
    }

    private void showIntervalsSetupSheet() {
        GlassBottomSheet sheet = openSheet("Intervals.icu & HR Zones",
                "$0 cloud analytics, Fitness CTL/ATL/TSB & .fit archive");
        LinearLayout box = sheet.getContentContainer();

        TextView help = new TextView(this);
        help.setText("1. Sign in free at intervals.icu\n2. Open Settings → Developer Settings → API Key\n3. Paste your key below and tap Save & Verify.");
        help.setTextColor(LiquidGlass.C_SECONDARY);
        help.setTextSize(13f);
        help.setLineSpacing(dp(3), 1.0f);
        help.setPadding(dp(4), 0, dp(4), dp(14));
        box.addView(help);

        final EditText etKey = makeSheetInput("Personal API Key", IntervalsClient.getApiKey(this),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        box.addView(etKey, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(dp(4), dp(14), dp(4), dp(14));
        TextView tvAu = new TextView(this);
        tvAu.setText("Auto-upload every merged ride (0 taps)");
        tvAu.setTextColor(LiquidGlass.C_TEXT);
        tvAu.setTextSize(14f);
        autoRow.addView(tvAu, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch swAuto = new Switch(this);
        swAuto.setContentDescription(tvAu.getText());
        swAuto.setChecked(IntervalsClient.isAutoUploadEnabled(this));
        autoRow.addView(swAuto);
        box.addView(autoRow);

        LinearLayout hrRow = new LinearLayout(this);
        hrRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText etMaxHr = makeSheetInput("Max HR (190)", String.valueOf(IntervalsClient.getMaxHr(this)),
                InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.rightMargin = dp(8);
        hrRow.addView(etMaxHr, mlp);

        final EditText etRestHr = makeSheetInput("Rest HR (60)", String.valueOf(IntervalsClient.getRestingHr(this)),
                InputType.TYPE_CLASS_NUMBER);
        hrRow.addView(etRestHr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(hrRow);

        TextView btnSave = makeWhitePill("Save & Verify", true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(16);
        btnSave.setLayoutParams(slp);
        btnSave.setOnClickListener(v -> {
            IntervalsClient.setAutoUploadEnabled(MainActivity.this, swAuto.isChecked());
            try {
                int mx = Integer.parseInt(etMaxHr.getText().toString().trim());
                int rs = Integer.parseInt(etRestHr.getText().toString().trim());
                IntervalsClient.saveHrSettings(MainActivity.this, mx, rs);
            } catch (NumberFormatException ignored) {}

            final String key = etKey.getText().toString().trim();
            sheet.dismiss();
            if (key.isEmpty()) {
                refreshIntervalsCard();
                recomputeMerge();
                showStatus("Saved HR Zones (" + IntervalsClient.getMaxHr(MainActivity.this)
                        + "/" + IntervalsClient.getRestingHr(MainActivity.this) + " bpm).", LiquidGlass.C_GREEN);
                return;
            }
            showStatus("Verifying Intervals.icu key...", LiquidGlass.C_TEXT);
            executor.execute(() -> {
                try {
                    final IntervalsProtocol.AthleteProfile prof = IntervalsClient.verifyAndSaveKey(MainActivity.this, key);
                    IntervalsClient.fetchWellnessIfStale(MainActivity.this, true);
                    runOnUiThread(() -> {
                        refreshIntervalsCard();
                        refreshTrainingSummary();
                        recomputeMerge();
                        String who = prof.name.isEmpty() ? prof.id : prof.name;
                        showStatus("Intervals.icu connected" + (who.isEmpty() ? "." : " as " + who + "."), LiquidGlass.C_GREEN);
                    });
                } catch (final Exception e) {
                    runOnUiThread(() -> showStatus("Intervals.icu error: " + e.getMessage(), LiquidGlass.C_RED));
                }
            });
        });
        box.addView(btnSave);

        if (IntervalsClient.isConfigured(this)) {
            TextView btnDisc = makeTextAction("Disconnect Intervals.icu", LiquidGlass.C_RED);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(6);
            btnDisc.setLayoutParams(dlp);
            btnDisc.setOnClickListener(v -> {
                IntervalsClient.disconnect(MainActivity.this);
                refreshIntervalsCard();
                refreshTrainingSummary();
                showStatus("Disconnected Intervals.icu.", LiquidGlass.C_SECONDARY);
                sheet.dismiss();
            });
            box.addView(btnDisc);
        }
        sheet.show();
    }

    private void showStravaSetupSheet() {
        GlassBottomSheet sheet = openSheet("Strava API (Paid Sub)",
                "Optional OAuth2 upload — free accounts use Upload to Strava (Free)");
        LinearLayout box = sheet.getContentContainer();

        TextView help = new TextView(this);
        help.setText("1. Visit strava.com/settings/api\n2. Set Authorization Callback Domain to: localhost\n3. Paste your Client ID & Client Secret below.");
        help.setTextColor(LiquidGlass.C_SECONDARY);
        help.setTextSize(13f);
        help.setLineSpacing(dp(3), 1.0f);
        help.setPadding(dp(4), 0, dp(4), dp(14));
        box.addView(help);

        final EditText etId = makeSheetInput("Strava Client ID", StravaClient.getClientId(this), InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.bottomMargin = dp(10);
        box.addView(etId, ilp);

        final EditText etSecret = makeSheetInput("Strava Client Secret", StravaClient.getClientSecret(this),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(etSecret, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView btnConn = makeCoralPill("Connect Strava API", true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        btnConn.setLayoutParams(clp);
        btnConn.setOnClickListener(v -> {
            String cid = etId.getText().toString().trim();
            String csec = etSecret.getText().toString().trim();
            if (cid.isEmpty() || csec.isEmpty()) {
                showStatus("Enter both Client ID and Client Secret.", LiquidGlass.C_AMBER);
                return;
            }
            StravaClient.saveCredentials(MainActivity.this, cid, csec);
            sheet.dismiss();
            Intent auth = new Intent(Intent.ACTION_VIEW, StravaClient.buildAuthorizeUri(cid));
            Bundle extras = new Bundle();
            extras.putBinder("android.support.customtabs.extra.SESSION", null);
            auth.putExtras(extras);
            startActivity(auth);
        });
        box.addView(btnConn);

        if (StravaClient.isConnected(this)) {
            TextView btnDisc = makeTextAction("Disconnect Strava API", LiquidGlass.C_RED);
            btnDisc.setOnClickListener(v -> {
                StravaClient.disconnect(MainActivity.this);
                refreshStravaHeader();
                showStatus("Disconnected Strava API.", LiquidGlass.C_SECONDARY);
                sheet.dismiss();
            });
            box.addView(btnDisc);
        }
        sheet.show();
    }

    private void showXossPairScannerSheet() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            showStatus("Turn on Bluetooth and power on your XOSS G+ Gen2.", LiquidGlass.C_AMBER);
            return;
        }
        final BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            showStatus("BLE scanner unavailable.", LiquidGlass.C_RED);
            return;
        }

        final GlassBottomSheet sheet = openSheet("Pair XOSS Bike Computer", "Power on your XOSS G+ Gen2 nearby");
        LinearLayout box = sheet.getContentContainer();

        final LinearLayout listCard = makeGlassCard();
        final TextView scanningRow = new TextView(this);
        scanningRow.setText("Scanning for nearby BLE devices...");
        scanningRow.setTextColor(LiquidGlass.C_SECONDARY);
        scanningRow.setTextSize(13.5f);
        scanningRow.setPadding(dp(16), dp(16), dp(16), dp(16));
        listCard.addView(scanningRow);
        box.addView(listCard);

        final LinkedHashMap<String, String> foundNames = new LinkedHashMap<>();
        final LinkedHashMap<String, Boolean> foundIsXoss = new LinkedHashMap<>();
        final boolean[] scanning = {true};

        final ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult res) {
                if (res == null || res.getDevice() == null) return;
                BluetoothDevice dev = res.getDevice();
                String mac = dev.getAddress();
                if (mac == null) return;
                String name = null;
                try { name = dev.getName(); } catch (SecurityException ignored) {}
                if ((name == null || name.trim().isEmpty()) && res.getScanRecord() != null) {
                    name = res.getScanRecord().getDeviceName();
                }
                boolean hasXossSvc = false;
                if (res.getScanRecord() != null && res.getScanRecord().getServiceUuids() != null) {
                    for (ParcelUuid pu : res.getScanRecord().getServiceUuids()) {
                        if (pu != null && XossProtocol.SERVICE_XOSS.equals(pu.getUuid())) {
                            hasXossSvc = true;
                            break;
                        }
                    }
                }
                boolean looksXoss = hasXossSvc || XossProtocol.looksLikeXossDevice(name);
                if (!looksXoss && (name == null || name.trim().isEmpty())) return;
                String labelName = (name == null || name.trim().isEmpty()) ? "XOSS Device" : name.trim();
                boolean changed = !foundNames.containsKey(mac) || (!Boolean.TRUE.equals(foundIsXoss.get(mac)) && looksXoss);
                foundNames.put(mac, labelName);
                foundIsXoss.put(mac, looksXoss);
                if (!changed) return;

                mainHandler.post(() -> {
                    listCard.removeAllViews();
                    List<String> ordered = new ArrayList<>();
                    for (Map.Entry<String, String> e : foundNames.entrySet()) {
                        if (Boolean.TRUE.equals(foundIsXoss.get(e.getKey()))) ordered.add(e.getKey());
                    }
                    for (Map.Entry<String, String> e : foundNames.entrySet()) {
                        if (!Boolean.TRUE.equals(foundIsXoss.get(e.getKey()))) ordered.add(e.getKey());
                    }
                    for (int i = 0; i < ordered.size(); i++) {
                        final String devMac = ordered.get(i);
                        final String devNm = foundNames.get(devMac);
                        boolean isX = Boolean.TRUE.equals(foundIsXoss.get(devMac));
                        if (i > 0) listCard.addView(makeInsetDivider());

                        LinearLayout r = new LinearLayout(MainActivity.this);
                        r.setOrientation(LinearLayout.HORIZONTAL);
                        r.setGravity(Gravity.CENTER_VERTICAL);
                        r.setPadding(dp(16), dp(13), dp(16), dp(13));
                        LiquidGlass.attachPressPhysics(r, false, reducedMotion);
                        r.setOnClickListener(v -> {
                            XossSyncStore.savePairedDevice(MainActivity.this, devMac, devNm);
                            XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                            XossSyncTileService.requestTileRefresh(MainActivity.this);
                            refreshXossBleCard();
                            showStatus("Paired " + devNm + ". Tap Sync to baseline.", LiquidGlass.C_GREEN);
                            sheet.dismiss();
                        });

                        LinearLayout c = new LinearLayout(MainActivity.this);
                        c.setOrientation(LinearLayout.VERTICAL);
                        c.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        TextView t1 = new TextView(MainActivity.this);
                        t1.setText(devNm);
                        t1.setTextColor(LiquidGlass.C_TEXT);
                        t1.setTextSize(15f);
                        t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                        c.addView(t1);
                        TextView t2 = new TextView(MainActivity.this);
                        t2.setText(devMac);
                        t2.setTextColor(LiquidGlass.C_TERTIARY);
                        t2.setTextSize(12f);
                        t2.setFontFeatureSettings("tnum");
                        c.addView(t2);
                        r.addView(c);

                        if (isX) {
                            TextView tag = makeFrostedPill("XOSS", false);
                            tag.setTextColor(LiquidGlass.C_GREEN);
                            tag.setTextSize(11f);
                            tag.setMinHeight(dp(26));
                            tag.setPadding(dp(10), dp(4), dp(10), dp(4));
                            r.addView(tag);
                        }
                        listCard.addView(r);
                    }
                });
            }
        };

        Runnable stopScan = () -> {
            if (scanning[0]) {
                scanning[0] = false;
                try { scanner.stopScan(cb); } catch (Throwable ignored) {}
            }
        };

        if (XossSyncStore.isPaired(this)) {
            TextView btnForget = makeTextAction("Forget Paired Unit", LiquidGlass.C_RED);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = dp(10);
            btnForget.setLayoutParams(flp);
            btnForget.setOnClickListener(v -> {
                stopScan.run();
                XossSyncStore.clearPairedDevice(MainActivity.this);
                XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                XossSyncTileService.requestTileRefresh(MainActivity.this);
                refreshXossBleCard();
                sheet.dismiss();
            });
            box.addView(btnForget);
        }

        sheet.setOnDismissListener(() -> {
            stopScan.run();
            if (activeSheet == sheet) activeSheet = null;
        });

        try {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_BALANCED).build();
            scanner.startScan(null, settings, cb);
            mainHandler.postDelayed(stopScan, 10_000L);
        } catch (SecurityException se) {
            showStatus("Bluetooth scan permission denied.", LiquidGlass.C_RED);
            return;
        }
        sheet.show();
    }

    // ── Shared Actions & Telemetry Updates ────────────────────────────────────

    private void applyTitlePreset(String preset) {
        if (etRideTitle == null) return;
        if ("Auto".equals(preset)) {
            userEditedTitle = false;
            populateAutoTitle();
            return;
        }
        userEditedTitle = true;
        String prefix = "";
        if (currentFitSummary != null && currentFitSummary.firstTimestampUnixSec > 0L) {
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(currentFitSummary.firstTimestampUnixSec * 1000L);
            int h = cal.get(Calendar.HOUR_OF_DAY);
            if (h >= 5 && h < 11) prefix = "Morning ";
            else if (h >= 11 && h < 14) prefix = "Midday ";
            else if (h >= 14 && h < 17) prefix = "Afternoon ";
            else if (h >= 17 && h < 21) prefix = "Evening ";
            else prefix = "Night ";
        }
        etRideTitle.setText(prefix + preset);
    }

    private void populateAutoTitle() {
        if (etRideTitle == null || userEditedTitle || currentFitSummary == null) return;
        Calendar cal = Calendar.getInstance();
        if (currentFitSummary.firstTimestampUnixSec > 0L) {
            cal.setTimeInMillis(currentFitSummary.firstTimestampUnixSec * 1000L);
        }
        FitHrInjector.RideAnalytics an = currentMerge != null ? currentMerge.analytics : currentFitSummary.nativeAnalytics;
        etRideTitle.setText(FitHrInjector.suggestRideTitle(currentFitSummary, an, cal.get(Calendar.HOUR_OF_DAY)));
    }

    private void runAutoAlignOffset() {
        if (currentRawFit == null || selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) return;
        final byte[] fitSnap = currentRawFit;
        final HrAligner.HrSession sess = hrSessions.get(selectedSessionIdx);
        setControlEnabled(btnAutoAlignHr, false);
        showStatus("Aligning Watch 4S HR to ride effort...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            final FitHrInjector.AutoAlignResult res = FitHrInjector.estimateBestOffsetSec(fitSnap, sess);
            runOnUiThread(() -> {
                setControlEnabled(btnAutoAlignHr, true);
                manualOffsetSec = res.bestOffsetSec;
                updateSegmentedOffsetVisual();
                recomputeMerge();
                String msg = res.bestOffsetSec == 0L
                        ? String.format(Locale.US, "Already aligned (0s · %.0f%% overlap)", res.coveragePct)
                        : String.format(Locale.US, "Snapped HR offset to %+ds (%.0f%% overlap)", res.bestOffsetSec, res.coveragePct);
                showStatus(msg, LiquidGlass.C_GREEN);
            });
        });
    }

    private void openFitPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PICK_FIT);
    }

    private void openBackupPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_IMPORT_HR_BACKUP);
    }

    private void updateSegmentedOffsetVisual() {
        for (int i = 0; i < segOffsetButtons.length; i++) {
            TextView seg = segOffsetButtons[i];
            if (seg == null) continue;
            seg.setSelected(i == 2 && manualOffsetSec == 0L);
            if (i == 2 && manualOffsetSec == 0L) {
                seg.setBackground(LiquidGlass.activeChip(this, 9f));
                seg.setTextColor(LiquidGlass.C_TEXT);
            } else if (i == 2) {
                seg.setBackground(null);
                seg.setTextColor(LiquidGlass.C_ALPINE);
            } else {
                seg.setBackground(null);
                seg.setTextColor(LiquidGlass.C_SECONDARY);
            }
        }
    }

    private void updateTransferProgressBar(int pct) {
        if (progressWrap == null || progressFill == null || tvProgressPct == null) return;
        if (pct < 0 || pct > 100) {
            progressWrap.setVisibility(View.GONE);
            return;
        }
        progressWrap.setVisibility(View.VISIBLE);
        tvProgressPct.setText(pct + "%");
        View parent = (View) progressFill.getParent();
        int trackW = parent != null ? parent.getWidth() : dp(220);
        if (trackW > 0) {
            ViewGroup.LayoutParams lp = progressFill.getLayoutParams();
            lp.width = Math.max(dp(10), Math.round(trackW * (pct / 100f)));
            progressFill.setLayoutParams(lp);
        }
    }

    // ── Intent Handling & Data Loading ────────────────────────────────────────

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        int openTab = intent.getIntExtra(EXTRA_OPEN_TAB, -1);
        if (openTab >= TAB_PULSE && openTab <= TAB_STUDIO && tabPager != null) {
            tabPager.setCurrentPage(openTab, false);
        }
        String action = intent.getAction();
        Uri data = intent.getData();

        if (Intent.ACTION_VIEW.equals(action) && data != null && "xossfitmerger".equals(data.getScheme())) {
            String err = data.getQueryParameter("error");
            final String code = data.getQueryParameter("code");
            if (err != null && !err.isEmpty()) {
                showStatus("Strava authorization cancelled: " + err, LiquidGlass.C_AMBER);
                return;
            }
            if (code != null && !code.isEmpty()) {
                showStatus("Finishing Strava sign-in...", LiquidGlass.C_TEXT);
                executor.execute(() -> {
                    try {
                        final String name = StravaClient.exchangeCode(MainActivity.this, code);
                        runOnUiThread(() -> {
                            refreshStravaHeader();
                            showStatus("Connected to Strava" + (name.isEmpty() ? "." : " as " + name + "."), LiquidGlass.C_GREEN);
                        });
                    } catch (final Exception e) {
                        runOnUiThread(() -> showStatus("Strava sign-in failed: " + e.getMessage(), LiquidGlass.C_RED));
                    }
                });
            }
            return;
        }

        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                stream = intent.getClipData().getItemAt(0).getUri();
            }
            if (stream != null) {
                pendingAutoUpload = isAutoUploadEnabled();
                loadFitFromUri(stream);
            }
            return;
        }

        if (Intent.ACTION_VIEW.equals(action) && data != null) {
            pendingAutoUpload = false;
            loadFitFromUri(data);
        }
    }

    private boolean isAutoUploadEnabled() {
        return getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE).getBoolean(K_AUTO_UPLOAD, true);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_HEALTH_CONNECT) {
            if (pulseTabController != null) pulseTabController.onHealthConnectPermissionsResult();
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQ_PICK_FIT) {
            pendingAutoUpload = false;
            loadFitFromUri(data.getData());
        } else if (requestCode == REQ_IMPORT_HR_BACKUP) {
            importHrBackupFromUri(data.getData());
        } else if (requestCode == REQ_PICK_AGPS) {
            importAgpsFromUri(data.getData());
        } else if (requestCode == REQ_PICK_STITCH_FIT) {
            stitchSecondFitFromUri(data.getData());
        } else if (requestCode == REQ_PICK_DIAL_PHOTO) {
            if (dialsTabController != null) dialsTabController.onPhotoPicked(data.getData());
        } else if (requestCode == REQ_PICK_DIAL_BIN) {
            if (dialsTabController != null) dialsTabController.onBinOrZipPicked(data.getData());
        } else if (requestCode == REQ_PICK_DIAL_FONT) {
            if (dialsTabController != null) dialsTabController.onFontPicked(data.getData());
        } else if (requestCode == REQ_PICK_DIAL_GIF) {
            if (dialsTabController != null) dialsTabController.onGifPicked(data.getData());
        }
    }

    private void importHrBackupFromUri(final Uri uri) {
        showStatus("Importing HR backup JSON...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                byte[] raw = readAllBytes(uri);
                String txt = new String(raw, StandardCharsets.UTF_8);
                final HrAligner.HrSession s = HrAligner.HrSession.fromJson(txt);
                if (s == null) throw new IllegalArgumentException("Not a valid Watch 4S HR backup JSON.");
                HrSessionStore.saveImported(MainActivity.this, s);
                runOnUiThread(() -> {
                    lastSessionsSignature = "";
                    reloadSessions(true);
                    showStatus("Restored HR backup (" + s.heartrate.length + " samples).", LiquidGlass.C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("HR backup restore failed: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    private void loadFitFromUri(final Uri uri) {
        showStatus("Reading .fit file...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                final String name = queryDisplayName(uri);
                final byte[] bytes = readAllBytes(uri);
                final FitHrInjector.FitSummary summary = FitHrInjector.inspect(
                        bytes, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                runOnUiThread(() -> applyLoadedFit(bytes, name, summary,
                        "Loaded " + name + " (" + summary.recordCount + " records)."));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Could not parse .fit: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    private void loadFitFromFile(final File f) {
        executor.execute(() -> {
            try {
                final byte[] bytes = XossSyncStore.readBytes(f);
                final FitHrInjector.FitSummary summary = FitHrInjector.inspect(
                        bytes, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                runOnUiThread(() -> applyLoadedFit(bytes, f.getName(), summary,
                        "Loaded " + f.getName() + "."));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Could not parse .fit: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    private void applyLoadedFit(byte[] bytes, String name, FitHrInjector.FitSummary summary, String msg) {
        currentRawFit = bytes;
        currentFitFilename = name;
        currentFitSummary = summary;
        manualOffsetSec = 0L;
        lastUploadedActivityId = 0L;
        userEditedTitle = false;
        updateSegmentedOffsetVisual();
        btnViewStrava.setVisibility(View.GONE);
        setControlEnabled(btnFitToolsTop, true);
        setControlEnabled(btnShareCardTop, true);
        if (summary != null && summary.firstTimestampUnixSec != currentWeatherRideTs) {
            currentWeather = null;
            currentWeatherRideTs = summary.firstTimestampUnixSec;
            if (tvWeatherBadge != null) tvWeatherBadge.setVisibility(View.GONE);
            fetchWeatherAsync(summary);
        }
        updateFitCard();
        autoSelectMatchingSession();
        recomputeMerge();
        populateAutoTitle();
        showStatus(msg, LiquidGlass.C_GREEN);
        selectRideSubTab(SUB_INSPECT);
        if (tabPager != null && tabPager.getCurrentPage() != TAB_RIDE) {
            tabPager.setCurrentPage(TAB_RIDE, true);
        }
    }

    private void updateFitCard() {
        if (currentFitSummary == null) return;
        FitHrInjector.FitSummary s = currentFitSummary;
        String startStr = s.firstTimestampUnixSec > 0
                ? fmtDateTime.format(new Date(s.firstTimestampUnixSec * 1000L))
                : "Unknown time";
        String crcNote = (s.headerCrcValid && s.fileCrcValid) ? "CRC OK" : "CRC warning";
        tvFitInfo.setText(String.format(Locale.US, "%s · %s\n%s · %d recs · %s",
                currentFitFilename, startStr, s.describeDevice(), s.recordCount, crcNote));
        tvFitInfo.setTextColor(LiquidGlass.C_SECONDARY);

        if (tvOverviewFit != null) {
            tvOverviewFit.setText(String.format(Locale.US, "%s · %.2f km",
                    currentFitFilename, s.sessionDistanceM / 1000.0));
            tvOverviewFit.setTextColor(LiquidGlass.C_SECONDARY);
        }
    }

    private static String formatDurationSec(double sec) {
        int total = Math.max(0, (int) Math.round(sec));
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private void reloadSessionsIfChanged() {
        List<HrAligner.HrSession> latest = HrSessionStore.loadAll(this);
        String sig = latest.isEmpty() ? "empty"
                : (latest.size() + ":" + latest.get(0).startTimeMs + ":" + latest.get(0).heartrate.length);
        if (sig.equals(lastSessionsSignature)) return;
        applySessionsList(latest, false);
    }

    private void reloadSessions(boolean autoMatch) {
        applySessionsList(HrSessionStore.loadAll(this), autoMatch);
    }

    private void applySessionsList(List<HrAligner.HrSession> loaded, boolean autoMatch) {
        hrSessions = loaded;
        lastSessionsSignature = loaded.isEmpty() ? "empty"
                : (loaded.size() + ":" + loaded.get(0).startTimeMs + ":" + loaded.get(0).heartrate.length);

        if (hrSessions.isEmpty()) {
            selectedSessionIdx = -1;
            tvSelectedHrSession.setText("No Watch 4S HR sessions yet");
            tvSessionInfo.setText("Record Spinning on Watch 4S and sync in Haylou Fun.");
            if (tvOverviewHr != null) tvOverviewHr.setText("No Watch 4S HR sessions saved yet");
        } else {
            if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
                selectedSessionIdx = 0;
            }
            if (tvOverviewHr != null) {
                HrAligner.HrSession first = hrSessions.get(0);
                tvOverviewHr.setText(String.format(Locale.US, "%d session(s) · Latest %s (%d bpm avg)",
                        hrSessions.size(), fmtDateTime.format(new Date(first.startTimeMs)), first.avgValidBpm()));
            }
        }

        if (autoMatch && currentFitSummary != null) {
            autoSelectMatchingSession();
        }
        updateSelectedSessionDetails();
        recomputeMerge();
    }

    private void autoSelectMatchingSession() {
        if (currentFitSummary == null || hrSessions.isEmpty()) return;
        HrAligner.HrSession best = HrAligner.pickBestSession(
                hrSessions, currentFitSummary.firstTimestampUnixSec, currentFitSummary.lastTimestampUnixSec);
        int idx = hrSessions.indexOf(best);
        if (idx >= 0) {
            selectedSessionIdx = idx;
            updateSelectedSessionDetails();
        }
    }

    private void updateSelectedSessionDetails() {
        if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
            tvSelectedHrSession.setText("No Watch 4S HR sessions yet");
            return;
        }
        HrAligner.HrSession s = hrSessions.get(selectedSessionIdx);
        tvSelectedHrSession.setText(String.format(Locale.US, "%s — %s (%d bpm)",
                fmtDateTime.format(new Date(s.startTimeMs)), s.sportTypeName(), s.avgValidBpm()));
        tvSessionInfo.setText(String.format(Locale.US,
                "%d samples · dt %.1fs · %d–%d bpm",
                s.validSampleCount(), s.effectiveIntervalSec(), s.minValidBpm(), s.maxValidBpm()));
    }

    private void recomputeMerge() {
        if (currentRawFit == null || currentFitSummary == null) {
            currentMerge = null;
            metricGrid.setVisibility(View.GONE);
            sparklineView.setTelemetry(new int[0], new float[0], null, null, null, Float.NaN, Float.NaN, null);
            routeMapView.setRouteData(null, null, null, null, IntervalsClient.getMaxHr(this));
            tvMetrics.setText("Pick a .fit file or sync XOSS to preview telemetry & GPS route.");
            tvMetrics.setTextColor(LiquidGlass.C_TERTIARY);
            tvOffsetInfo.setText("Clock offset: Auto");
            setControlEnabled(btnAutoAlignHr, false);
            setControlEnabled(btnFitToolsTop, false);
            setControlEnabled(btnShareCardTop, false);
            if (insightsSectionWrap != null) insightsSectionWrap.setVisibility(View.GONE);
            updateExportButtonsEnabled(false);
            return;
        }
        setControlEnabled(btnFitToolsTop, true);
        setControlEnabled(btnShareCardTop, true);
        if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
            currentMerge = null;
            FitHrInjector.FitSummary s = currentFitSummary;
            populateMetricGrid(s, s.nativeAvgBpm, s.nativeAnalytics);
            sparklineView.setTelemetry(
                    s.nativeHrSparklineBpm, s.elevationSparklineM,
                    s.speedSparklineKmh, s.distSparklineKm, s.elapsedSparklineSec,
                    s.minElevationM, s.maxElevationM, s.nativeAnalytics);
            routeMapView.setRouteData(s.routeLatDeg, s.routeLonDeg, s.routeSpeedKmh,
                    s.routeNativeHr, IntervalsClient.getMaxHr(this));
            setControlEnabled(btnAutoAlignHr, false);
            if (s.existingHrCount > 0) {
                double pct = s.recordCount > 0 ? (s.existingHrCount * 100.0 / s.recordCount) : 0.0;
                tvMetrics.setText(String.format(Locale.US,
                        "Native HR %.1f%% · Avg %d · Max %d · Min %d bpm",
                        pct, s.nativeAvgBpm, s.nativeMaxBpm, s.nativeMinBpm));
                tvMetrics.setTextColor(LiquidGlass.C_GREEN);
            } else {
                tvMetrics.setText("Elevation & route ready — sync Watch 4S in Haylou Fun for HR.");
                tvMetrics.setTextColor(LiquidGlass.C_SECONDARY);
            }
            tvOffsetInfo.setText(String.format(Locale.US, "Elapsed %s · Waiting for Watch 4S session",
                    formatDurationSec(s.effectiveElapsedSec())));
            refreshRideInsights();
            updateExportButtonsEnabled(s.existingHrCount > 0);
            return;
        }

        final byte[] fitSnapshot = currentRawFit;
        final HrAligner.HrSession sess = hrSessions.get(selectedSessionIdx);
        final long offsetSnapshot = manualOffsetSec;
        final int maxHr = IntervalsClient.getMaxHr(this);
        final int restHr = IntervalsClient.getRestingHr(this);
        updateSelectedSessionDetails();
        setControlEnabled(btnAutoAlignHr, true);

        executor.execute(() -> {
            try {
                final FitHrInjector.MergeResult mr = FitHrInjector.injectHeartRate(
                        fitSnapshot, sess, offsetSnapshot, maxHr, restHr);
                runOnUiThread(() -> {
                    currentMerge = mr;
                    FitHrInjector.FitSummary s = mr.originalSummary;
                    populateMetricGrid(s, mr.avgBpm, mr.analytics);
                    sparklineView.setTelemetry(
                            mr.sparklineBpm, s.elevationSparklineM,
                            s.speedSparklineKmh, s.distSparklineKm, s.elapsedSparklineSec,
                            s.minElevationM, s.maxElevationM, mr.analytics);
                    routeMapView.setRouteData(s.routeLatDeg, s.routeLonDeg, s.routeSpeedKmh,
                            mr.routeMergedHr, mr.analytics.maxHrUsed);

                    double cov = mr.coveragePct();
                    int covColor = cov >= 85.0 ? LiquidGlass.C_GREEN : (cov >= 50.0 ? LiquidGlass.C_AMBER : LiquidGlass.C_RED);
                    tvMetrics.setText(String.format(Locale.US,
                            "HR Overlap %.1f%% (%d/%d) · Avg %d · Max %d · Min %d bpm",
                            cov, mr.matchedRecords, mr.totalRecords, mr.avgBpm, mr.maxBpm, mr.minBpm));
                    tvMetrics.setTextColor(covColor);

                    long tzH = mr.alignment.autoTzShiftSec / 3600L;
                    String warn = cov < 80.0 ? " · Low overlap" : "";
                    tvOffsetInfo.setText(String.format(Locale.US,
                            "Elapsed %s · TZ %+dh · Offset %+ds · Zones %d/%d%s",
                            formatDurationSec(s.effectiveElapsedSec()), tzH, mr.alignment.manualOffsetSec,
                            mr.analytics.maxHrUsed, mr.analytics.restingHrUsed, warn));

                    boolean ready = mr.mergedFit != null && mr.mergedFit.length > 16;
                    refreshRideInsights();
                    updateExportButtonsEnabled(ready);
                    populateAutoTitle();

                    // Publish merged XOSS + Watch 4S cycling session to Android Health Connect (deduplicated)
                    if (ready && pulseTabController != null && s.firstTimestampUnixSec > 0L) {
                        long startMs = s.firstTimestampUnixSec * 1000L;
                        long endMs = Math.max(startMs + 60_000L, s.lastTimestampUnixSec * 1000L);
                        String rideTitle = (etRideTitle != null && etRideTitle.getText() != null)
                                ? etRideTitle.getText().toString().trim() : "";
                        long[] hrTsMs = null;
                        int[] hrBpms = null;
                        if (sess.heartrate != null && sess.heartrate.length > 0 && sess.startTimeMs > 0L) {
                            long stepMs = Math.max(1000L, sess.hearrateInterval * 1000L);
                            long baseMs = sess.startTimeMs + (mr.alignment.autoTzShiftSec + mr.alignment.manualOffsetSec) * 1000L;
                            hrTsMs = new long[sess.heartrate.length];
                            hrBpms = new int[sess.heartrate.length];
                            for (int k = 0; k < sess.heartrate.length; k++) {
                                hrTsMs[k] = baseMs + k * stepMs;
                                hrBpms[k] = sess.heartrate[k];
                            }
                        }
                        pulseTabController.exportMergedRideAsync(
                                buildOutputFilename(), rideTitle, startMs, endMs, hrTsMs, hrBpms);
                    }

                    if (pendingAutoUpload) {
                        pendingAutoUpload = false;
                        if (ready && cov >= 70.0) {
                            onUploadStravaClicked();
                        } else {
                            showStatus("Auto-upload paused (" + String.format(Locale.US, "%.0f%%", cov)
                                    + " overlap). Tap Snap HR or check Watch 4S session.", LiquidGlass.C_AMBER);
                        }
                    }
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    currentMerge = null;
                    showStatus("Merge failed: " + e.getMessage(), LiquidGlass.C_RED);
                });
            }
        });
    }

    private void updateExportButtonsEnabled(boolean ready) {
        setControlEnabled(btnSaveLocal, ready);
        setControlEnabled(btnUploadStrava, ready);
        setControlEnabled(btnQuickUploadRide, ready);
        setControlEnabled(btnUploadIntervals, ready && IntervalsClient.isConfigured(this));
    }

    private void populateMetricGrid(FitHrInjector.FitSummary s, int avgBpm, FitHrInjector.RideAnalytics a) {
        if (s == null) {
            metricGrid.setVisibility(View.GONE);
            return;
        }
        metricGrid.setVisibility(View.VISIBLE);
        tvMetricDist.setText(String.format(Locale.US, "%.2f km", s.sessionDistanceM / 1000.0));
        tvMetricTime.setText(formatDurationSec(s.effectiveMovingSec()));
        tvMetricHr.setText(avgBpm > 0 ? (avgBpm + " bpm") : "—");
        tvMetricElev.setText(s.altitudeRecordCount > 0 ? ("+" + s.effectiveAscentM() + " m") : "—");
        tvMetricSpeed.setText(s.avgSpeedKmh > 0.5 ? String.format(Locale.US, "%.1f km/h", s.avgSpeedKmh) : "—");
        tvMetricLoad.setText((a != null && a.totalHrSec > 0)
                ? String.format(Locale.US, "%.0f %s", a.trimp, a.loadLabel()) : "—");
    }

    private byte[] getActiveFitBytesForExport() {
        byte[] raw = null;
        if (currentMerge != null && currentMerge.mergedFit != null && currentMerge.mergedFit.length > 16) {
            raw = currentMerge.mergedFit;
        } else if (currentRawFit != null && currentFitSummary != null && currentFitSummary.existingHrCount > 0) {
            raw = currentRawFit;
        }
        if (raw == null) return null;
        FitHrInjector.PrivacyCropResult crop = PrivacyCropStore.applyIfEnabled(this, raw);
        return (crop.wasModified() && crop.croppedFit != null) ? crop.croppedFit : raw;
    }

    private String buildOutputFilename() {
        long tsMs = (currentFitSummary != null && currentFitSummary.firstTimestampUnixSec > 0)
                ? currentFitSummary.firstTimestampUnixSec * 1000L
                : System.currentTimeMillis();
        return "XOSS_HR_" + fmtFileDate.format(new Date(tsMs)) + ".fit";
    }

    private String saveFitToDownloads(byte[] fitBytes, String filename) throws Exception {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, filename);
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        if (Build.VERSION.SDK_INT >= 29) {
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/XOSS_Merged");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
        }
        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new IllegalStateException("MediaStore could not create file.");
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) throw new IllegalStateException("Could not open output stream.");
            os.write(fitBytes);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
        }
        return "Downloads/XOSS_Merged/" + filename;
    }

    // ── Export & Cloud Actions ────────────────────────────────────────────────

    private void onSaveLocalClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        final String filename = buildOutputFilename();
        final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString().trim() : "";
        final FitHrInjector.FitSummary sumSnap = currentFitSummary;
        final FitHrInjector.MergeResult mrSnap = currentMerge;
        showStatus("Saving " + filename + "...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                final String path = saveFitToDownloads(fitBytes, filename);
                RideArchiveStore.recordRide(MainActivity.this, filename, title, fitBytes,
                        sumSnap, mrSnap != null ? mrSnap.avgBpm : (sumSnap != null ? sumSnap.nativeAvgBpm : 0),
                        mrSnap != null ? mrSnap.analytics : (sumSnap != null ? sumSnap.nativeAnalytics : null),
                        false, false);
                runOnUiThread(() -> {
                    refreshRecentRides();
                    refreshTrainingSummary();
                    refreshMaintenanceCard();
                    showStatus("Saved " + path, LiquidGlass.C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Save failed: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    private void onUploadStravaClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        final FitHrInjector.MergeResult mr = currentMerge;
        final FitHrInjector.FitSummary sumSnap = currentFitSummary;
        final String filename = buildOutputFilename();
        final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString().trim() : "";

        if (StravaClient.isConnected(this)) {
            setControlEnabled(btnUploadStrava, false);
            setControlEnabled(btnQuickUploadRide, false);
            showStatus("Uploading via Strava API...", LiquidGlass.C_TEXT);
            executor.execute(() -> {
                String localPath = "";
                try { localPath = saveFitToDownloads(fitBytes, filename); } catch (Exception ignored) {}
                final String savedPath = localPath;
                try {
                    final StravaClient.UploadOutcome out = StravaClient.uploadFit(
                            MainActivity.this, fitBytes, filename, title);
                    boolean ok = (out.error == null || out.error.isEmpty());
                    RideArchiveStore.recordRide(MainActivity.this, filename, title, fitBytes,
                            sumSnap, mr != null ? mr.avgBpm : (sumSnap != null ? sumSnap.nativeAvgBpm : 0),
                            mr != null ? mr.analytics : (sumSnap != null ? sumSnap.nativeAnalytics : null),
                            ok, false);
                    runOnUiThread(() -> {
                        setControlEnabled(btnUploadStrava, true);
                        setControlEnabled(btnQuickUploadRide, true);
                        refreshRecentRides();
                        refreshTrainingSummary();
                        refreshMaintenanceCard();
                        if (!ok) {
                            showStatus("Strava rejected: " + out.error, LiquidGlass.C_RED);
                        } else if (out.activityId > 0L) {
                            lastUploadedActivityId = out.activityId;
                            btnViewStrava.setVisibility(View.VISIBLE);
                            showStatus("Uploaded to Strava (#" + out.activityId + ")."
                                    + (savedPath.isEmpty() ? "" : " Backup saved."), LiquidGlass.C_GREEN);
                        } else {
                            showStatus("Upload queued (#" + out.uploadId + ")", LiquidGlass.C_GREEN);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(() -> {
                        setControlEnabled(btnUploadStrava, true);
                        setControlEnabled(btnQuickUploadRide, true);
                        showStatus("Strava API error: " + e.getMessage(), LiquidGlass.C_RED);
                    });
                }
            });
            return;
        }

        setControlEnabled(btnUploadStrava, false);
        setControlEnabled(btnQuickUploadRide, false);
        showStatus("Staging " + filename + "...", LiquidGlass.C_TEXT);
        final String summaryStr = mr != null
                ? String.format(Locale.US, "Avg %d bpm · Max %d bpm · %.0f%% HR", mr.avgBpm, mr.maxBpm, mr.coveragePct())
                : String.format(Locale.US, "Avg %d bpm · Max %d bpm",
                        sumSnap.nativeAvgBpm, sumSnap.nativeMaxBpm);
        executor.execute(() -> {
            try {
                final File staged = XossSyncStore.stageMergedFit(MainActivity.this, filename, fitBytes);
                boolean icuOk = false;
                String icuNote = "";
                if (IntervalsClient.isConfigured(MainActivity.this) && IntervalsClient.isAutoUploadEnabled(MainActivity.this)) {
                    try {
                        IntervalsClient.UploadResult icu = IntervalsClient.uploadFit(MainActivity.this, fitBytes, filename, title);
                        if (icu.ok) { icuOk = true; icuNote = " · Intervals.icu synced"; }
                    } catch (Exception ignored) {}
                }
                RideArchiveStore.recordRide(MainActivity.this, filename, title, fitBytes,
                        sumSnap, mr != null ? mr.avgBpm : (sumSnap != null ? sumSnap.nativeAvgBpm : 0),
                        mr != null ? mr.analytics : (sumSnap != null ? sumSnap.nativeAnalytics : null),
                        true, icuOk);
                final String finalIcuNote = icuNote;
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadStrava, true);
                    setControlEnabled(btnQuickUploadRide, true);
                    refreshXossBleCard();
                    refreshRecentRides();
                    refreshTrainingSummary();
                    refreshMaintenanceCard();
                    showStatus("Staged " + staged.getName() + finalIcuNote, LiquidGlass.C_GREEN);
                    openFreeStravaWebUploader(staged.getName(), summaryStr);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadStrava, true);
                    setControlEnabled(btnQuickUploadRide, true);
                    showStatus("Stage failed: " + e.getMessage(), LiquidGlass.C_RED);
                });
            }
        });
    }

    private void onUploadIntervalsClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        if (!IntervalsClient.isConfigured(this)) {
            showIntervalsSetupSheet();
            return;
        }
        final String filename = buildOutputFilename();
        final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString().trim() : "";
        setControlEnabled(btnUploadIntervals, false);
        showStatus("Uploading to Intervals.icu...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                final IntervalsClient.UploadResult res = IntervalsClient.uploadFit(
                        MainActivity.this, fitBytes, filename, title);
                if (res.ok) {
                    RideArchiveStore.markUploaded(MainActivity.this, filename, false, true);
                    IntervalsClient.fetchWellnessIfStale(MainActivity.this, true);
                }
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadIntervals, true);
                    refreshRecentRides();
                    refreshTrainingSummary();
                    showStatus(res.message, res.ok ? LiquidGlass.C_GREEN : LiquidGlass.C_AMBER);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadIntervals, true);
                    showStatus("Intervals.icu upload failed: " + e.getMessage(), LiquidGlass.C_RED);
                });
            }
        });
    }

    private void openFreeStravaWebUploader(String stagedName, String summary) {
        Intent i = new Intent(this, StravaWebUploadActivity.class);
        if (stagedName != null) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_FILE_NAME, stagedName);
        if (summary != null) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_SUMMARY, summary);
        if (etRideTitle != null && etRideTitle.getText() != null) {
            String t = etRideTitle.getText().toString().trim();
            if (!t.isEmpty()) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_TITLE, t);
        }
        startActivity(i);
    }

    // ── Header, XOSS BLE, Recent Rides, Training & Privacy Refreshes ─────────

    private void refreshStravaHeader() {
        if (tvSyncSubtitle == null) return;
        if (StravaClient.isConnected(this)) {
            String name = StravaClient.getAthleteName(this);
            tvSyncSubtitle.setText("Strava API connected" + (name.isEmpty() ? "" : " · " + name));
            tvSyncSubtitle.setTextColor(LiquidGlass.C_GREEN);
        } else {
            tvSyncSubtitle.setText("XOSS G+ Gen2 · Watch 4S");
            tvSyncSubtitle.setTextColor(LiquidGlass.C_TERTIARY);
        }
    }

    private void refreshXossBleCard() {
        if (tvXossDevice == null) return;
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        if (XossSyncStore.isPaired(this)) {
            tvXossDevice.setText(XossSyncStore.getPairedName(this));
            dotBg.setColor(LiquidGlass.C_GREEN);
            setControlEnabled(btnSyncXoss, true);
        } else {
            tvXossDevice.setText("No XOSS Paired");
            dotBg.setColor(LiquidGlass.C_TERTIARY);
            setControlEnabled(btnSyncXoss, false);
        }
        dotXossStatus.setBackground(dotBg);

        // Battery badge from last BLE 0x180F read
        int bat = XossSyncStore.getDeviceBatteryPct(this);
        if (XossSyncStore.isPaired(this) && bat >= 0) {
            tvXossBatteryBadge.setText(bat + "%");
            int batCol = bat <= 20 ? LiquidGlass.C_RED : (bat <= 45 ? LiquidGlass.C_AMBER : LiquidGlass.C_GREEN);
            tvXossBatteryBadge.setTextColor(batCol);
            tvXossBatteryBadge.setBackground(LiquidGlass.frostedPill(this, 10f));
            tvXossBatteryBadge.setVisibility(View.VISIBLE);
        } else {
            tvXossBatteryBadge.setVisibility(View.GONE);
        }

        long lastMs = XossSyncStore.getLastSyncMs(this);
        String when = lastMs > 0L ? (" · " + fmtDateTime.format(new Date(lastMs))) : "";
        int pendingCount = XossSyncStore.listPendingFits(this).size();
        String pend = pendingCount > 0 ? ("\n" + pendingCount + " ride(s) awaiting Watch 4S HR") : "";
        tvXossStatus.setText(XossSyncStore.getLastStatus(this) + when + pend);

        File latestReady = XossSyncStore.getLatestReadyFit(this);
        if (latestReady != null) {
            // Auto-clear if this exact ride (by filename, normalized stem, or FIT filename timestamp) is already on Strava
            String readyNm = latestReady.getName();
            String readyStem = normalizeFitStem(readyNm);
            long readyTsMs = XossProtocol.parseWorkoutTimestampMs(readyNm);
            boolean alreadyOnStrava = false;
            for (RideArchiveStore.RideRecord rec : RideArchiveStore.loadAll(this)) {
                if (rec == null || !rec.stravaUploaded) continue;
                String recStem = normalizeFitStem(rec.fileName);
                boolean nameMatch = readyNm.equals(rec.fileName)
                        || (recStem.length() >= 8 && readyStem.length() >= 8
                                && (readyStem.equals(recStem) || readyStem.startsWith(recStem) || recStem.startsWith(readyStem)));
                boolean tsMatch = readyTsMs > 0L && rec.rideStartMs > 0L
                        && Math.abs(rec.rideStartMs - readyTsMs) < 15L * 60_000L;
                if (nameMatch || tsMatch) {
                    alreadyOnStrava = true;
                    break;
                }
            }
            if (alreadyOnStrava) {
                XossSyncStore.markUploadedReadyFile(this, readyNm);
                latestReady = XossSyncStore.getLatestReadyFit(this);
            }
        }
        if (latestReady != null) {
            final String readyName = latestReady.getName();
            tvHeroReadySub.setText(readyName + " · Tap to auto-upload · Hold to dismiss");
            heroReadyBanner.setVisibility(View.VISIBLE);
            heroReadyBanner.setOnLongClickListener(v -> {
                XossSyncStore.markUploadedReadyFile(MainActivity.this, readyName);
                refreshXossBleCard();
                showStatus("Cleared " + readyName + " from upload queue.", LiquidGlass.C_GREEN);
                return true;
            });
            if (floatingTabBar != null) floatingTabBar.setShowSyncBadge(true);
        } else {
            heroReadyBanner.setVisibility(View.GONE);
            if (floatingTabBar != null) floatingTabBar.setShowSyncBadge(false);
        }
    }

    private static String normalizeFitStem(String name) {
        if (name == null) return "";
        String s = name.trim().toLowerCase(Locale.US);
        if (s.endsWith("_with_hr.fit")) s = s.substring(0, s.length() - "_with_hr.fit".length());
        else if (s.endsWith(".fit")) s = s.substring(0, s.length() - 4);
        return s;
    }

    private void refreshRecentRides() {
        if (recentRidesList == null) return;
        recentRidesList.removeAllViews();
        List<RideArchiveStore.RideRecord> all = RideArchiveStore.loadAll(this);
        if (btnSeeAllRides != null) {
            btnSeeAllRides.setVisibility(all.size() > 3 ? View.VISIBLE : View.GONE);
        }
        if (all.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Merged rides appear here for one-tap inspection and weekly totals.");
            empty.setTextColor(LiquidGlass.C_TERTIARY);
            empty.setTextSize(13f);
            empty.setPadding(dp(16), dp(15), dp(16), dp(15));
            recentRidesList.addView(empty);
            return;
        }
        int show = Math.min(3, all.size());
        for (int i = 0; i < show; i++) {
            if (i > 0) recentRidesList.addView(makeInsetDivider());
            recentRidesList.addView(buildRecentRideRow(all.get(i), null));
        }
    }

    private LinearLayout buildRecentRideRow(final RideArchiveStore.RideRecord rec, final GlassBottomSheet sheetToClose) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(13), dp(14), dp(13));
        LiquidGlass.attachPressPhysics(row, false, reducedMotion);
        row.setOnClickListener(v -> {
            File f = RideArchiveStore.getArchivedFile(MainActivity.this, rec.fileName);
            if (f != null && f.isFile()) {
                if (sheetToClose != null) sheetToClose.dismiss();
                loadFitFromFile(f);
            } else {
                showStatus("Archived file moved — use Pick .fit in Downloads/XOSS_Merged/.", LiquidGlass.C_AMBER);
            }
        });

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t1 = new TextView(this);
        String name = !rec.title.isEmpty() ? rec.title : rec.fileName;
        t1.setText(name);
        t1.setTextColor(LiquidGlass.C_TEXT);
        t1.setTextSize(14.5f);
        t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);

        StringBuilder meta = new StringBuilder();
        meta.append(fmtDateTime.format(new Date(rec.rideStartMs)));
        if (rec.distanceKm > 0.05) meta.append(String.format(Locale.US, " · %.1f km", rec.distanceKm));
        if (rec.avgBpm > 0) meta.append(" · ").append(rec.avgBpm).append(" bpm");
        if (rec.trimp >= 1.0) meta.append(String.format(Locale.US, " · %.0f load", rec.trimp));

        TextView t2 = new TextView(this);
        t2.setText(meta.toString());
        t2.setTextColor(LiquidGlass.C_TERTIARY);
        t2.setTextSize(12f);
        t2.setFontFeatureSettings("tnum");
        t2.setPadding(0, dp(2), 0, 0);
        col.addView(t2);
        row.addView(col);

        if (rec.stravaUploaded || rec.intervalsUploaded) {
            TextView badge = new TextView(this);
            badge.setText(rec.stravaUploaded && rec.intervalsUploaded ? "STR · ICU"
                    : (rec.stravaUploaded ? "STR" : "ICU"));
            badge.setTextColor(rec.stravaUploaded ? LiquidGlass.C_CORAL_START : LiquidGlass.C_GREEN);
            badge.setTextSize(10.5f);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            badge.setPadding(dp(8), 0, dp(4), 0);
            row.addView(badge);
        }

        TextView chev = new TextView(this);
        chev.setText("›");
        chev.setTextColor(LiquidGlass.C_TERTIARY);
        chev.setTextSize(16f);
        chev.setPadding(dp(4), 0, 0, 0);
        row.addView(chev);
        return row;
    }

    private void refreshTrainingSummary() {
        if (tvTrainKm == null) return;
        RideArchiveStore.PeriodSummary sum = RideArchiveStore.summarizeDays(this, trainingMonthMode ? 30 : 7);
        tvTrainKm.setText(String.format(Locale.US, "%.1f km", sum.totalKm));
        tvTrainTime.setText(String.format(Locale.US, "%.1f h", sum.totalMovingSec / 3600.0));
        tvTrainAscent.setText("+" + sum.totalAscentM + " m");
        tvTrainTrimp.setText(String.format(Locale.US, "%.0f", sum.totalTrimp));
        if (weeklyBarsView != null) {
            weeklyBarsView.setDailyKm(sum.dailyKm7);
        }

        IntervalsProtocol.WellnessMetrics wm = IntervalsClient.getCachedWellness(this);
        if (wellnessRow != null) {
            if (IntervalsClient.isConfigured(this) && wm.valid) {
                wellnessRow.setVisibility(View.VISIBLE);
                tvCtlVal.setText(String.format(Locale.US, "%.0f", wm.ctl));
                tvAtlVal.setText(String.format(Locale.US, "%.0f", wm.atl));
                tvTsbVal.setText(String.format(Locale.US, "%+.0f", wm.tsb));
                tvTsbVal.setTextColor(wm.tsb >= -10 ? LiquidGlass.C_GREEN : (wm.tsb >= -25 ? LiquidGlass.C_AMBER : LiquidGlass.C_RED));
            } else {
                wellnessRow.setVisibility(View.GONE);
            }
        }
    }

    private void refreshWellnessAsync(final boolean force) {
        if (!IntervalsClient.isConfigured(this)) return;
        executor.execute(() -> {
            final IntervalsProtocol.WellnessMetrics wm = IntervalsClient.fetchWellnessIfStale(MainActivity.this, force);
            if (wm.valid) {
                runOnUiThread(this::refreshTrainingSummary);
            }
        });
    }

    private void refreshIntervalsCard() {
        if (tvIntervalsStatus == null) return;
        int maxHr = IntervalsClient.getMaxHr(this);
        int restHr = IntervalsClient.getRestingHr(this);
        if (IntervalsClient.isConfigured(this)) {
            String nm = IntervalsClient.getAthleteName(this);
            String autoStr = IntervalsClient.isAutoUploadEnabled(this) ? "Auto-sync ON" : "Manual";
            tvIntervalsStatus.setText((nm.isEmpty() ? "Connected" : nm) + " · " + autoStr + " · " + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(LiquidGlass.C_GREEN);
        } else {
            tvIntervalsStatus.setText("$0 cloud archive & analytics · Zones " + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(LiquidGlass.C_TERTIARY);
        }
        setControlEnabled(btnUploadIntervals, getActiveFitBytesForExport() != null && IntervalsClient.isConfigured(this));
    }

    private void refreshPrivacyCard() {
        if (tvPrivacyStatus == null) return;
        tvPrivacyStatus.setText(PrivacyCropStore.describe(this));
        tvPrivacyStatus.setTextColor(PrivacyCropStore.isEnabled(this) ? LiquidGlass.C_ALPINE : LiquidGlass.C_TERTIARY);
    }

    // ── Direct Head-Unit BLE Sheet (Clock Sync, AGPS Push, Live Settings & Capabilities) ──

    private void startHeadUnitFlow() {
        if (!XossSyncStore.isPaired(this)) {
            showStatus("Pair your XOSS G+ Gen2 first.", LiquidGlass.C_AMBER);
            startPairXossFlow();
            return;
        }
        if (!ensureBlePermissions(4)) return;
        showHeadUnitSheet();
    }

    private void showHeadUnitSheet() {
        final String mac = XossSyncStore.getPairedMac(this);
        final String devName = XossSyncStore.getPairedName(this);
        final GlassBottomSheet sheet = openSheet(devName + " Control", "Direct BLE clock, AGPS & device settings");
        LinearLayout box = sheet.getContentContainer();

        // Status, Hardware & Storage Card
        LinearLayout infoCard = makeGlassCard();
        infoCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        final TextView tvHuStatus = new TextView(this);
        tvHuStatus.setTextColor(LiquidGlass.C_SECONDARY);
        tvHuStatus.setTextSize(13f);
        tvHuStatus.setFontFeatureSettings("tnum");
        tvHuStatus.setLineSpacing(dp(3), 1.0f);
        infoCard.addView(tvHuStatus);

        final TextView tvStorageLine = new TextView(this);
        tvStorageLine.setTextColor(LiquidGlass.C_SECONDARY);
        tvStorageLine.setTextSize(12.5f);
        tvStorageLine.setFontFeatureSettings("tnum");
        tvStorageLine.setPadding(0, dp(6), 0, 0);
        tvStorageLine.setVisibility(View.GONE);
        infoCard.addView(tvStorageLine);

        final TextView tvFeatChips = new TextView(this);
        tvFeatChips.setTextColor(LiquidGlass.C_ALPINE);
        tvFeatChips.setTextSize(11.5f);
        tvFeatChips.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvFeatChips.setPadding(0, dp(6), 0, 0);
        tvFeatChips.setLineSpacing(dp(2), 1.0f);
        tvFeatChips.setVisibility(View.GONE);
        infoCard.addView(tvFeatChips);

        final boolean[] hasReadLive = {false};

        final Runnable updateHuHeader = () -> {
            int bat = XossSyncStore.getDeviceBatteryPct(MainActivity.this);
            String model = XossSyncStore.getDeviceModel(MainActivity.this);
            String fw = XossSyncStore.getDeviceFwRev(MainActivity.this);
            String hw = XossSyncStore.getDeviceHwRev(MainActivity.this);
            StringBuilder topLine = new StringBuilder();
            topLine.append(bat >= 0 ? (bat + "% battery") : "Battery —");
            if (!model.isEmpty()) topLine.append(" · ").append(model);
            if (!fw.isEmpty()) topLine.append(" · FW ").append(fw);
            if (!hw.isEmpty()) topLine.append(" · HW ").append(hw);
            if (model.isEmpty() && fw.isEmpty()) topLine.append(" · ").append(mac);

            long expSec = XossAgpsClient.getDeviceExpireSec(MainActivity.this);
            long lastPushMs = XossAgpsClient.getLastPushMs(MainActivity.this);
            String agpsStr;
            if (expSec > 0L) {
                long daysLeft = (expSec * 1000L - System.currentTimeMillis()) / 86_400_000L;
                agpsStr = daysLeft >= 0
                        ? ("AGPS valid " + daysLeft + "d (" + fmtDateTime.format(new Date(expSec * 1000L)) + ")")
                        : "AGPS expired — push fresh ephemeris";
            } else if (lastPushMs > 0L) {
                agpsStr = "AGPS pushed " + fmtDateTime.format(new Date(lastPushMs));
            } else if (XossAgpsClient.hasFreshCache(MainActivity.this)) {
                agpsStr = "Cached offline.gnss ready to push";
            } else if (hasReadLive[0]) {
                agpsStr = "AGPS ready — configure token or import .gnss";
            } else {
                agpsStr = "Tap Read Unit to inspect live hardware & settings";
            }
            tvHuStatus.setText(topLine.toString() + "\n" + agpsStr);

            XossProtocol.StorageInfo storage = XossSyncStore.getDeviceStorage(MainActivity.this);
            if (storage != null) {
                int usedPct = storage.usedPercent();
                tvStorageLine.setText(String.format(Locale.US,
                        "Storage: %.1f / %.1f MB free (%d%% used · ~%dh left)",
                        storage.remainingMb(), storage.totalMb(), usedPct, storage.remainingHours()));
                tvStorageLine.setTextColor(usedPct >= 90 ? LiquidGlass.C_AMBER : LiquidGlass.C_SECONDARY);
                tvStorageLine.setVisibility(View.VISIBLE);
            } else {
                tvStorageLine.setVisibility(View.GONE);
            }
        };
        updateHuHeader.run();
        box.addView(infoCard);

        // Quick Actions Row: Sync Clock | Push AGPS
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = dp(12);
        actRow.setLayoutParams(arlp);

        final TextView btnSyncClock = makeWhitePill("Sync Clock", false);
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sclp.rightMargin = dp(8);
        btnSyncClock.setLayoutParams(sclp);
        actRow.addView(btnSyncClock);

        final TextView btnPushAgps = makeCoralPill("Push AGPS", false);
        actRow.addView(btnPushAgps, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(actRow);

        // AGPS Source Row: Token Config | Import .gnss
        LinearLayout agpsRow = new LinearLayout(this);
        agpsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aglp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aglp.topMargin = dp(8);
        agpsRow.setLayoutParams(aglp);

        TextView btnAgpsCfg = makeFrostedPill("AGPS Token", false);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        aclp.rightMargin = dp(8);
        btnAgpsCfg.setLayoutParams(aclp);
        btnAgpsCfg.setOnClickListener(v -> showAgpsSourceSheet(updateHuHeader));
        agpsRow.addView(btnAgpsCfg);

        TextView btnImportAgps = makeFrostedPill("Import .gnss", false);
        btnImportAgps.setOnClickListener(v -> openAgpsFilePicker());
        agpsRow.addView(btnImportAgps, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(agpsRow);

        // Head-Unit Settings Card (Read from XOSS -> Edit -> Save to XOSS)
        LinearLayout cfgHdr = new LinearLayout(this);
        cfgHdr.setOrientation(LinearLayout.HORIZONTAL);
        cfgHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chlp.topMargin = dp(18);
        chlp.bottomMargin = dp(8);
        cfgHdr.setLayoutParams(chlp);

        TextView tvCfgTitle = new TextView(this);
        tvCfgTitle.setText("Device Settings");
        tvCfgTitle.setTextColor(LiquidGlass.C_TEXT);
        tvCfgTitle.setTextSize(15.5f);
        tvCfgTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        cfgHdr.addView(tvCfgTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView btnReadUnit = makeFrostedPill("Read Unit", false);
        cfgHdr.addView(btnReadUnit);
        box.addView(cfgHdr);

        final LinearLayout cfgCard = makeGlassCard();
        final TextView tvCfgHint = new TextView(this);
        tvCfgHint.setText("Tap Read Unit while your XOSS is awake to read live settings, bike wheel size, flash storage, and firmware info.");
        tvCfgHint.setTextColor(LiquidGlass.C_TERTIARY);
        tvCfgHint.setTextSize(12.5f);
        tvCfgHint.setPadding(dp(16), dp(14), dp(16), dp(14));
        cfgCard.addView(tvCfgHint);

        final LinearLayout cfgControls = new LinearLayout(this);
        cfgControls.setOrientation(LinearLayout.VERTICAL);
        cfgControls.setVisibility(View.GONE);

        // Auto-Pause switch (verified N8 polarity: 0 = On, 1 = Off)
        final Switch swAutoPause = new Switch(this);
        final View rowAutoPause = makeSheetSwitchRow("Auto-Pause", "Pause recording when stopped", swAutoPause);
        cfgControls.addView(rowAutoPause);

        // Key Tone switch
        final View divKeyTone = makeInsetDivider();
        cfgControls.addView(divKeyTone);
        final Switch swKeyTone = new Switch(this);
        final View rowKeyTone = makeSheetSwitchRow("Key Tone", "Button beep audio", swKeyTone);
        cfgControls.addView(rowKeyTone);

        // Auto-Overwrite switch (verified N8 polarity: 0 = Auto/On, 1 = Off)
        final View divOverwrite = makeInsetDivider();
        cfgControls.addView(divOverwrite);
        final Switch swOverwrite = new Switch(this);
        final View rowOverwrite = makeSheetSwitchRow("Auto-Overwrite", "Overwrite oldest rides when flash is full", swOverwrite);
        cfgControls.addView(rowOverwrite);

        // Backlight segmented (0 = Auto, 1 = Always On, 2 = Off)
        final View divBacklight = makeInsetDivider();
        cfgControls.addView(divBacklight);
        final int[] blState = {0};
        final TextView[] blChips = new TextView[3];
        final View rowBacklight = makeSheetSegmentRow("Backlight", new String[]{"Auto", "On", "Off"}, blChips, blState);
        cfgControls.addView(rowBacklight);

        // Units segmented (0 = Metric, 1 = Imperial)
        final View divUnit = makeInsetDivider();
        cfgControls.addView(divUnit);
        final int[] unitState = {0};
        final TextView[] unitChips = new TextView[2];
        final View rowUnit = makeSheetSegmentRow("Units", new String[]{"Metric (km)", "Imperial (mi)"}, unitChips, unitState);
        cfgControls.addView(rowUnit);

        // Temperature segmented (0 = °C, 1 = °F)
        final View divTemp = makeInsetDivider();
        cfgControls.addView(divTemp);
        final int[] tempState = {0};
        final TextView[] tempChips = new TextView[2];
        final View rowTemp = makeSheetSegmentRow("Temperature", new String[]{"°C", "°F"}, tempChips, tempState);
        cfgControls.addView(rowTemp);

        // Clock Format segmented (0 = 24h, 1 = 12h)
        final View divTimeFmt = makeInsetDivider();
        cfgControls.addView(divTimeFmt);
        final int[] timeFmtState = {0};
        final TextView[] timeFmtChips = new TextView[2];
        final View rowTimeFmt = makeSheetSegmentRow("Clock Format", new String[]{"24-Hour", "12-Hour"}, timeFmtChips, timeFmtState);
        cfgControls.addView(rowTimeFmt);

        // GNSS Mode segmented (ONLY shown on head units whose settings.json exposes gps_model)
        final View divGps = makeInsetDivider();
        cfgControls.addView(divGps);
        final int[] gpsState = {0};
        final TextView[] gpsChips = new TextView[2];
        final View rowGps = makeSheetSegmentRow("GNSS Mode", new String[]{"GPS Only", "Multi-GNSS"}, gpsChips, gpsState);
        cfgControls.addView(rowGps);

        // Wheel size row (populated from gear_profile.json on N8, or legacy settings.wheel_size)
        final View divWheel = makeInsetDivider();
        cfgControls.addView(divWheel);
        final LinearLayout wheelRow = new LinearLayout(this);
        wheelRow.setOrientation(LinearLayout.HORIZONTAL);
        wheelRow.setGravity(Gravity.CENTER_VERTICAL);
        wheelRow.setPadding(dp(16), dp(10), dp(14), dp(12));
        final TextView tvWheel = new TextView(this);
        tvWheel.setText("Wheel (mm)");
        tvWheel.setTextColor(LiquidGlass.C_TEXT);
        tvWheel.setTextSize(14f);
        wheelRow.addView(tvWheel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final EditText etWheel = makeSheetInput("2096", "", InputType.TYPE_CLASS_NUMBER);
        etWheel.setMinWidth(dp(96));
        etWheel.setGravity(Gravity.END);
        wheelRow.addView(etWheel);
        cfgControls.addView(wheelRow);

        final View[] settingRows = {
                rowAutoPause, rowKeyTone, rowOverwrite, rowBacklight,
                rowUnit, rowTemp, rowTimeFmt, rowGps, wheelRow
        };
        final View[] settingDivs = {
                null, divKeyTone, divOverwrite, divBacklight,
                divUnit, divTemp, divTimeFmt, divGps, divWheel
        };

        cfgCard.addView(cfgControls);
        box.addView(cfgCard);

        final TextView btnSaveCfg = makeWhitePill("Save Settings to XOSS", true);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.topMargin = dp(12);
        btnSaveCfg.setLayoutParams(svlp);
        btnSaveCfg.setVisibility(View.GONE);
        box.addView(btnSaveCfg);

        final XossProtocol.DeviceSettings[] loadedSettings = {null};
        final XossProtocol.GearProfile[] loadedGear = {null};
        final int[] initialGearWheel = {0};

        btnSyncClock.setOnClickListener(v -> {
            setControlEnabled(btnSyncClock, false);
            tvHuStatus.setText("Syncing phone clock to " + devName + "...");
            executor.execute(() -> {
                XossBleClient client = new XossBleClient(MainActivity.this,
                        msg -> runOnUiThread(() -> tvHuStatus.setText(msg)));
                final XossBleClient.OpResult res = client.syncDeviceTime(mac);
                runOnUiThread(() -> {
                    setControlEnabled(btnSyncClock, true);
                    updateHuHeader.run();
                    showStatus(res.message, res.success ? LiquidGlass.C_GREEN : LiquidGlass.C_AMBER);
                });
            });
        });

        btnPushAgps.setOnClickListener(v -> {
            if (XossAgpsClient.getUbloxToken(MainActivity.this).isEmpty()
                    && XossAgpsClient.getXossToken(MainActivity.this).isEmpty()
                    && XossAgpsClient.loadCachedGnss(MainActivity.this) == null) {
                showAgpsSourceSheet(updateHuHeader);
                return;
            }
            setControlEnabled(btnPushAgps, false);
            tvHuStatus.setText("Preparing offline.gnss ephemeris...");
            executor.execute(() -> {
                try {
                    byte[] gnss = XossAgpsClient.hasFreshCache(MainActivity.this)
                            ? XossAgpsClient.loadCachedGnss(MainActivity.this)
                            : XossAgpsClient.downloadFreshAgps(MainActivity.this);
                    XossBleClient client = new XossBleClient(MainActivity.this, new XossBleClient.ProgressListener() {
                        @Override
                        public void onProgress(String msg) {
                            runOnUiThread(() -> tvHuStatus.setText(msg));
                        }

                        @Override
                        public void onTransferProgress(String fileName, int percent, int bytesDone, int totalBytes) {
                            runOnUiThread(() -> tvHuStatus.setText(String.format(Locale.US,
                                    "Uploading %s · %d%% (%d/%d KB)", fileName, percent,
                                    Math.max(1, bytesDone / 1024), Math.max(1, totalBytes / 1024))));
                        }
                    });
                    final XossBleClient.OpResult res = client.pushAgpsFile(mac, gnss);
                    runOnUiThread(() -> {
                        setControlEnabled(btnPushAgps, true);
                        updateHuHeader.run();
                        showStatus(res.message, res.success ? LiquidGlass.C_GREEN : LiquidGlass.C_AMBER);
                    });
                } catch (final Exception e) {
                    runOnUiThread(() -> {
                        setControlEnabled(btnPushAgps, true);
                        updateHuHeader.run();
                        showStatus("AGPS error: " + e.getMessage(), LiquidGlass.C_RED);
                    });
                }
            });
        });

        btnReadUnit.setOnClickListener(v -> {
            setControlEnabled(btnReadUnit, false);
            tvHuStatus.setText("Reading hardware, storage & settings from " + devName + "...");
            executor.execute(() -> {
                XossBleClient client = new XossBleClient(MainActivity.this,
                        msg -> runOnUiThread(() -> tvHuStatus.setText(msg)));
                final XossBleClient.HeadUnitInfo info = client.readHeadUnitInfo(mac);
                runOnUiThread(() -> {
                    setControlEnabled(btnReadUnit, true);
                    if (info.connected) hasReadLive[0] = true;
                    refreshXossBleCard();
                    updateHuHeader.run();

                    // Build real bike, rider & capability badges from live head-unit files
                    List<String> metaParts = new ArrayList<>();
                    if (info.gearProfile != null) {
                        StringBuilder b = new StringBuilder("Bike");
                        if (!info.gearProfile.bikeName.isEmpty()) {
                            b.append(": ").append(info.gearProfile.bikeName);
                        }
                        List<String> specs = new ArrayList<>();
                        if (info.gearProfile.wheelSizeMm > 0) specs.add(info.gearProfile.wheelSizeMm + " mm");
                        if (info.gearProfile.weightGrams > 0) {
                            specs.add(String.format(Locale.US, "%.1f kg", info.gearProfile.weightGrams / 1000.0));
                        }
                        if (!specs.isEmpty()) {
                            b.append(" (");
                            for (int i = 0; i < specs.size(); i++) {
                                if (i > 0) b.append(" · ");
                                b.append(specs.get(i));
                            }
                            b.append(")");
                        }
                        metaParts.add(b.toString());
                    }
                    if (info.userProfile != null) {
                        if (info.userProfile.maxHr > 0) metaParts.add("Max HR " + info.userProfile.maxHr);
                        if (info.userProfile.lthr > 0) metaParts.add("LTHR " + info.userProfile.lthr);
                        if (info.userProfile.ftp > 0) metaParts.add("FTP " + info.userProfile.ftp + "W");
                    }
                    if (info.features != null) {
                        metaParts.addAll(info.features.summaryTags());
                    }
                    if (!metaParts.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < metaParts.size(); i++) {
                            if (i > 0) sb.append(" · ");
                            sb.append(metaParts.get(i));
                        }
                        tvFeatChips.setText(sb.toString());
                        tvFeatChips.setVisibility(View.VISIBLE);
                    } else {
                        tvFeatChips.setVisibility(View.GONE);
                    }

                    if (info.settings != null) {
                        loadedSettings[0] = info.settings;
                        loadedGear[0] = info.gearProfile;
                        initialGearWheel[0] = info.gearProfile != null ? info.gearProfile.wheelSizeMm : 0;

                        rowAutoPause.setVisibility(info.settings.hasAutoPause ? View.VISIBLE : View.GONE);
                        swAutoPause.setChecked(info.settings.isAutoPauseOn());

                        rowKeyTone.setVisibility(info.settings.hasKeytone ? View.VISIBLE : View.GONE);
                        swKeyTone.setChecked(info.settings.keytone);

                        rowOverwrite.setVisibility(info.settings.hasOverwrite ? View.VISIBLE : View.GONE);
                        swOverwrite.setChecked(info.settings.isOverwriteOn());

                        rowBacklight.setVisibility(info.settings.hasBacklight ? View.VISIBLE : View.GONE);
                        blState[0] = Math.max(0, Math.min(2, info.settings.backlight));
                        refreshSegmentVisuals(blChips, blState[0]);

                        rowUnit.setVisibility(info.settings.hasUnit ? View.VISIBLE : View.GONE);
                        unitState[0] = info.settings.unit != 0 ? 1 : 0;
                        refreshSegmentVisuals(unitChips, unitState[0]);

                        rowTemp.setVisibility(info.settings.hasTemperatureUnit ? View.VISIBLE : View.GONE);
                        tempState[0] = info.settings.temperatureUnit != 0 ? 1 : 0;
                        refreshSegmentVisuals(tempChips, tempState[0]);

                        rowTimeFmt.setVisibility(info.settings.hasTimeFormatter ? View.VISIBLE : View.GONE);
                        timeFmtState[0] = info.settings.timeFormatter != 0 ? 1 : 0;
                        refreshSegmentVisuals(timeFmtChips, timeFmtState[0]);

                        rowGps.setVisibility(info.settings.hasGpsModel ? View.VISIBLE : View.GONE);
                        gpsState[0] = info.settings.gpsModel != 0 ? 1 : 0;
                        refreshSegmentVisuals(gpsChips, gpsState[0]);

                        boolean showWheel = (info.gearProfile != null && info.gearProfile.wheelSizeMm > 0)
                                || info.settings.hasWheelSize;
                        wheelRow.setVisibility(showWheel ? View.VISIBLE : View.GONE);
                        if (info.gearProfile != null && info.gearProfile.wheelSizeMm > 0) {
                            tvWheel.setText(info.gearProfile.bikeName.isEmpty()
                                    ? "Wheel (mm)"
                                    : ("Wheel · " + info.gearProfile.bikeName + " (mm)"));
                            etWheel.setText(String.valueOf(info.gearProfile.wheelSizeMm));
                        } else if (info.settings.hasWheelSize) {
                            tvWheel.setText("Wheel (mm)");
                            etWheel.setText(info.settings.wheelSizeMm > 0 ? String.valueOf(info.settings.wheelSizeMm) : "");
                        }

                        // Sync inset dividers cleanly so only visible adjacent rows have dividers
                        boolean seenVisible = false;
                        for (int i = 0; i < settingRows.length; i++) {
                            boolean vis = settingRows[i].getVisibility() == View.VISIBLE;
                            if (settingDivs[i] != null) {
                                settingDivs[i].setVisibility(vis && seenVisible ? View.VISIBLE : View.GONE);
                            }
                            if (vis) seenVisible = true;
                        }

                        tvCfgHint.setVisibility(View.GONE);
                        cfgControls.setVisibility(View.VISIBLE);
                        btnSaveCfg.setVisibility(View.VISIBLE);
                    }
                    showStatus(info.message, info.connected ? LiquidGlass.C_GREEN : LiquidGlass.C_AMBER);
                });
            });
        });

        btnSaveCfg.setOnClickListener(v -> {
            if (loadedSettings[0] == null) return;
            final XossProtocol.DeviceSettings s = loadedSettings[0];
            if (s.hasAutoPause) s.setAutoPauseOn(swAutoPause.isChecked());
            if (s.hasKeytone) s.keytone = swKeyTone.isChecked();
            if (s.hasOverwrite) s.setOverwriteOn(swOverwrite.isChecked());
            if (s.hasBacklight) s.backlight = blState[0];
            if (s.hasUnit) s.unit = unitState[0];
            if (s.hasTemperatureUnit) s.temperatureUnit = tempState[0];
            if (s.hasTimeFormatter) s.timeFormatter = timeFmtState[0];
            if (s.hasGpsModel) s.gpsModel = gpsState[0];

            XossProtocol.GearProfile gearToSave = null;
            int parsedWheel = 0;
            String wStr = etWheel.getText().toString().trim();
            if (wheelRow.getVisibility() == View.VISIBLE && !wStr.isEmpty()) {
                try {
                    parsedWheel = Integer.parseInt(wStr);
                } catch (NumberFormatException ignored) {}
                if (parsedWheel < 500 || parsedWheel > 3500) {
                    showStatus("Wheel circumference must be 500–3500 mm.", LiquidGlass.C_AMBER);
                    return;
                }
                if (loadedGear[0] != null) {
                    if (parsedWheel != initialGearWheel[0]) {
                        loadedGear[0].wheelSizeMm = parsedWheel;
                        gearToSave = loadedGear[0];
                    }
                } else if (s.hasWheelSize) {
                    s.wheelSizeMm = parsedWheel;
                }
            }
            final XossProtocol.GearProfile finalGear = gearToSave;
            final int savedWheel = parsedWheel;

            setControlEnabled(btnSaveCfg, false);
            tvHuStatus.setText("Uploading settings to " + devName + "...");
            executor.execute(() -> {
                XossBleClient client = new XossBleClient(MainActivity.this,
                        msg -> runOnUiThread(() -> tvHuStatus.setText(msg)));
                final XossBleClient.OpResult res = client.writeDeviceSettings(mac, s, finalGear);
                runOnUiThread(() -> {
                    setControlEnabled(btnSaveCfg, true);
                    if (res.success && finalGear != null && savedWheel >= 500) {
                        initialGearWheel[0] = savedWheel;
                    }
                    updateHuHeader.run();
                    showStatus(res.message, res.success ? LiquidGlass.C_GREEN : LiquidGlass.C_AMBER);
                });
            });
        });

        sheet.show();
    }

    private LinearLayout makeSheetSwitchRow(String title, String sub, Switch sw) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(11), dp(14), dp(11));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(LiquidGlass.C_TEXT);
        t1.setTextSize(14.5f);
        col.addView(t1);
        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextColor(LiquidGlass.C_TERTIARY);
        t2.setTextSize(11.5f);
        col.addView(t2);
        sw.setContentDescription(title + ". " + sub);
        row.addView(col);
        row.addView(sw);
        return row;
    }

    private LinearLayout makeSheetSegmentRow(String title, String[] labels, final TextView[] outChips, final int[] state) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(10), dp(16), dp(12));
        TextView lbl = new TextView(this);
        lbl.setText(title);
        lbl.setTextColor(LiquidGlass.C_TERTIARY);
        lbl.setTextSize(12f);
        wrap.addView(lbl);

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(LiquidGlass.well(this, 12f));
        track.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(6);
        track.setLayoutParams(tlp);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView tv = makeMiniSegment(labels[i], state[0] == i);
            tv.setGravity(Gravity.CENTER);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tv.setOnClickListener(v -> {
                state[0] = idx;
                refreshSegmentVisuals(outChips, idx);
            });
            outChips[i] = tv;
            track.addView(tv);
        }
        wrap.addView(track);
        return wrap;
    }

    private void refreshSegmentVisuals(TextView[] chips, int activeIdx) {
        for (int i = 0; i < chips.length; i++) {
            if (chips[i] == null) continue;
            boolean sel = (i == activeIdx);
            chips[i].setSelected(sel);
            chips[i].setBackground(sel ? LiquidGlass.activeChip(this, 9f) : null);
            chips[i].setTextColor(sel ? LiquidGlass.C_TEXT : LiquidGlass.C_TERTIARY);
        }
    }

    private void showAgpsSourceSheet(final Runnable onUpdated) {
        GlassBottomSheet sheet = openSheet("AGPS Ephemeris Source",
                "For 3-second satellite lock on XOSS G+ Gen2");
        LinearLayout box = sheet.getContentContainer();

        TextView help = new TextView(this);
        help.setText("Paste a free u-blox Thingstream AssistNow Offline token (recommended) or an optional XOSS API token, or import any offline.gnss / .ubx file directly.");
        help.setTextColor(LiquidGlass.C_SECONDARY);
        help.setTextSize(13f);
        help.setLineSpacing(dp(3), 1.0f);
        help.setPadding(dp(4), 0, dp(4), dp(14));
        box.addView(help);

        final EditText etUblox = makeSheetInput("u-blox AssistNow Offline Token (free)",
                XossAgpsClient.getUbloxToken(this),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.bottomMargin = dp(10);
        box.addView(etUblox, ulp);

        final EditText etXossTok = makeSheetInput("Optional XOSS Account Token",
                XossAgpsClient.getXossToken(this),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(etXossTok, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView btnSave = makeWhitePill("Save AGPS Source", true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(16);
        btnSave.setLayoutParams(slp);
        btnSave.setOnClickListener(v -> {
            XossAgpsClient.setUbloxToken(MainActivity.this, etUblox.getText().toString().trim());
            XossAgpsClient.setXossToken(MainActivity.this, etXossTok.getText().toString().trim());
            sheet.dismiss();
            if (onUpdated != null) onUpdated.run();
            showStatus("Saved AGPS source. Tap Push AGPS to send to XOSS.", LiquidGlass.C_GREEN);
        });
        box.addView(btnSave);

        TextView btnFile = makeFrostedPill("Import Local offline.gnss / .ubx", true);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(10);
        btnFile.setLayoutParams(flp);
        btnFile.setOnClickListener(v -> {
            sheet.dismiss();
            openAgpsFilePicker();
        });
        box.addView(btnFile);
        sheet.show();
    }

    private void openAgpsFilePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PICK_AGPS);
    }

    private void importAgpsFromUri(final Uri uri) {
        showStatus("Importing AGPS file...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                byte[] data = readAllBytes(uri);
                XossAgpsClient.saveCachedGnss(MainActivity.this, data);
                runOnUiThread(() -> showStatus(String.format(Locale.US,
                        "Cached AGPS (%d KB) — open Head Unit → Push AGPS.", Math.max(1, data.length / 1024)),
                        LiquidGlass.C_GREEN));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("AGPS import failed: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    // ── .fit Power Tools Sheet (Visual Trim, Car-Tail Snap, Stitch, GPX Export) ──

    private void showFitToolsSheet() {
        if (currentRawFit == null || currentFitSummary == null) return;
        final FitHrInjector.FitSummary sum = currentFitSummary;
        final GlassBottomSheet sheet = openSheet("FIT Power Tools", currentFitFilename);
        LinearLayout box = sheet.getContentContainer();

        // 1. Visual Dual-Handle Trim Card
        LinearLayout trimCard = makeGlassCard();
        trimCard.setPadding(dp(14), dp(14), dp(14), dp(14));

        TextView tvTrimHdr = new TextView(this);
        tvTrimHdr.setText("Trim Start & End");
        tvTrimHdr.setTextColor(LiquidGlass.C_TEXT);
        tvTrimHdr.setTextSize(15f);
        tvTrimHdr.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        trimCard.addView(tvTrimHdr);

        final TextView tvTrimReadout = new TextView(this);
        tvTrimReadout.setTextColor(LiquidGlass.C_SECONDARY);
        tvTrimReadout.setTextSize(12.5f);
        tvTrimReadout.setFontFeatureSettings("tnum");
        tvTrimReadout.setPadding(0, dp(3), 0, dp(8));
        trimCard.addView(tvTrimReadout);

        final FitTrimSliderView slider = new FitTrimSliderView(this);
        slider.setBackground(LiquidGlass.well(this, 14f));
        slider.setData(sum.speedSparklineKmh, sum.elevationSparklineM, sum.recordCount, 0, Math.max(0, sum.recordCount - 1));
        trimCard.addView(slider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable updateTrimReadout = () -> {
            int sIdx = slider.getStartIdx();
            int eIdx = slider.getEndIdx();
            double d0 = (sIdx < sum.seriesDistM.length) ? sum.seriesDistM[sIdx] / 1000.0 : 0.0;
            double d1 = (eIdx < sum.seriesDistM.length) ? sum.seriesDistM[eIdx] / 1000.0 : (sum.sessionDistanceM / 1000.0);
            double spanKm = Math.max(0.0, d1 - d0);
            long durSec = (sIdx < sum.seriesTimeSec.length && eIdx < sum.seriesTimeSec.length)
                    ? Math.max(0L, sum.seriesTimeSec[eIdx] - sum.seriesTimeSec[sIdx])
                    : (long) sum.effectiveElapsedSec();
            tvTrimReadout.setText(String.format(Locale.US,
                    "Keep %.2f → %.2f km (%.2f km · %s)", d0, d1, spanKm, formatDurationSec(durSec)));
        };
        updateTrimReadout.run();
        slider.setOnRangeChangedListener((s, e) -> updateTrimReadout.run());

        // Auto-detect > 55 km/h car-drive tail
        final int carTailIdx = FitHrInjector.suggestCarTrimEndIndex(sum.seriesSpeedMps);
        if (carTailIdx > 5 && carTailIdx < sum.recordCount - 5) {
            TextView btnSnapCar = makeFrostedPill("Car Drive Detected (>55 km/h) · Snap End Handle", false);
            btnSnapCar.setTextColor(LiquidGlass.C_AMBER);
            LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sclp.topMargin = dp(10);
            btnSnapCar.setLayoutParams(sclp);
            btnSnapCar.setOnClickListener(v -> {
                slider.setData(sum.speedSparklineKmh, sum.elevationSparklineM, sum.recordCount,
                        slider.getStartIdx(), carTailIdx);
                updateTrimReadout.run();
            });
            trimCard.addView(btnSnapCar);
        }

        TextView btnApplyTrim = makeCoralPill("Apply Trim", true);
        LinearLayout.LayoutParams atlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atlp.topMargin = dp(12);
        btnApplyTrim.setLayoutParams(atlp);
        btnApplyTrim.setOnClickListener(v -> {
            final int sIdx = slider.getStartIdx();
            final int eIdx = slider.getEndIdx();
            if (sIdx == 0 && eIdx >= sum.recordCount - 1) {
                showStatus("Drag left or right handle to trim.", LiquidGlass.C_AMBER);
                return;
            }
            final byte[] rawSnap = currentRawFit;
            final String oldName = currentFitFilename;
            sheet.dismiss();
            showStatus("Trimming .fit file...", LiquidGlass.C_TEXT);
            executor.execute(() -> {
                try {
                    FitHrInjector.PrivacyCropResult res = FitHrInjector.trimByIndexRange(rawSnap, sIdx, eIdx);
                    byte[] trimmed = res.croppedFit;
                    FitHrInjector.FitSummary newSum = FitHrInjector.inspect(
                            trimmed, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                    String base = oldName.replaceAll("(?i)\\.fit$", "");
                    String newName = base.endsWith("_trimmed") ? (base + ".fit") : (base + "_trimmed.fit");
                    runOnUiThread(() -> applyLoadedFit(trimmed, newName, newSum,
                            String.format(Locale.US, "Trimmed %d start + %d end points (%.2f km).",
                                    res.trimmedStartRecords, res.trimmedEndRecords, newSum.sessionDistanceM / 1000.0)));
                } catch (final Exception e) {
                    runOnUiThread(() -> showStatus("Trim failed: " + e.getMessage(), LiquidGlass.C_RED));
                }
            });
        });
        trimCard.addView(btnApplyTrim);
        box.addView(trimCard);

        // 2. Stitch & GPX Export Row
        LinearLayout toolsRow = new LinearLayout(this);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.topMargin = dp(12);
        toolsRow.setLayoutParams(trlp);

        TextView btnStitch = makeFrostedPill("Stitch Another .fit", false);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stlp.rightMargin = dp(8);
        btnStitch.setLayoutParams(stlp);
        btnStitch.setOnClickListener(v -> {
            sheet.dismiss();
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK_STITCH_FIT);
        });
        toolsRow.addView(btnStitch);

        TextView btnGpx = makeWhitePill("Export .gpx", false);
        btnGpx.setOnClickListener(v -> {
            sheet.dismiss();
            exportCurrentRideAsGpx();
        });
        toolsRow.addView(btnGpx, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(toolsRow);

        sheet.show();
    }

    private void stitchSecondFitFromUri(final Uri uri) {
        if (currentRawFit == null) return;
        final byte[] firstFit = currentRawFit;
        final String baseName = currentFitFilename.replaceAll("(?i)\\.fit$", "");
        showStatus("Stitching two .fit rides chronologically...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                byte[] secondFit = readAllBytes(uri);
                byte[] stitched = FitHrInjector.stitchFits(firstFit, secondFit);
                FitHrInjector.FitSummary newSum = FitHrInjector.inspect(
                        stitched, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                String outName = baseName + "_stitched.fit";
                runOnUiThread(() -> applyLoadedFit(stitched, outName, newSum,
                        String.format(Locale.US, "Stitched rides → %.2f km (%d records).",
                                newSum.sessionDistanceM / 1000.0, newSum.recordCount)));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Stitch failed: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    private void exportCurrentRideAsGpx() {
        byte[] fit = getActiveFitBytesForExport();
        if (fit == null) fit = currentRawFit;
        if (fit == null) return;
        final byte[] fitSnap = fit;
        final String title = (etRideTitle != null && etRideTitle.getText() != null && !etRideTitle.getText().toString().trim().isEmpty())
                ? etRideTitle.getText().toString().trim() : "XOSS Ride";
        final String gpxName = buildOutputFilename().replaceAll("(?i)\\.fit$", ".gpx");
        showStatus("Exporting " + gpxName + "...", LiquidGlass.C_TEXT);
        executor.execute(() -> {
            try {
                String xml = FitGpxExporter.toGpxXml(fitSnap, title);
                byte[] xmlBytes = xml.getBytes(StandardCharsets.UTF_8);
                // Save to Downloads/XOSS_Merged/
                XossSyncStore.saveToDownloads(MainActivity.this, gpxName, xmlBytes);
                // Save to provider dir for Share Sheet
                File out = new File(MergedFitProvider.getGpxExportDir(MainActivity.this), XossSyncStore.sanitizeFileName(gpxName));
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                    fos.write(xmlBytes);
                }
                final Uri uri = MergedFitProvider.uriForGpxExport(out.getName());
                runOnUiThread(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/gpx+xml");
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Share GPX Track"));
                    showStatus("Saved Downloads/XOSS_Merged/" + gpxName, LiquidGlass.C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("GPX export failed: " + e.getMessage(), LiquidGlass.C_RED));
            }
        });
    }

    // ── Free Strava-Pro Ride Insights & Open-Meteo Weather ───────────────────

    private void fetchWeatherAsync(final FitHrInjector.FitSummary summary) {
        if (summary == null || Double.isNaN(summary.startLatDeg) || summary.firstTimestampUnixSec <= 0L) {
            return;
        }
        final double lat = !Double.isNaN(summary.midLatDeg) ? summary.midLatDeg : summary.startLatDeg;
        final double lon = !Double.isNaN(summary.midLonDeg) ? summary.midLonDeg : summary.startLonDeg;
        final long midTs = summary.lastTimestampUnixSec > summary.firstTimestampUnixSec
                ? (summary.firstTimestampUnixSec + summary.lastTimestampUnixSec) / 2L
                : summary.firstTimestampUnixSec;
        final double bearing = summary.rideBearingDeg;
        final long expectedStart = summary.firstTimestampUnixSec;

        executor.execute(() -> {
            final WeatherProtocol.RideWeather w = WeatherClient.fetchOrLoadCached(
                    MainActivity.this, lat, lon, midTs, bearing);
            if (w != null) {
                runOnUiThread(() -> {
                    if (currentFitSummary != null && currentFitSummary.firstTimestampUnixSec == expectedStart) {
                        currentWeather = w;
                        if (tvWeatherBadge != null) {
                            tvWeatherBadge.setText(w.compactBadge());
                            tvWeatherBadge.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        });
    }

    private void refreshRideInsights() {
        if (insightsSectionWrap == null || insightsBody == null || currentFitSummary == null) {
            if (insightsSectionWrap != null) insightsSectionWrap.setVisibility(View.GONE);
            return;
        }
        FitHrInjector.FitSummary s = currentFitSummary;
        RideInsights.InsightsReport rep = (currentMerge != null && currentMerge.insights != null)
                ? currentMerge.insights : s.nativeInsights;

        // 1. Repeat-Route PR Match Banner
        int avgHr = currentMerge != null ? currentMerge.avgBpm : s.nativeAvgBpm;
        RideInsights.RouteFingerprint curFp = new RideInsights.RouteFingerprint(
                currentFitFilename, s.firstTimestampUnixSec * 1000L,
                s.sessionDistanceM / 1000.0, s.effectiveMovingSec(), s.avgSpeedKmh, avgHr,
                s.startLatDeg, s.startLonDeg, s.midLatDeg, s.midLonDeg, s.endLatDeg, s.endLonDeg);
        RideInsights.RouteMatchResult match = RideInsights.matchRepeatRoute(
                curFp, RideArchiveStore.loadRouteFingerprints(this));
        if (match != null && tvRoutePrBanner != null) {
            String hrPart = match.hrDeltaVsBestBpm != 0
                    ? String.format(Locale.US, " · %+d bpm", match.hrDeltaVsBestBpm) : "";
            if (match.isPr) {
                tvRoutePrBanner.setText(String.format(Locale.US,
                        "★ Route PR · %+.1f km/h vs best%s (%d prior)",
                        match.speedDeltaVsBestKmh, hrPart, match.priorCount));
                tvRoutePrBanner.setTextColor(LiquidGlass.C_GREEN);
                tvRoutePrBanner.setBackground(LiquidGlass.tintedGlass(this,
                        Color.parseColor("#2A34D399"), Color.parseColor("#1434D399"),
                        Color.parseColor("#4434D399"), 13f));
            } else {
                tvRoutePrBanner.setText(String.format(Locale.US,
                        "Repeat Route · %+.1f km/h vs PR%s (%d prior)",
                        match.speedDeltaVsBestKmh, hrPart, match.priorCount));
                tvRoutePrBanner.setTextColor(LiquidGlass.C_ALPINE);
                tvRoutePrBanner.setBackground(LiquidGlass.tintedGlass(this,
                        Color.parseColor("#2638BDF8"), Color.parseColor("#1238BDF8"),
                        Color.parseColor("#4438BDF8"), 13f));
            }
            tvRoutePrBanner.setVisibility(View.VISIBLE);
        } else if (tvRoutePrBanner != null) {
            tvRoutePrBanner.setVisibility(View.GONE);
        }

        insightsBody.removeAllViews();
        boolean hasAny = (match != null) || (currentWeather != null);

        if (rep != null) {
            // 2. Best Speed Splits + Peak HR compact chips
            if (!rep.bestSplits.isEmpty() || !rep.peakHrs.isEmpty()) {
                hasAny = true;
                LinearLayout grid = new LinearLayout(this);
                grid.setOrientation(LinearLayout.VERTICAL);
                grid.setBackground(LiquidGlass.well(this, 14f));
                grid.setPadding(dp(12), dp(10), dp(12), dp(10));

                if (!rep.bestSplits.isEmpty()) {
                    TextView lSp = new TextView(this);
                    lSp.setText("BEST EFFORTS");
                    lSp.setTextColor(LiquidGlass.C_TERTIARY);
                    lSp.setTextSize(10.5f);
                    lSp.setLetterSpacing(0.06f);
                    lSp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    grid.addView(lSp);

                    LinearLayout splitRow = new LinearLayout(this);
                    splitRow.setOrientation(LinearLayout.HORIZONTAL);
                    splitRow.setPadding(0, dp(4), 0, rep.peakHrs.isEmpty() ? 0 : dp(10));
                    for (RideInsights.BestSplit sp : rep.bestSplits) {
                        LinearLayout cell = new LinearLayout(this);
                        cell.setOrientation(LinearLayout.VERTICAL);
                        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        TextView t1 = new TextView(this);
                        t1.setText(sp.label);
                        t1.setTextColor(LiquidGlass.C_TERTIARY);
                        t1.setTextSize(11f);
                        cell.addView(t1);
                        TextView t2 = new TextView(this);
                        t2.setText(RideInsights.formatSplitTime(sp.elapsedSec));
                        t2.setTextColor(LiquidGlass.C_TEXT);
                        t2.setTextSize(14.5f);
                        t2.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                        t2.setFontFeatureSettings("tnum");
                        cell.addView(t2);
                        TextView t3 = new TextView(this);
                        t3.setText(String.format(Locale.US, "%.1f km/h", sp.speedKmh));
                        t3.setTextColor(LiquidGlass.C_ALPINE);
                        t3.setTextSize(10.5f);
                        t3.setFontFeatureSettings("tnum");
                        cell.addView(t3);
                        splitRow.addView(cell);
                    }
                    grid.addView(splitRow);
                }

                if (!rep.peakHrs.isEmpty()) {
                    TextView lHr = new TextView(this);
                    lHr.setText("PEAK HEART RATE");
                    lHr.setTextColor(LiquidGlass.C_TERTIARY);
                    lHr.setTextSize(10.5f);
                    lHr.setLetterSpacing(0.06f);
                    lHr.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    grid.addView(lHr);

                    LinearLayout pkRow = new LinearLayout(this);
                    pkRow.setOrientation(LinearLayout.HORIZONTAL);
                    pkRow.setPadding(0, dp(4), 0, 0);
                    for (RideInsights.PeakHr pk : rep.peakHrs) {
                        LinearLayout cell = new LinearLayout(this);
                        cell.setOrientation(LinearLayout.VERTICAL);
                        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        TextView t1 = new TextView(this);
                        t1.setText(pk.label);
                        t1.setTextColor(LiquidGlass.C_TERTIARY);
                        t1.setTextSize(11f);
                        cell.addView(t1);
                        TextView t2 = new TextView(this);
                        t2.setText(pk.avgBpm + " bpm");
                        t2.setTextColor(LiquidGlass.C_PINK);
                        t2.setTextSize(14.5f);
                        t2.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                        t2.setFontFeatureSettings("tnum");
                        cell.addView(t2);
                        pkRow.addView(cell);
                    }
                    grid.addView(pkRow);
                }
                insightsBody.addView(grid);
            }

            // 3. Aerobic Decoupling Row
            if (rep.decoupling != null && rep.decoupling.valid) {
                hasAny = true;
                LinearLayout decRow = new LinearLayout(this);
                decRow.setOrientation(LinearLayout.HORIZONTAL);
                decRow.setGravity(Gravity.CENTER_VERTICAL);
                decRow.setPadding(dp(2), dp(12), dp(2), dp(4));

                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView t1 = new TextView(this);
                t1.setText(String.format(Locale.US, "Aerobic Drift · %+.1f%%", rep.decoupling.driftPct));
                t1.setTextColor(LiquidGlass.C_TEXT);
                t1.setTextSize(14f);
                t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                t1.setFontFeatureSettings("tnum");
                col.addView(t1);

                TextView t2 = new TextView(this);
                t2.setText(String.format(Locale.US, "1st %.1f km/h @ %d bpm → 2nd %.1f km/h @ %d bpm",
                        rep.decoupling.firstHalfKmh, rep.decoupling.firstHalfHr,
                        rep.decoupling.secondHalfKmh, rep.decoupling.secondHalfHr));
                t2.setTextColor(LiquidGlass.C_TERTIARY);
                t2.setTextSize(11.5f);
                t2.setFontFeatureSettings("tnum");
                t2.setPadding(0, dp(2), 0, 0);
                col.addView(t2);
                decRow.addView(col);

                int dCol = rep.decoupling.driftPct < 5.0 ? LiquidGlass.C_GREEN
                        : (rep.decoupling.driftPct < 8.5 ? LiquidGlass.C_AMBER : LiquidGlass.C_RED);
                TextView badge = makeFrostedPill(rep.decoupling.ratingLabel(), false);
                badge.setTextColor(dCol);
                badge.setTextSize(11f);
                badge.setMinHeight(dp(26));
                badge.setPadding(dp(10), dp(4), dp(10), dp(4));
                decRow.addView(badge);
                insightsBody.addView(decRow);
            }

            // 4. Auto-Detected Climbs
            if (!rep.climbs.isEmpty()) {
                hasAny = true;
                TextView lCl = new TextView(this);
                lCl.setText("CLIMBS DETECTED");
                lCl.setTextColor(LiquidGlass.C_TERTIARY);
                lCl.setTextSize(10.5f);
                lCl.setLetterSpacing(0.06f);
                lCl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                lCl.setPadding(dp(2), dp(12), dp(2), dp(6));
                insightsBody.addView(lCl);

                for (int i = 0; i < rep.climbs.size(); i++) {
                    RideInsights.ClimbSegment cl = rep.climbs.get(i);
                    LinearLayout cRow = new LinearLayout(this);
                    cRow.setOrientation(LinearLayout.HORIZONTAL);
                    cRow.setGravity(Gravity.CENTER_VERTICAL);
                    cRow.setBackground(LiquidGlass.well(this, 12f));
                    cRow.setPadding(dp(12), dp(9), dp(12), dp(9));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) clp.topMargin = dp(6);
                    cRow.setLayoutParams(clp);

                    TextView cat = new TextView(this);
                    cat.setText(cl.categoryLabel());
                    cat.setTextColor(LiquidGlass.C_CORAL_START);
                    cat.setTextSize(12f);
                    cat.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    cat.setMinWidth(dp(48));
                    cRow.addView(cat);

                    LinearLayout cCol = new LinearLayout(this);
                    cCol.setOrientation(LinearLayout.VERTICAL);
                    cCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView ct1 = new TextView(this);
                    ct1.setText(String.format(Locale.US, "%.2f km · +%.0f m · %.1f%% avg (%.1f%% max)",
                            cl.lengthM / 1000.0, cl.gainM, cl.avgGradePct, cl.maxGradePct));
                    ct1.setTextColor(LiquidGlass.C_TEXT);
                    ct1.setTextSize(12.5f);
                    ct1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    ct1.setFontFeatureSettings("tnum");
                    cCol.addView(ct1);

                    String hrNote = cl.avgHr > 0 ? (" · " + cl.avgHr + " bpm") : "";
                    TextView ct2 = new TextView(this);
                    ct2.setText(String.format(Locale.US, "Km %.1f · %s · %d m/h VAM%s",
                            cl.startKm, RideInsights.formatSplitTime(cl.durationSec), cl.vamMPerHr, hrNote));
                    ct2.setTextColor(LiquidGlass.C_TERTIARY);
                    ct2.setTextSize(11.5f);
                    ct2.setFontFeatureSettings("tnum");
                    cCol.addView(ct2);
                    cRow.addView(cCol);
                    insightsBody.addView(cRow);
                }
            }
        }

        if (!hasAny) {
            TextView note = new TextView(this);
            note.setText("Ride ≥ 1 km for best splits, climbs, weather wind vectors, and aerobic drift.");
            note.setTextColor(LiquidGlass.C_TERTIARY);
            note.setTextSize(12.5f);
            insightsBody.addView(note);
        }
        insightsSectionWrap.setVisibility(View.VISIBLE);
    }

    // ── Bike Maintenance Odometer Card & Management Sheets ───────────────────

    private void refreshMaintenanceCard() {
        if (maintenanceCard == null) return;
        maintenanceCard.removeAllViews();
        List<MaintenanceStore.ComponentItem> items = MaintenanceStore.loadAll(this);
        int dueCnt = 0;
        for (int i = 0; i < items.size(); i++) {
            final MaintenanceStore.ComponentItem it = items.get(i);
            if (it.isDue()) dueCnt++;
            if (i > 0) maintenanceCard.addView(makeInsetDivider());

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(12), dp(16), dp(12));
            LiquidGlass.attachPressPhysics(row, false, reducedMotion);
            row.setOnClickListener(v -> showEditComponentSheet(it));

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvName = new TextView(this);
            tvName.setText(it.name);
            tvName.setTextColor(LiquidGlass.C_TEXT);
            tvName.setTextSize(14.5f);
            tvName.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            top.addView(tvName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvKm = new TextView(this);
            String kmText = it.isDue()
                    ? String.format(Locale.US, "Due · %.0f / %.0f km", it.currentKm, it.intervalKm)
                    : String.format(Locale.US, "%.0f / %.0f km", it.currentKm, it.intervalKm);
            tvKm.setText(kmText);
            tvKm.setTextColor(it.isDue() ? LiquidGlass.C_CORAL_START
                    : (it.isWarning() ? LiquidGlass.C_AMBER : LiquidGlass.C_SECONDARY));
            tvKm.setTextSize(12.5f);
            tvKm.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tvKm.setFontFeatureSettings("tnum");
            top.addView(tvKm);
            row.addView(top);

            // Gradient progress bar inside a frosted recessed well
            LinearLayout track = new LinearLayout(this);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackground(LiquidGlass.well(this, 4f));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
            tlp.topMargin = dp(8);
            track.setLayoutParams(tlp);

            float frac = (float) Math.max(0.0, Math.min(1.0, it.progressRatio()));
            if (frac > 0.005f) {
                View fill = new View(this);
                int cStart = it.isDue() ? LiquidGlass.C_CORAL_START
                        : (it.isWarning() ? LiquidGlass.C_AMBER : LiquidGlass.C_ALPINE);
                int cEnd = it.isDue() ? LiquidGlass.C_CORAL_END
                        : (it.isWarning() ? LiquidGlass.C_CORAL_START : LiquidGlass.C_GREEN);
                GradientDrawable gd = new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT, new int[]{cStart, cEnd});
                gd.setCornerRadius(dp(4));
                fill.setBackground(gd);
                track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.03f, frac)));
                if (frac < 1.0f) {
                    track.addView(new View(this), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f - Math.max(0.03f, frac)));
                }
            }
            row.addView(track);
            maintenanceCard.addView(row);
        }

        if (tvMaintDueBadge != null) {
            if (dueCnt > 0) {
                tvMaintDueBadge.setText(dueCnt + " Due");
                tvMaintDueBadge.setVisibility(View.VISIBLE);
            } else {
                tvMaintDueBadge.setVisibility(View.GONE);
            }
        }
    }

    private void showEditComponentSheet(final MaintenanceStore.ComponentItem item) {
        GlassBottomSheet sheet = openSheet(item.name,
                String.format(Locale.US, "%.0f / %.0f km (%d%% used)", item.currentKm, item.intervalKm, item.percentUsed()));
        LinearLayout box = sheet.getContentContainer();

        TextView btnReset = makeCoralPill("Serviced — Reset to 0 km", true);
        btnReset.setOnClickListener(v -> {
            MaintenanceStore.resetComponent(MainActivity.this, item.id);
            refreshMaintenanceCard();
            showStatus("Reset " + item.name + " to 0 km.", LiquidGlass.C_GREEN);
            sheet.dismiss();
        });
        box.addView(btnReset);

        LinearLayout inputs = new LinearLayout(this);
        inputs.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(14);
        inputs.setLayoutParams(ilp);

        final EditText etCur = makeSheetInput("Current km", String.valueOf(Math.round(item.currentKm)), InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.rightMargin = dp(8);
        inputs.addView(etCur, clp);

        final EditText etInt = makeSheetInput("Interval km", String.valueOf(Math.round(item.intervalKm)), InputType.TYPE_CLASS_NUMBER);
        inputs.addView(etInt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(inputs);

        TextView btnSave = makeWhitePill("Update Odometer & Interval", true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(12);
        btnSave.setLayoutParams(slp);
        btnSave.setOnClickListener(v -> {
            try {
                double cur = Double.parseDouble(etCur.getText().toString().trim());
                double iv = Double.parseDouble(etInt.getText().toString().trim());
                MaintenanceStore.updateComponent(MainActivity.this, item.id, item.name, cur, iv);
                refreshMaintenanceCard();
                showStatus("Updated " + item.name + ".", LiquidGlass.C_GREEN);
                sheet.dismiss();
            } catch (NumberFormatException e) {
                showStatus("Enter valid kilometer numbers.", LiquidGlass.C_AMBER);
            }
        });
        box.addView(btnSave);

        TextView btnDel = makeTextAction("Remove Component", LiquidGlass.C_RED);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(6);
        btnDel.setLayoutParams(dlp);
        btnDel.setOnClickListener(v -> {
            MaintenanceStore.deleteComponent(MainActivity.this, item.id);
            refreshMaintenanceCard();
            showStatus("Removed " + item.name + ".", LiquidGlass.C_SECONDARY);
            sheet.dismiss();
        });
        box.addView(btnDel);
        sheet.show();
    }

    private void showMaintenanceSheet() {
        final GlassBottomSheet sheet = openSheet("Bike Maintenance", "Auto-tracks distance from every merged ride");
        LinearLayout box = sheet.getContentContainer();

        LinearLayout listCard = makeGlassCard();
        List<MaintenanceStore.ComponentItem> items = MaintenanceStore.loadAll(this);
        for (int i = 0; i < items.size(); i++) {
            final MaintenanceStore.ComponentItem it = items.get(i);
            if (i > 0) listCard.addView(makeInsetDivider());

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(12), dp(12), dp(12));
            row.setOnClickListener(v -> showEditComponentSheet(it));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView t1 = new TextView(this);
            t1.setText(it.name);
            t1.setTextColor(LiquidGlass.C_TEXT);
            t1.setTextSize(14.5f);
            t1.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            col.addView(t1);
            TextView t2 = new TextView(this);
            t2.setText(String.format(Locale.US, "%.0f / %.0f km (%d%%)", it.currentKm, it.intervalKm, it.percentUsed()));
            t2.setTextColor(it.isDue() ? LiquidGlass.C_CORAL_START : LiquidGlass.C_TERTIARY);
            t2.setTextSize(12f);
            t2.setFontFeatureSettings("tnum");
            col.addView(t2);
            row.addView(col);

            TextView btnRst = makeFrostedPill("Reset", false);
            btnRst.setOnClickListener(v -> {
                MaintenanceStore.resetComponent(MainActivity.this, it.id);
                refreshMaintenanceCard();
                showStatus("Reset " + it.name + " to 0 km.", LiquidGlass.C_GREEN);
                sheet.dismiss();
            });
            row.addView(btnRst);
            listCard.addView(row);
        }
        box.addView(listCard);

        // Add New Component inline section
        TextView tvAddHdr = new TextView(this);
        tvAddHdr.setText("Add Component");
        tvAddHdr.setTextColor(LiquidGlass.C_TEXT);
        tvAddHdr.setTextSize(14.5f);
        tvAddHdr.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvAddHdr.setPadding(dp(4), dp(16), dp(4), dp(8));
        box.addView(tvAddHdr);

        LinearLayout addRow = new LinearLayout(this);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText etName = makeSheetInput("e.g. Cassette", "", InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        nlp.rightMargin = dp(8);
        addRow.addView(etName, nlp);

        final EditText etKm = makeSheetInput("km", "5000", InputType.TYPE_CLASS_NUMBER);
        addRow.addView(etKm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        box.addView(addRow);

        TextView btnAdd = makeWhitePill("Add to Tracker", true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(10);
        btnAdd.setLayoutParams(alp);
        btnAdd.setOnClickListener(v -> {
            String nm = etName.getText().toString().trim();
            if (nm.isEmpty()) {
                showStatus("Enter a component name.", LiquidGlass.C_AMBER);
                return;
            }
            double iv = 1000.0;
            try { iv = Double.parseDouble(etKm.getText().toString().trim()); } catch (NumberFormatException ignored) {}
            MaintenanceStore.addComponent(MainActivity.this, nm, iv);
            refreshMaintenanceCard();
            showStatus("Added " + nm + " (" + Math.round(iv) + " km).", LiquidGlass.C_GREEN);
            sheet.dismiss();
        });
        box.addView(btnAdd);
        sheet.show();
    }

    // ── BLE Permissions & Sync Triggers ───────────────────────────────────────

    private boolean ensureBlePermissions(int actionIfNeeded) {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission("android.permission.BLUETOOTH_SCAN") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.BLUETOOTH_SCAN");
            }
            if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.BLUETOOTH_CONNECT");
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.POST_NOTIFICATIONS");
            }
        }
        if (!needed.isEmpty()) {
            pendingPermAction = actionIfNeeded;
            requestPermissions(needed.toArray(new String[0]), REQ_BLE_PERMS);
            return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_HEALTH_CONNECT) {
            if (pulseTabController != null) pulseTabController.onHealthConnectPermissionsResult();
            return;
        }
        if (requestCode != REQ_BLE_PERMS) return;
        int act = pendingPermAction;
        pendingPermAction = 0;
        if (!XossBleSyncService.hasBlePermissions(this)) {
            showStatus("Nearby Devices permission required for XOSS BLE sync.", LiquidGlass.C_AMBER);
            return;
        }
        if (act == 1) showXossPairScannerSheet();
        else if (act == 2) startSyncXossFlow();
        else if (act == 3) XossBleSyncService.updatePassiveScanRegistration(this);
        else if (act == 4) showHeadUnitSheet();
    }

    private void startPairXossFlow() {
        if (!ensureBlePermissions(1)) return;
        showXossPairScannerSheet();
    }

    private void startSyncXossFlow() {
        if (!XossSyncStore.isPaired(this)) {
            startPairXossFlow();
            return;
        }
        if (!ensureBlePermissions(2)) return;
        showStatus("Connecting to " + XossSyncStore.getPairedName(this) + "...", LiquidGlass.C_TEXT);
        if (!XossBleSyncService.requestSync(this, false)) {
            showStatus("Could not start BLE sync — check Bluetooth.", LiquidGlass.C_AMBER);
        }
    }

    private void showStatus(String msg, int color) {
        if (tvStatusPill == null || msg == null || msg.isEmpty()) return;
        mainHandler.removeCallbacks(hideStatusRunnable);
        tvStatusPill.setVisibility(View.VISIBLE); // before the text, or screen readers miss the change
        tvStatusPill.setText(msg);
        tvStatusPill.setTextColor(color);
        tvStatusPill.animate().cancel();
        if (reducedMotion) {
            tvStatusPill.setAlpha(1f);
            tvStatusPill.setTranslationY(0f);
        } else {
            tvStatusPill.setAlpha(0f);
            tvStatusPill.setTranslationY(dp(8));
            tvStatusPill.animate().alpha(1f).translationY(0f)
                    .setDuration(200).setInterpolator(easeOut).start();
        }
        long showMs = 3800L;
        if (Build.VERSION.SDK_INT >= 29) {
            android.view.accessibility.AccessibilityManager am =
                    getSystemService(android.view.accessibility.AccessibilityManager.class);
            if (am != null) {
                showMs = am.getRecommendedTimeoutMillis(
                        3800, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT);
            }
        }
        mainHandler.postDelayed(hideStatusRunnable, showMs);
    }

    private String queryDisplayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) return name.trim();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return (last != null && !last.isEmpty()) ? last : "ride.fit";
    }

    private byte[] readAllBytes(Uri uri) throws Exception {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IllegalStateException("Cannot open selected URI.");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }
}
