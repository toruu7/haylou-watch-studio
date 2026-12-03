package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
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
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Apple-styled dark OLED companion app for combining XOSS G+ Gen2 binary .fit rides
 * with Haylou Watch 4S heart rate, optimized for near-zero idle battery drain.
 */
public final class MainActivity extends Activity {

    private static final int REQ_PICK_FIT = 1001;
    private static final int REQ_IMPORT_HR_BACKUP = 1002;
    private static final int REQ_BLE_PERMS = 1003;
    private static final String APP_PREFS = "xoss_merger_prefs";
    private static final String K_AUTO_UPLOAD = "auto_upload_on_share";

    private static boolean passiveScanArmedOnce = false;

    // Apple iOS Dark Mode system palette (true OLED black canvas saves display power)
    private static final int C_BG = Color.parseColor("#000000");
    private static final int C_SURFACE = Color.parseColor("#1C1C1E");
    private static final int C_SURFACE_DEEP = Color.parseColor("#141416");
    private static final int C_FILL = Color.parseColor("#2C2C2E");
    private static final int C_FILL_ACTIVE = Color.parseColor("#3A3A3C");
    private static final int C_SEP = Color.parseColor("#2C2C2E");
    private static final int C_TEXT = Color.parseColor("#FFFFFF");
    private static final int C_SECONDARY = Color.parseColor("#AEAEB2");
    private static final int C_TERTIARY = Color.parseColor("#8E8E93");
    private static final int C_ACCENT = Color.parseColor("#FF5A1F"); // Primary Strava / Activity orange
    private static final int C_BLUE = Color.parseColor("#0A84FF");   // iOS System Blue
    private static final int C_GREEN = Color.parseColor("#30D158");  // iOS System Green
    private static final int C_ORANGE = Color.parseColor("#FF9F0A"); // iOS System Orange
    private static final int C_PINK = Color.parseColor("#FF375F");   // Apple Fitness Heart Rate Red
    private static final int C_CYAN = Color.parseColor("#64D2FF");   // iOS System Cyan (Elevation)
    private static final int C_RED = Color.parseColor("#FF453A");    // iOS System Red

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat fmtDateTime = new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault());
    private final SimpleDateFormat fmtFileDate = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US);
    private final DecelerateInterpolator appleEaseOut = new DecelerateInterpolator(2.2f);

    private boolean pendingAutoUpload = false;
    private int pendingPermAction = 0; // 1=pair xoss, 2=sync xoss, 3=arm opportunistic scan
    private boolean reducedMotion = false;
    private String lastSessionsSignature = "";

    private byte[] currentRawFit;
    private String currentFitFilename = "";
    private FitHrInjector.FitSummary currentFitSummary;
    private List<HrAligner.HrSession> hrSessions = new ArrayList<>();
    private int selectedSessionIdx = -1;
    private long manualOffsetSec = 0L;
    private FitHrInjector.MergeResult currentMerge;
    private long lastUploadedActivityId = 0L;

    // UI views
    private TextView tvHeaderSubtitle;
    private TextView btnHeaderStrava;
    private LinearLayout heroReadyBanner;
    private TextView tvHeroReadySub;

    private View dotXossStatus;
    private TextView tvXossDevice;
    private TextView tvXossStatus;
    private TextView btnSyncXoss;
    private Switch swAutoBle;

    private LinearLayout metricGrid;
    private TextView tvMetricDist;
    private TextView tvMetricTime;
    private TextView tvMetricHr;
    private TextView tvMetricElev;
    private TextView tvMetricSpeed;
    private TextView tvMetricLoad;
    private HrSparklineView sparklineView;
    private TextView tvMetrics;
    private TextView tvOffsetInfo;
    private final TextView[] segOffsetButtons = new TextView[5];

    private TextView tvFitInfo;
    private Spinner spSessions;
    private TextView tvSessionInfo;

    private EditText etRideTitle;
    private TextView btnUploadStrava;
    private TextView btnViewStrava;
    private TextView tvIntervalsStatus;
    private TextView btnUploadIntervals;
    private TextView btnSaveLocal;
    private TextView tvStatus;
    private boolean updatingSpinner = false;

    private final BroadcastReceiver sessionUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (HrExportReceiver.ACTION_SESSIONS_UPDATED.equals(act)) {
                lastSessionsSignature = "";
                reloadSessions(true);
                refreshXossBleCard();
                showStatus("Received Watch 4S heart rate session from Haylou Fun.", C_GREEN);
            } else if (XossBleSyncService.ACTION_SYNC_STATE.equals(act)) {
                String st = intent.getStringExtra(XossBleSyncService.EXTRA_STATUS);
                String fitPath = intent.getStringExtra(XossBleSyncService.EXTRA_SYNCED_FIT_PATH);
                refreshXossBleCard();
                if (st != null && !st.isEmpty()) {
                    showStatus(st, C_SECONDARY);
                }
                if (fitPath != null && !fitPath.isEmpty()) {
                    File f = new File(fitPath);
                    if (f.isFile()) {
                        loadFitFromFile(f);
                    }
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
        refreshIntervalsCard();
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
        refreshIntervalsCard();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(sessionUpdateReceiver);
        } catch (IllegalArgumentException ignored) {}
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private boolean isReducedMotionEnabled() {
        try {
            float scale = Settings.Global.getFloat(
                    getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f);
            return scale == 0.0f;
        } catch (Throwable t) {
            return false;
        }
    }

    // ── Apple Design Primitives & Tactile Physics ─────────────────────────────

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int hairlinePx() {
        return Math.max(1, Math.round(0.5f * getResources().getDisplayMetrics().density));
    }

    private GradientDrawable roundedBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(hairlinePx(), strokeColor);
        }
        return gd;
    }

    /**
     * Apple Fluid Interfaces (§1, §4, §10, §13, §14):
     * Instant pointer-down press response, critically damped release settle,
     * drag-away cancel hysteresis, subtle haptic tick, and Reduce Motion support.
     */
    private void attachApplePressPhysics(final View view, final boolean heavy) {
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnTouchListener((v, ev) -> {
            if (!v.isEnabled()) return false;
            int action = ev.getActionMasked();
            float downScale = heavy ? 0.975f : 0.955f;
            if (action == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (reducedMotion) {
                    v.animate().alpha(0.75f).setDuration(75).start();
                } else {
                    v.animate().scaleX(downScale).scaleY(downScale).alpha(0.86f)
                            .setDuration(80).setInterpolator(appleEaseOut).start();
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                float x = ev.getX(), y = ev.getY();
                int slop = dp(10);
                boolean outside = x < -slop || y < -slop || x > v.getWidth() + slop || y > v.getHeight() + slop;
                if (outside) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(140).setInterpolator(appleEaseOut).start();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(160).setInterpolator(appleEaseOut).start();
            }
            return false;
        });
    }

    private void setControlEnabled(View v, boolean enabled) {
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1.0f : 0.36f);
    }

    private TextView makePill(String label, int bgColor, int textColor, boolean primaryLarge) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(primaryLarge ? 16f : 13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        if (primaryLarge) {
            tv.setBackground(roundedBg(bgColor, 0, 16));
            tv.setPadding(dp(20), dp(15), dp(20), dp(15));
            tv.setMinHeight(dp(52));
        } else {
            tv.setBackground(roundedBg(bgColor, 0, 18));
            tv.setPadding(dp(14), dp(8), dp(14), dp(8));
            tv.setMinHeight(dp(34));
        }
        attachApplePressPhysics(tv, primaryLarge);
        return tv;
    }

    private TextView makeSectionHeading(String title, boolean first) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(20f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setLetterSpacing(-0.02f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(first ? 4 : 22);
        lp.bottomMargin = dp(10);
        lp.leftMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makeGroupedSurface() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedBg(C_SURFACE, C_SEP, 20));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        box.setLayoutParams(lp);
        return box;
    }

    private View makeInsetDivider() {
        View v = new View(this);
        v.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, hairlinePx());
        lp.leftMargin = dp(16);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout makeMetricCell(String label, int valueColor, TextView[] outValRef, int idx) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cell.setPadding(dp(2), dp(4), dp(4), dp(4));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(C_TERTIARY);
        tvLbl.setTextSize(11.5f);
        tvLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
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

        outValRef[idx] = tvVal;
        return cell;
    }

    // ── UI Construction ───────────────────────────────────────────────────────

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(C_BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        scroll.setVerticalScrollBarEnabled(false);
        frame.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(14), dp(18), dp(32));
        scroll.addView(root);

        // Apple Scroll Edge Fade Scrim (apple-design §12): smoothly masks scrolled content under the status bar
        final View topEdgeScrim = new View(this);
        GradientDrawable scrimBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#FF000000"), Color.parseColor("#E6000000"), Color.parseColor("#00000000")});
        topEdgeScrim.setBackground(scrimBg);
        topEdgeScrim.setClickable(false);
        final FrameLayout.LayoutParams scrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44), Gravity.TOP);
        frame.addView(topEdgeScrim, scrimLp);

        if (Build.VERSION.SDK_INT >= 30) {
            frame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                root.setPadding(dp(18), sys.top + dp(12), dp(18), sys.bottom + dp(28));
                scrimLp.height = sys.top + dp(16);
                topEdgeScrim.setLayoutParams(scrimLp);
                return insets;
            });
        }

        // 1. Apple Large Navigation Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(14);
        header.setLayoutParams(hlp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("XOSS FIT");
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(32f);
        tvTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvTitle.setLetterSpacing(-0.025f);
        titleCol.addView(tvTitle);

        tvHeaderSubtitle = new TextView(this);
        tvHeaderSubtitle.setTextColor(C_TERTIARY);
        tvHeaderSubtitle.setTextSize(13f);
        tvHeaderSubtitle.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvHeaderSubtitle);
        header.addView(titleCol);

        btnHeaderStrava = makePill("Strava Web", C_FILL, C_ACCENT, false);
        btnHeaderStrava.setOnClickListener(v -> openFreeStravaWebUploader(null, null));
        header.addView(btnHeaderStrava);
        root.addView(header);

        // Conditional Hero Ready Banner (only shown when a merged ride is waiting to upload)
        heroReadyBanner = new LinearLayout(this);
        heroReadyBanner.setOrientation(LinearLayout.HORIZONTAL);
        heroReadyBanner.setGravity(Gravity.CENTER_VERTICAL);
        heroReadyBanner.setBackground(roundedBg(C_ACCENT, 0, 18));
        heroReadyBanner.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brlp.bottomMargin = dp(14);
        heroReadyBanner.setLayoutParams(brlp);
        heroReadyBanner.setVisibility(View.GONE);
        attachApplePressPhysics(heroReadyBanner, true);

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

        TextView tvHeroAction = new TextView(this);
        tvHeroAction.setText("Upload ›");
        tvHeroAction.setTextColor(Color.WHITE);
        tvHeroAction.setTextSize(15f);
        tvHeroAction.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        heroReadyBanner.addView(tvHeroAction);

        heroReadyBanner.setOnClickListener(v -> {
            File latest = XossSyncStore.getLatestReadyFit(MainActivity.this);
            if (latest != null) {
                openFreeStravaWebUploader(latest.getName(), "Auto-merged ride ready");
            }
        });
        root.addView(heroReadyBanner);

        // 2. Section: Bike Computer (Apple Inset Grouped List)
        root.addView(makeSectionHeading("Bike Computer", true));
        LinearLayout cardBle = makeGroupedSurface();

        // Row 1: Paired unit + Sync Now pill
        LinearLayout bleTopRow = new LinearLayout(this);
        bleTopRow.setOrientation(LinearLayout.HORIZONTAL);
        bleTopRow.setGravity(Gravity.CENTER_VERTICAL);
        bleTopRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        dotXossStatus = new View(this);
        dotXossStatus.setBackground(roundedBg(C_TERTIARY, 0, 5));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dlp.rightMargin = dp(10);
        dotXossStatus.setLayoutParams(dlp);
        bleTopRow.addView(dotXossStatus);

        LinearLayout xossTextCol = new LinearLayout(this);
        xossTextCol.setOrientation(LinearLayout.VERTICAL);
        xossTextCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        xossTextCol.setPadding(0, 0, dp(10), 0);

        tvXossDevice = new TextView(this);
        tvXossDevice.setTextColor(C_TEXT);
        tvXossDevice.setTextSize(16f);
        tvXossDevice.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        xossTextCol.addView(tvXossDevice);

        tvXossStatus = new TextView(this);
        tvXossStatus.setTextColor(C_TERTIARY);
        tvXossStatus.setTextSize(12.5f);
        tvXossStatus.setLineSpacing(dp(2), 1.0f);
        tvXossStatus.setPadding(0, dp(3), 0, 0);
        xossTextCol.addView(tvXossStatus);
        bleTopRow.addView(xossTextCol);

        btnSyncXoss = makePill("Sync", C_BLUE, Color.WHITE, false);
        btnSyncXoss.setOnClickListener(v -> startSyncXossFlow());
        bleTopRow.addView(btnSyncXoss);
        cardBle.addView(bleTopRow);

        cardBle.addView(makeInsetDivider());

        // Row 2: Opportunistic Auto-Sync Switch (Battery-First)
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(dp(16), dp(12), dp(14), dp(12));

        LinearLayout autoCol = new LinearLayout(this);
        autoCol.setOrientation(LinearLayout.VERTICAL);
        autoCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoCol.setPadding(0, 0, dp(10), 0);

        TextView tvAutoTitle = new TextView(this);
        tvAutoTitle.setText("Background Auto-Sync");
        tvAutoTitle.setTextColor(C_TEXT);
        tvAutoTitle.setTextSize(15f);
        autoCol.addView(tvAutoTitle);

        TextView tvAutoSub = new TextView(this);
        tvAutoSub.setText("Opportunistic BLE · zero active radio scan drain");
        tvAutoSub.setTextColor(C_TERTIARY);
        tvAutoSub.setTextSize(12f);
        tvAutoSub.setPadding(0, dp(2), 0, 0);
        autoCol.addView(tvAutoSub);
        autoRow.addView(autoCol);

        swAutoBle = new Switch(this);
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

        // Row 3: Pair Unit | Skip Old Rides (clean inline utility links)
        LinearLayout bleUtilRow = new LinearLayout(this);
        bleUtilRow.setOrientation(LinearLayout.HORIZONTAL);
        bleUtilRow.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnPair = makeTextAction("Pair Unit", C_BLUE);
        btnPair.setOnClickListener(v -> startPairXossFlow());
        bleUtilRow.addView(btnPair, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        bleUtilRow.addView(vDiv, vdlp);

        TextView btnSkipOld = makeTextAction("Skip Old Rides", C_SECONDARY);
        btnSkipOld.setOnClickListener(v -> confirmSkipOldRides());
        bleUtilRow.addView(btnSkipOld, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardBle.addView(bleUtilRow);

        root.addView(cardBle);

        // 3. Section: Ride Telemetry (Apple Fitness Summary + Bezier Chart + Segmented Control)
        root.addView(makeSectionHeading("Ride Telemetry", false));
        LinearLayout cardPreview = makeGroupedSurface();
        cardPreview.setPadding(dp(14), dp(14), dp(14), dp(14));

        // 3x2 Apple Fitness Tabular Metric Grid (visible once a .fit is loaded)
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
        rowA.addView(makeMetricCell("Distance", C_TEXT, refs, 0));
        rowA.addView(makeMetricCell("Moving", C_TEXT, refs, 1));
        rowA.addView(makeMetricCell("Avg HR", C_PINK, refs, 2));
        metricGrid.addView(rowA);

        LinearLayout rowB = new LinearLayout(this);
        rowB.setOrientation(LinearLayout.HORIZONTAL);
        rowB.setPadding(0, dp(8), 0, 0);
        rowB.addView(makeMetricCell("Elevation", C_CYAN, refs, 3));
        rowB.addView(makeMetricCell("Avg Speed", C_TEXT, refs, 4));
        rowB.addView(makeMetricCell("Load", C_GREEN, refs, 5));
        metricGrid.addView(rowB);

        tvMetricDist = refs[0];
        tvMetricTime = refs[1];
        tvMetricHr = refs[2];
        tvMetricElev = refs[3];
        tvMetricSpeed = refs[4];
        tvMetricLoad = refs[5];
        cardPreview.addView(metricGrid);

        // Dual Bezier Chart + Z1–Z5 Pill Strip
        sparklineView = new HrSparklineView(this);
        sparklineView.setBackground(roundedBg(C_SURFACE_DEEP, C_SEP, 14));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(192));
        slp.bottomMargin = dp(10);
        sparklineView.setLayoutParams(slp);
        cardPreview.addView(sparklineView);

        tvMetrics = new TextView(this);
        tvMetrics.setText("No ride loaded yet.");
        tvMetrics.setTextColor(C_SECONDARY);
        tvMetrics.setTextSize(13f);
        tvMetrics.setFontFeatureSettings("tnum");
        cardPreview.addView(tvMetrics);

        tvOffsetInfo = new TextView(this);
        tvOffsetInfo.setTextColor(C_TERTIARY);
        tvOffsetInfo.setTextSize(12f);
        tvOffsetInfo.setFontFeatureSettings("tnum");
        tvOffsetInfo.setPadding(0, dp(3), 0, dp(10));
        cardPreview.addView(tvOffsetInfo);

        // Apple iOS Segmented Control for Clock Alignment (-10s | -1s | Auto | +1s | +10s)
        LinearLayout segTrack = new LinearLayout(this);
        segTrack.setOrientation(LinearLayout.HORIZONTAL);
        segTrack.setBackground(roundedBg(C_SURFACE_DEEP, C_SEP, 12));
        segTrack.setPadding(dp(3), dp(3), dp(3), dp(3));

        String[] segLabels = {"−10s", "−1s", "Auto", "+1s", "+10s"};
        final long[] segDeltas = {-10L, -1L, 0L, 1L, 10L};
        for (int i = 0; i < segLabels.length; i++) {
            final long delta = segDeltas[i];
            TextView seg = new TextView(this);
            seg.setText(segLabels[i]);
            seg.setTextColor(C_TEXT);
            seg.setTextSize(13f);
            seg.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            seg.setFontFeatureSettings("tnum");
            seg.setGravity(Gravity.CENTER);
            seg.setPadding(dp(4), dp(8), dp(4), dp(8));
            seg.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            attachApplePressPhysics(seg, false);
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
        cardPreview.addView(segTrack);
        root.addView(cardPreview);

        // 4. Section: Workout Sources (Grouped XOSS .fit + Watch 4S HR)
        root.addView(makeSectionHeading("Workout Sources", false));
        LinearLayout cardSources = makeGroupedSurface();

        // Row 1: XOSS .fit Ride
        LinearLayout fitRow = new LinearLayout(this);
        fitRow.setOrientation(LinearLayout.HORIZONTAL);
        fitRow.setGravity(Gravity.CENTER_VERTICAL);
        fitRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout fitCol = new LinearLayout(this);
        fitCol.setOrientation(LinearLayout.VERTICAL);
        fitCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fitCol.setPadding(0, 0, dp(10), 0);

        TextView tvFitLabel = new TextView(this);
        tvFitLabel.setText("XOSS Ride File");
        tvFitLabel.setTextColor(C_TEXT);
        tvFitLabel.setTextSize(15f);
        tvFitLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        fitCol.addView(tvFitLabel);

        tvFitInfo = new TextView(this);
        tvFitInfo.setText("Tap Sync above, share from XOSS, or pick a .fit file.");
        tvFitInfo.setTextColor(C_TERTIARY);
        tvFitInfo.setTextSize(12.5f);
        tvFitInfo.setLineSpacing(dp(2), 1.0f);
        tvFitInfo.setPadding(0, dp(3), 0, 0);
        fitCol.addView(tvFitInfo);
        fitRow.addView(fitCol);

        TextView btnPickFit = makePill("Pick .fit", C_FILL, C_BLUE, false);
        btnPickFit.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK_FIT);
        });
        fitRow.addView(btnPickFit);
        cardSources.addView(fitRow);

        cardSources.addView(makeInsetDivider());

        // Row 2: Watch 4S Heart Rate Session
        LinearLayout hrBox = new LinearLayout(this);
        hrBox.setOrientation(LinearLayout.VERTICAL);
        hrBox.setPadding(dp(16), dp(14), dp(14), dp(10));

        LinearLayout hrHeader = new LinearLayout(this);
        hrHeader.setOrientation(LinearLayout.HORIZONTAL);
        hrHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvHrLabel = new TextView(this);
        tvHrLabel.setText("Watch 4S Heart Rate");
        tvHrLabel.setTextColor(C_TEXT);
        tvHrLabel.setTextSize(15f);
        tvHrLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        hrHeader.addView(tvHrLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnRefreshHr = makePill("Refresh", C_FILL, C_TEXT, false);
        btnRefreshHr.setOnClickListener(v -> {
            lastSessionsSignature = "";
            reloadSessions(true);
        });
        hrHeader.addView(btnRefreshHr);
        hrBox.addView(hrHeader);

        spSessions = new Spinner(this);
        spSessions.setBackground(roundedBg(C_FILL, 0, 12));
        spSessions.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        splp.topMargin = dp(10);
        spSessions.setLayoutParams(splp);
        spSessions.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (updatingSpinner) return;
                if (pos >= 0 && pos < hrSessions.size()) {
                    selectedSessionIdx = pos;
                    manualOffsetSec = 0L;
                    updateSegmentedOffsetVisual();
                    recomputeMerge();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        hrBox.addView(spSessions);

        tvSessionInfo = new TextView(this);
        tvSessionInfo.setTextColor(C_TERTIARY);
        tvSessionInfo.setTextSize(12f);
        tvSessionInfo.setFontFeatureSettings("tnum");
        tvSessionInfo.setPadding(dp(2), dp(8), dp(2), dp(4));
        hrBox.addView(tvSessionInfo);
        cardSources.addView(hrBox);

        cardSources.addView(makeInsetDivider());

        LinearLayout hrLinks = new LinearLayout(this);
        hrLinks.setOrientation(LinearLayout.HORIZONTAL);
        hrLinks.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnOpenHaylou = makeTextAction("Open Haylou Fun", C_BLUE);
        btnOpenHaylou.setOnClickListener(v -> {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.yingsheng.hayloufun");
            if (launch != null) {
                startActivity(launch);
            } else {
                Toast.makeText(MainActivity.this, "Haylou Fun is not installed", Toast.LENGTH_SHORT).show();
            }
        });
        hrLinks.addView(btnOpenHaylou, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv2 = new View(this);
        vDiv2.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams vdlp2 = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp2.gravity = Gravity.CENTER_VERTICAL;
        hrLinks.addView(vDiv2, vdlp2);

        TextView btnRestoreBackup = makeTextAction("Restore HR Backup", C_SECONDARY);
        btnRestoreBackup.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT_HR_BACKUP);
        });
        hrLinks.addView(btnRestoreBackup, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardSources.addView(hrLinks);
        root.addView(cardSources);

        // 5. Section: Export & Cloud
        root.addView(makeSectionHeading("Export & Cloud", false));
        LinearLayout cardExport = makeGroupedSurface();

        // Top Primary CTA area inside Export card
        LinearLayout ctaBox = new LinearLayout(this);
        ctaBox.setOrientation(LinearLayout.VERTICAL);
        ctaBox.setPadding(dp(16), dp(14), dp(16), dp(14));

        etRideTitle = new EditText(this);
        etRideTitle.setHint("Ride title (optional)");
        etRideTitle.setHintTextColor(C_TERTIARY);
        etRideTitle.setTextColor(C_TEXT);
        etRideTitle.setTextSize(14.5f);
        etRideTitle.setSingleLine(true);
        etRideTitle.setBackground(roundedBg(C_FILL, 0, 12));
        etRideTitle.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etlp.bottomMargin = dp(12);
        etRideTitle.setLayoutParams(etlp);
        ctaBox.addView(etRideTitle);

        btnUploadStrava = makePill("Upload to Strava (Free)", C_ACCENT, Color.WHITE, true);
        setControlEnabled(btnUploadStrava, false);
        btnUploadStrava.setOnClickListener(v -> onUploadStravaClicked());
        ctaBox.addView(btnUploadStrava);

        btnViewStrava = makePill("Open Uploaded Ride on Strava", C_GREEN, Color.BLACK, true);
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
        cardExport.addView(ctaBox);

        cardExport.addView(makeInsetDivider());

        // Row: Intervals.icu ($0 Free Cloud Auto-Sync)
        LinearLayout icuRow = new LinearLayout(this);
        icuRow.setOrientation(LinearLayout.HORIZONTAL);
        icuRow.setGravity(Gravity.CENTER_VERTICAL);
        icuRow.setPadding(dp(16), dp(13), dp(14), dp(13));

        LinearLayout icuCol = new LinearLayout(this);
        icuCol.setOrientation(LinearLayout.VERTICAL);
        icuCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        icuCol.setPadding(0, 0, dp(8), 0);

        TextView tvIcuTitle = new TextView(this);
        tvIcuTitle.setText("Intervals.icu Cloud");
        tvIcuTitle.setTextColor(C_TEXT);
        tvIcuTitle.setTextSize(15f);
        icuCol.addView(tvIcuTitle);

        tvIntervalsStatus = new TextView(this);
        tvIntervalsStatus.setTextColor(C_TERTIARY);
        tvIntervalsStatus.setTextSize(12f);
        tvIntervalsStatus.setPadding(0, dp(2), 0, 0);
        icuCol.addView(tvIntervalsStatus);
        icuRow.addView(icuCol);

        TextView btnIcuSetup = makePill("Setup", C_FILL, C_TEXT, false);
        btnIcuSetup.setOnClickListener(v -> showIntervalsSetupDialog());
        icuRow.addView(btnIcuSetup);

        btnUploadIntervals = makePill("Upload", C_BLUE, Color.WHITE, false);
        setControlEnabled(btnUploadIntervals, false);
        LinearLayout.LayoutParams uilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uilp.leftMargin = dp(8);
        btnUploadIntervals.setLayoutParams(uilp);
        btnUploadIntervals.setOnClickListener(v -> onUploadIntervalsClicked());
        icuRow.addView(btnUploadIntervals);
        cardExport.addView(icuRow);

        cardExport.addView(makeInsetDivider());

        // Row: Save Merged .fit Locally
        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        saveRow.setPadding(dp(16), dp(13), dp(14), dp(13));

        LinearLayout saveCol = new LinearLayout(this);
        saveCol.setOrientation(LinearLayout.VERTICAL);
        saveCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvSaveTitle = new TextView(this);
        tvSaveTitle.setText("Save Merged .fit Locally");
        tvSaveTitle.setTextColor(C_TEXT);
        tvSaveTitle.setTextSize(15f);
        saveCol.addView(tvSaveTitle);

        TextView tvSaveSub = new TextView(this);
        tvSaveSub.setText("Downloads/XOSS_Merged/");
        tvSaveSub.setTextColor(C_TERTIARY);
        tvSaveSub.setTextSize(12f);
        tvSaveSub.setPadding(0, dp(2), 0, 0);
        saveCol.addView(tvSaveSub);
        saveRow.addView(saveCol);

        btnSaveLocal = makePill("Save", C_FILL, C_TEXT, false);
        setControlEnabled(btnSaveLocal, false);
        btnSaveLocal.setOnClickListener(v -> onSaveLocalClicked());
        saveRow.addView(btnSaveLocal);
        cardExport.addView(saveRow);

        cardExport.addView(makeInsetDivider());

        // Row: Auto-open uploader on share toggle
        LinearLayout autoUpRow = new LinearLayout(this);
        autoUpRow.setOrientation(LinearLayout.HORIZONTAL);
        autoUpRow.setGravity(Gravity.CENTER_VERTICAL);
        autoUpRow.setPadding(dp(16), dp(12), dp(14), dp(12));

        LinearLayout autoUpCol = new LinearLayout(this);
        autoUpCol.setOrientation(LinearLayout.VERTICAL);
        autoUpCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoUpCol.setPadding(0, 0, dp(10), 0);

        TextView tvAuTitle = new TextView(this);
        tvAuTitle.setText("Auto-Open Uploader on Share");
        tvAuTitle.setTextColor(C_TEXT);
        tvAuTitle.setTextSize(15f);
        autoUpCol.addView(tvAuTitle);

        TextView tvAuSub = new TextView(this);
        tvAuSub.setText("Launches Free Strava when HR overlap ≥ 70%");
        tvAuSub.setTextColor(C_TERTIARY);
        tvAuSub.setTextSize(12f);
        tvAuSub.setPadding(0, dp(2), 0, 0);
        autoUpCol.addView(tvAuSub);
        autoUpRow.addView(autoUpCol);

        Switch swAutoUpload = new Switch(this);
        swAutoUpload.setChecked(isAutoUploadEnabled());
        swAutoUpload.setOnCheckedChangeListener((buttonView, isChecked) -> {
            buttonView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(K_AUTO_UPLOAD, isChecked).apply();
        });
        autoUpRow.addView(swAutoUpload);
        cardExport.addView(autoUpRow);

        cardExport.addView(makeInsetDivider());

        // Footer utility row: Open in Chrome | Strava API (Paid)
        LinearLayout extraRow = new LinearLayout(this);
        extraRow.setOrientation(LinearLayout.HORIZONTAL);
        extraRow.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnWebUpload = makeTextAction("Open in Chrome", C_SECONDARY);
        btnWebUpload.setOnClickListener(v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/upload/select"))));
        extraRow.addView(btnWebUpload, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv3 = new View(this);
        vDiv3.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams vdlp3 = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp3.gravity = Gravity.CENTER_VERTICAL;
        extraRow.addView(vDiv3, vdlp3);

        TextView btnApiOpt = makeTextAction("Strava API (Paid)", C_TERTIARY);
        btnApiOpt.setOnClickListener(v -> showStravaSetupDialog());
        extraRow.addView(btnApiOpt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardExport.addView(extraRow);
        root.addView(cardExport);

        // Quiet inline status footer
        tvStatus = new TextView(this);
        tvStatus.setTextColor(C_TERTIARY);
        tvStatus.setTextSize(12.5f);
        tvStatus.setLineSpacing(dp(2), 1.0f);
        tvStatus.setPadding(dp(6), dp(14), dp(6), dp(8));
        root.addView(tvStatus);

        setContentView(frame);
    }

    private TextView makeTextAction(String label, int color) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(color);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(12), dp(8), dp(12));
        attachApplePressPhysics(tv, false);
        return tv;
    }

    private void updateSegmentedOffsetVisual() {
        for (int i = 0; i < segOffsetButtons.length; i++) {
            TextView seg = segOffsetButtons[i];
            if (seg == null) continue;
            if (i == 2 && manualOffsetSec == 0L) {
                seg.setBackground(roundedBg(C_FILL_ACTIVE, 0, 9));
                seg.setTextColor(C_TEXT);
            } else if (i == 2) {
                seg.setBackground(null);
                seg.setTextColor(C_BLUE);
            } else {
                seg.setBackground(null);
                seg.setTextColor(C_SECONDARY);
            }
        }
    }

    private void confirmSkipOldRides() {
        new AlertDialog.Builder(this)
                .setTitle("Skip Old Rides on XOSS?")
                .setMessage("Clears any unmerged queued files and marks all existing rides currently stored on your XOSS G+ Gen2 as skipped. Only new rides recorded after now will sync.")
                .setPositiveButton("Skip Old Rides", (d, w) -> {
                    int cleared = XossSyncStore.clearPendingFits(MainActivity.this);
                    File latestReady = XossSyncStore.getLatestReadyFit(MainActivity.this);
                    if (latestReady != null) {
                        XossSyncStore.markUploadedReadyFile(MainActivity.this, latestReady.getName());
                    }
                    XossSyncStore.resetBaselineToNow(MainActivity.this);
                    XossSyncStore.setLastStatus(MainActivity.this,
                            "Cleared " + cleared + " cached ride(s). Existing rides on XOSS will be skipped.", false);
                    refreshXossBleCard();
                    if (XossSyncStore.isPaired(MainActivity.this)
                            && XossBleSyncService.hasBlePermissions(MainActivity.this)) {
                        XossBleSyncService.requestSync(MainActivity.this, false);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ── Intent Handling & Data Loading ────────────────────────────────────────

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri data = intent.getData();

        if (Intent.ACTION_VIEW.equals(action) && data != null && "xossfitmerger".equals(data.getScheme())) {
            String err = data.getQueryParameter("error");
            final String code = data.getQueryParameter("code");
            if (err != null && !err.isEmpty()) {
                showStatus("Strava authorization cancelled: " + err, C_ORANGE);
                return;
            }
            if (code != null && !code.isEmpty()) {
                showStatus("Finishing Strava sign-in...", C_SECONDARY);
                executor.execute(() -> {
                    try {
                        final String name = StravaClient.exchangeCode(MainActivity.this, code);
                        runOnUiThread(() -> {
                            refreshStravaHeader();
                            showStatus("Connected to Strava" + (name.isEmpty() ? "." : " as " + name + "."), C_GREEN);
                        });
                    } catch (final Exception e) {
                        runOnUiThread(() -> showStatus("Strava sign-in failed: " + e.getMessage(), C_RED));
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
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQ_PICK_FIT) {
            pendingAutoUpload = false;
            loadFitFromUri(data.getData());
        } else if (requestCode == REQ_IMPORT_HR_BACKUP) {
            importHrBackupFromUri(data.getData());
        }
    }

    private void importHrBackupFromUri(final Uri uri) {
        showStatus("Importing HR backup JSON...", C_SECONDARY);
        executor.execute(() -> {
            try {
                byte[] raw = readAllBytes(uri);
                String txt = new String(raw, StandardCharsets.UTF_8);
                final HrAligner.HrSession s = HrAligner.HrSession.fromJson(txt);
                if (s == null) {
                    throw new IllegalArgumentException("Not a valid Watch 4S HR backup JSON.");
                }
                HrSessionStore.saveImported(MainActivity.this, s);
                runOnUiThread(() -> {
                    lastSessionsSignature = "";
                    reloadSessions(true);
                    showStatus("Restored HR backup (" + s.heartrate.length + " samples).", C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("HR backup restore failed: " + e.getMessage(), C_RED));
            }
        });
    }

    private void loadFitFromUri(final Uri uri) {
        showStatus("Reading .fit file...", C_SECONDARY);
        executor.execute(() -> {
            try {
                final String name = queryDisplayName(uri);
                final byte[] bytes = readAllBytes(uri);
                final FitHrInjector.FitSummary summary = FitHrInjector.inspect(
                        bytes, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                runOnUiThread(() -> applyLoadedFit(bytes, name, summary,
                        "Loaded " + name + " (" + summary.recordCount + " records)."));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Could not parse .fit file: " + e.getMessage(), C_RED));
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
                        "Loaded synced XOSS ride: " + f.getName() + "."));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Could not parse synced .fit: " + e.getMessage(), C_RED));
            }
        });
    }

    private void applyLoadedFit(byte[] bytes, String name, FitHrInjector.FitSummary summary, String msg) {
        currentRawFit = bytes;
        currentFitFilename = name;
        currentFitSummary = summary;
        manualOffsetSec = 0L;
        lastUploadedActivityId = 0L;
        updateSegmentedOffsetVisual();
        btnViewStrava.setVisibility(View.GONE);
        updateFitCard();
        autoSelectMatchingSession();
        recomputeMerge();
        showStatus(msg, C_GREEN);
    }

    private void updateFitCard() {
        if (currentFitSummary == null) return;
        FitHrInjector.FitSummary s = currentFitSummary;
        String startStr = s.firstTimestampUnixSec > 0
                ? fmtDateTime.format(new Date(s.firstTimestampUnixSec * 1000L))
                : "Unknown time";
        String crcNote = (s.headerCrcValid && s.fileCrcValid) ? "CRC OK" : "CRC warning";
        tvFitInfo.setText(String.format(Locale.US, "%s  ·  %s\n%s  ·  %d recs  ·  %s",
                currentFitFilename, startStr, s.describeDevice(), s.recordCount, crcNote));
        tvFitInfo.setTextColor(C_SECONDARY);
    }

    private static String formatDurationSec(double sec) {
        int total = Math.max(0, (int) Math.round(sec));
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    // Battery optimization: avoid re-parsing JSON & recomputing FIT on every onResume when unchanged
    private void reloadSessionsIfChanged() {
        List<HrAligner.HrSession> latest = HrSessionStore.loadAll(this);
        String sig = latest.isEmpty() ? "empty" : (latest.size() + ":" + latest.get(0).startTimeMs + ":" + latest.get(0).heartrate.length);
        if (sig.equals(lastSessionsSignature)) {
            return;
        }
        applySessionsList(latest, false);
    }

    private void reloadSessions(boolean autoMatch) {
        applySessionsList(HrSessionStore.loadAll(this), autoMatch);
    }

    private void applySessionsList(List<HrAligner.HrSession> loaded, boolean autoMatch) {
        hrSessions = loaded;
        lastSessionsSignature = loaded.isEmpty() ? "empty"
                : (loaded.size() + ":" + loaded.get(0).startTimeMs + ":" + loaded.get(0).heartrate.length);

        List<String> labels = new ArrayList<>();
        if (hrSessions.isEmpty()) {
            labels.add("No Watch 4S HR sessions yet");
            selectedSessionIdx = -1;
            tvSessionInfo.setText("Record Spinning on Watch 4S and sync in Haylou Fun.");
        } else {
            for (HrAligner.HrSession s : hrSessions) {
                String dt = fmtDateTime.format(new Date(s.startTimeMs));
                labels.add(String.format(Locale.US, "%s — %s (%d pts · %d bpm)",
                        dt, s.sportTypeName(), s.heartrate.length, s.avgValidBpm()));
            }
            if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
                selectedSessionIdx = 0;
            }
        }

        updatingSpinner = true;
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    TextView tv = (TextView) v;
                    tv.setTextColor(C_TEXT);
                    tv.setTextSize(13.5f);
                    tv.setFontFeatureSettings("tnum");
                }
                return v;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                v.setBackgroundColor(C_SURFACE);
                if (v instanceof TextView) {
                    TextView tv = (TextView) v;
                    tv.setTextColor(C_TEXT);
                    tv.setTextSize(14f);
                    tv.setPadding(dp(14), dp(12), dp(14), dp(12));
                }
                return v;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSessions.setAdapter(adapter);
        if (selectedSessionIdx >= 0 && selectedSessionIdx < labels.size()) {
            spSessions.setSelection(selectedSessionIdx);
        }
        updatingSpinner = false;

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
            updatingSpinner = true;
            spSessions.setSelection(idx);
            updatingSpinner = false;
            updateSelectedSessionDetails();
        }
    }

    private void updateSelectedSessionDetails() {
        if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) return;
        HrAligner.HrSession s = hrSessions.get(selectedSessionIdx);
        tvSessionInfo.setText(String.format(Locale.US,
                "%d samples  ·  dt %.1fs  ·  %d–%d bpm",
                s.validSampleCount(), s.effectiveIntervalSec(), s.minValidBpm(), s.maxValidBpm()));
    }

    private void recomputeMerge() {
        if (currentRawFit == null || currentFitSummary == null) {
            currentMerge = null;
            metricGrid.setVisibility(View.GONE);
            sparklineView.setRideData(new int[0], new float[0], Float.NaN, Float.NaN, null);
            tvMetrics.setText("Load a XOSS .fit ride to preview telemetry and HR alignment.");
            tvMetrics.setTextColor(C_TERTIARY);
            tvOffsetInfo.setText("Clock offset: Auto");
            setControlEnabled(btnSaveLocal, false);
            setControlEnabled(btnUploadStrava, false);
            setControlEnabled(btnUploadIntervals, false);
            return;
        }
        if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
            currentMerge = null;
            FitHrInjector.FitSummary s = currentFitSummary;
            populateMetricGrid(s, s.nativeAvgBpm, s.nativeAnalytics);
            sparklineView.setRideData(
                    s.nativeHrSparklineBpm, s.elevationSparklineM, s.minElevationM, s.maxElevationM, s.nativeAnalytics);
            if (s.existingHrCount > 0) {
                double pct = s.recordCount > 0 ? (s.existingHrCount * 100.0 / s.recordCount) : 0.0;
                tvMetrics.setText(String.format(Locale.US,
                        "Native HR %.1f%%  ·  Avg %d  ·  Max %d  ·  Min %d bpm",
                        pct, s.nativeAvgBpm, s.nativeMaxBpm, s.nativeMinBpm));
                tvMetrics.setTextColor(C_GREEN);
            } else {
                tvMetrics.setText("Elevation & speed ready — sync Watch 4S in Haylou Fun to add HR.");
                tvMetrics.setTextColor(C_SECONDARY);
            }
            tvOffsetInfo.setText(String.format(Locale.US, "Elapsed %s  ·  Waiting for Watch 4S session",
                    formatDurationSec(s.effectiveElapsedSec())));
            boolean canActRaw = s.existingHrCount > 0;
            setControlEnabled(btnSaveLocal, canActRaw);
            setControlEnabled(btnUploadStrava, canActRaw);
            setControlEnabled(btnUploadIntervals, canActRaw && IntervalsClient.isConfigured(this));
            return;
        }

        final byte[] fitSnapshot = currentRawFit;
        final HrAligner.HrSession sess = hrSessions.get(selectedSessionIdx);
        final long offsetSnapshot = manualOffsetSec;
        final int maxHr = IntervalsClient.getMaxHr(this);
        final int restHr = IntervalsClient.getRestingHr(this);
        updateSelectedSessionDetails();

        executor.execute(() -> {
            try {
                final FitHrInjector.MergeResult mr = FitHrInjector.injectHeartRate(
                        fitSnapshot, sess, offsetSnapshot, maxHr, restHr);
                runOnUiThread(() -> {
                    currentMerge = mr;
                    FitHrInjector.FitSummary s = mr.originalSummary;
                    populateMetricGrid(s, mr.avgBpm, mr.analytics);
                    sparklineView.setRideData(
                            mr.sparklineBpm, s.elevationSparklineM, s.minElevationM, s.maxElevationM, mr.analytics);

                    double cov = mr.coveragePct();
                    int covColor = cov >= 85.0 ? C_GREEN : (cov >= 50.0 ? C_ORANGE : C_RED);
                    tvMetrics.setText(String.format(Locale.US,
                            "HR Overlap %.1f%% (%d/%d)  ·  Avg %d  ·  Max %d  ·  Min %d bpm",
                            cov, mr.matchedRecords, mr.totalRecords, mr.avgBpm, mr.maxBpm, mr.minBpm));
                    tvMetrics.setTextColor(covColor);

                    long tzH = mr.alignment.autoTzShiftSec / 3600L;
                    String warn = cov < 80.0 ? "  ·  Low overlap" : "";
                    tvOffsetInfo.setText(String.format(Locale.US,
                            "Elapsed %s  ·  TZ %+dh  ·  Offset %+ds  ·  Zones %d/%d%s",
                            formatDurationSec(s.effectiveElapsedSec()), tzH, mr.alignment.manualOffsetSec,
                            mr.analytics.maxHrUsed, mr.analytics.restingHrUsed, warn));

                    boolean ready = mr.mergedFit != null && mr.mergedFit.length > 16;
                    setControlEnabled(btnSaveLocal, ready);
                    setControlEnabled(btnUploadStrava, ready);
                    setControlEnabled(btnUploadIntervals, ready && IntervalsClient.isConfigured(MainActivity.this));

                    if (pendingAutoUpload) {
                        pendingAutoUpload = false;
                        if (ready && cov >= 70.0) {
                            onUploadStravaClicked();
                        } else {
                            showStatus("Auto-upload paused (" + String.format(Locale.US, "%.0f%%", cov)
                                    + " overlap). Adjust offset or check Watch 4S session.", C_ORANGE);
                        }
                    }
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    currentMerge = null;
                    showStatus("Merge failed: " + e.getMessage(), C_RED);
                });
            }
        });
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
        if (currentMerge != null && currentMerge.mergedFit != null && currentMerge.mergedFit.length > 16) {
            return currentMerge.mergedFit;
        }
        if (currentRawFit != null && currentFitSummary != null && currentFitSummary.existingHrCount > 0) {
            return currentRawFit;
        }
        return null;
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
        if (uri == null) {
            throw new IllegalStateException("MediaStore could not create file in Downloads.");
        }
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
        showStatus("Saving " + filename + "...", C_SECONDARY);
        executor.execute(() -> {
            try {
                final String path = saveFitToDownloads(fitBytes, filename);
                runOnUiThread(() -> showStatus("Saved " + path + " (CRC verified).", C_GREEN));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Save failed: " + e.getMessage(), C_RED));
            }
        });
    }

    private void onUploadStravaClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        final FitHrInjector.MergeResult mr = currentMerge;
        final String filename = buildOutputFilename();

        if (StravaClient.isConnected(this)) {
            final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString() : "";
            setControlEnabled(btnUploadStrava, false);
            showStatus("Uploading via Strava API...", C_SECONDARY);
            executor.execute(() -> {
                String localPath = "";
                try {
                    localPath = saveFitToDownloads(fitBytes, filename);
                } catch (Exception ignored) {}
                final String savedPath = localPath;
                try {
                    final StravaClient.UploadOutcome out = StravaClient.uploadFit(
                            MainActivity.this, fitBytes, filename, title);
                    runOnUiThread(() -> {
                        setControlEnabled(btnUploadStrava, true);
                        if (out.error != null && !out.error.isEmpty()) {
                            showStatus("Strava rejected upload: " + out.error, C_RED);
                        } else if (out.activityId > 0L) {
                            lastUploadedActivityId = out.activityId;
                            btnViewStrava.setVisibility(View.VISIBLE);
                            showStatus("Uploaded to Strava (#" + out.activityId + ")."
                                    + (savedPath.isEmpty() ? "" : " Backup: " + savedPath), C_GREEN);
                        } else {
                            showStatus("Upload queued on Strava (#" + out.uploadId + "): " + out.status, C_GREEN);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(() -> {
                        setControlEnabled(btnUploadStrava, true);
                        showStatus("Strava API error: " + e.getMessage(), C_RED);
                    });
                }
            });
            return;
        }

        setControlEnabled(btnUploadStrava, false);
        showStatus("Staging " + filename + " for Strava...", C_SECONDARY);
        final String summaryStr = mr != null
                ? String.format(Locale.US, "Avg %d bpm · Max %d bpm · %.0f%% HR", mr.avgBpm, mr.maxBpm, mr.coveragePct())
                : String.format(Locale.US, "Avg %d bpm · Max %d bpm",
                        currentFitSummary.nativeAvgBpm, currentFitSummary.nativeMaxBpm);
        executor.execute(() -> {
            try {
                final File staged = XossSyncStore.stageMergedFit(MainActivity.this, filename, fitBytes);
                String icuNote = "";
                if (IntervalsClient.isConfigured(MainActivity.this) && IntervalsClient.isAutoUploadEnabled(MainActivity.this)) {
                    try {
                        String title = etRideTitle.getText() != null ? etRideTitle.getText().toString() : "";
                        IntervalsClient.UploadResult icu = IntervalsClient.uploadFit(MainActivity.this, fitBytes, filename, title);
                        if (icu.ok) icuNote = " · Intervals.icu synced";
                    } catch (Exception ignored) {}
                }
                final String finalIcuNote = icuNote;
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadStrava, true);
                    refreshXossBleCard();
                    showStatus("Saved " + staged.getName() + finalIcuNote + ".", C_GREEN);
                    openFreeStravaWebUploader(staged.getName(), summaryStr);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadStrava, true);
                    showStatus("Could not stage merged .fit: " + e.getMessage(), C_RED);
                });
            }
        });
    }

    private void openFreeStravaWebUploader(String stagedName, String summary) {
        Intent i = new Intent(this, StravaWebUploadActivity.class);
        if (stagedName != null) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_FILE_NAME, stagedName);
        if (summary != null) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_SUMMARY, summary);
        startActivity(i);
    }

    // ── Header, XOSS BLE, & Intervals.icu State Refresh ───────────────────────

    private void refreshStravaHeader() {
        if (StravaClient.isConnected(this)) {
            String name = StravaClient.getAthleteName(this);
            tvHeaderSubtitle.setText("Strava API connected" + (name.isEmpty() ? "" : " · " + name));
            tvHeaderSubtitle.setTextColor(C_GREEN);
        } else {
            tvHeaderSubtitle.setText("$0 Free Strava · Opportunistic BLE");
            tvHeaderSubtitle.setTextColor(C_TERTIARY);
        }
    }

    private void refreshXossBleCard() {
        if (tvXossDevice == null) return;
        if (XossSyncStore.isPaired(this)) {
            tvXossDevice.setText(XossSyncStore.getPairedName(this));
            dotXossStatus.setBackground(roundedBg(C_GREEN, 0, 5));
            setControlEnabled(btnSyncXoss, true);
        } else {
            tvXossDevice.setText("No XOSS Paired");
            dotXossStatus.setBackground(roundedBg(C_TERTIARY, 0, 5));
            setControlEnabled(btnSyncXoss, false);
        }
        long lastMs = XossSyncStore.getLastSyncMs(this);
        String when = lastMs > 0L ? (" · " + fmtDateTime.format(new Date(lastMs))) : "";
        int pendingCount = XossSyncStore.listPendingFits(this).size();
        String pend = pendingCount > 0 ? ("\n" + pendingCount + " ride(s) awaiting Watch 4S HR") : "";
        tvXossStatus.setText(XossSyncStore.getLastStatus(this) + when + pend);

        File latestReady = XossSyncStore.getLatestReadyFit(this);
        if (latestReady != null) {
            tvHeroReadySub.setText(latestReady.getName() + " · Tap Choose Files -> Save");
            heroReadyBanner.setVisibility(View.VISIBLE);
        } else {
            heroReadyBanner.setVisibility(View.GONE);
        }
    }

    private void refreshIntervalsCard() {
        if (tvIntervalsStatus == null) return;
        int maxHr = IntervalsClient.getMaxHr(this);
        int restHr = IntervalsClient.getRestingHr(this);
        if (IntervalsClient.isConfigured(this)) {
            String nm = IntervalsClient.getAthleteName(this);
            String autoStr = IntervalsClient.isAutoUploadEnabled(this) ? "Auto-sync ON" : "Manual";
            tvIntervalsStatus.setText((nm.isEmpty() ? "Connected" : nm) + " · " + autoStr + " · " + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(C_GREEN);
        } else {
            tvIntervalsStatus.setText("$0 free backup & analytics · Zones " + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(C_TERTIARY);
        }
        if (btnUploadIntervals != null) {
            setControlEnabled(btnUploadIntervals, getActiveFitBytesForExport() != null && IntervalsClient.isConfigured(this));
        }
    }

    // ── BLE Permissions & XOSS Scanner ────────────────────────────────────────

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
        if (requestCode != REQ_BLE_PERMS) return;
        int act = pendingPermAction;
        pendingPermAction = 0;
        if (!XossBleSyncService.hasBlePermissions(this)) {
            showStatus("Nearby Devices permission is required for XOSS BLE sync.", C_ORANGE);
            return;
        }
        if (act == 1) showXossPairScannerDialog();
        else if (act == 2) startSyncXossFlow();
        else if (act == 3) XossBleSyncService.updatePassiveScanRegistration(this);
    }

    private void startPairXossFlow() {
        if (!ensureBlePermissions(1)) return;
        showXossPairScannerDialog();
    }

    private void startSyncXossFlow() {
        if (!XossSyncStore.isPaired(this)) {
            startPairXossFlow();
            return;
        }
        if (!ensureBlePermissions(2)) return;
        showStatus("Connecting to " + XossSyncStore.getPairedName(this) + "...", C_SECONDARY);
        boolean ok = XossBleSyncService.requestSync(this, false);
        if (!ok) {
            showStatus("Could not start BLE sync — verify Bluetooth is on.", C_ORANGE);
        }
    }

    private void showXossPairScannerDialog() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Turn on Bluetooth and power on your XOSS G+ Gen2.", Toast.LENGTH_LONG).show();
            return;
        }
        final BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            Toast.makeText(this, "BLE scanner unavailable.", Toast.LENGTH_SHORT).show();
            return;
        }

        final LinkedHashMap<String, String> foundNames = new LinkedHashMap<>();
        final LinkedHashMap<String, Boolean> foundIsXoss = new LinkedHashMap<>();
        final List<String> macOrder = new ArrayList<>();
        final List<String> displayList = new ArrayList<>();
        final ArrayAdapter<String> listAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, displayList);

        displayList.add("Scanning for XOSS G+ Gen2 (power unit on)...");

        final boolean[] scanning = {true};
        final ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult res) {
                if (res == null || res.getDevice() == null) return;
                BluetoothDevice dev = res.getDevice();
                String mac = dev.getAddress();
                if (mac == null) return;
                String name = null;
                try {
                    name = dev.getName();
                } catch (SecurityException ignored) {}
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
                    macOrder.clear();
                    displayList.clear();
                    for (Map.Entry<String, String> e : foundNames.entrySet()) {
                        if (Boolean.TRUE.equals(foundIsXoss.get(e.getKey()))) {
                            macOrder.add(e.getKey());
                            displayList.add(e.getValue() + "  (" + e.getKey() + ")  [XOSS]");
                        }
                    }
                    for (Map.Entry<String, String> e : foundNames.entrySet()) {
                        if (!Boolean.TRUE.equals(foundIsXoss.get(e.getKey()))) {
                            macOrder.add(e.getKey());
                            displayList.add(e.getValue() + "  (" + e.getKey() + ")");
                        }
                    }
                    listAdapter.notifyDataSetChanged();
                });
            }
        };

        Runnable stopScan = () -> {
            if (scanning[0]) {
                scanning[0] = false;
                try {
                    scanner.stopScan(cb);
                } catch (Throwable ignored) {}
            }
        };

        try {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                    .build();
            scanner.startScan(null, settings, cb);
            mainHandler.postDelayed(stopScan, 10_000L);
        } catch (SecurityException se) {
            Toast.makeText(this, "Bluetooth scan permission denied.", Toast.LENGTH_SHORT).show();
            return;
        }

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle("Select XOSS Bike Computer")
                .setAdapter(listAdapter, (d, which) -> {
                    stopScan.run();
                    if (which >= 0 && which < macOrder.size()) {
                        String mac = macOrder.get(which);
                        String nm = foundNames.get(mac);
                        XossSyncStore.savePairedDevice(MainActivity.this, mac, nm);
                        XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                        refreshXossBleCard();
                        showStatus("Paired " + nm + " (" + mac + "). Tap Sync to baseline.", C_GREEN);
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> stopScan.run())
                .setOnDismissListener(d -> stopScan.run());

        if (XossSyncStore.isPaired(this)) {
            dlg.setNeutralButton("Forget Unit", (d, w) -> {
                stopScan.run();
                XossSyncStore.clearPairedDevice(MainActivity.this);
                XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                refreshXossBleCard();
            });
        }
        dlg.show();
    }

    // ── Intervals.icu & Optional Strava API Dialogs ───────────────────────────

    private void showIntervalsSetupDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView help = new TextView(this);
        help.setText("Intervals.icu provides $0 automatic background uploads, CTL/ATL/TSB Fitness charts, HR Zones, and permanent .fit archiving:\n\n"
                + "1. Sign in free at intervals.icu\n"
                + "2. Open Settings → Developer Settings → API Key\n"
                + "3. Paste your API Key below and tap Save & Verify.");
        help.setTextSize(12.5f);
        help.setPadding(0, 0, 0, dp(10));
        box.addView(help);

        final EditText etKey = new EditText(this);
        etKey.setHint("Intervals.icu Personal API Key");
        etKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        etKey.setText(IntervalsClient.getApiKey(this));
        box.addView(etKey);

        final Switch swAuto = new Switch(this);
        swAuto.setText("Auto-upload every merged ride (0 taps)");
        swAuto.setChecked(IntervalsClient.isAutoUploadEnabled(this));
        swAuto.setPadding(0, dp(8), 0, dp(8));
        box.addView(swAuto);

        LinearLayout hrRow = new LinearLayout(this);
        hrRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText etMaxHr = new EditText(this);
        etMaxHr.setHint("Max HR (190)");
        etMaxHr.setInputType(InputType.TYPE_CLASS_NUMBER);
        etMaxHr.setText(String.valueOf(IntervalsClient.getMaxHr(this)));
        etMaxHr.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hrRow.addView(etMaxHr);

        final EditText etRestHr = new EditText(this);
        etRestHr.setHint("Rest HR (60)");
        etRestHr.setInputType(InputType.TYPE_CLASS_NUMBER);
        etRestHr.setText(String.valueOf(IntervalsClient.getRestingHr(this)));
        etRestHr.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hrRow.addView(etRestHr);
        box.addView(hrRow);

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle("Intervals.icu & HR Zones")
                .setView(box)
                .setPositiveButton("Save & Verify", (d, which) -> {
                    IntervalsClient.setAutoUploadEnabled(MainActivity.this, swAuto.isChecked());
                    try {
                        int mx = Integer.parseInt(etMaxHr.getText().toString().trim());
                        int rs = Integer.parseInt(etRestHr.getText().toString().trim());
                        IntervalsClient.saveHrSettings(MainActivity.this, mx, rs);
                    } catch (NumberFormatException ignored) {}

                    final String key = etKey.getText().toString().trim();
                    if (key.isEmpty()) {
                        refreshIntervalsCard();
                        recomputeMerge();
                        showStatus("Saved HR Zones (" + IntervalsClient.getMaxHr(MainActivity.this)
                                + "/" + IntervalsClient.getRestingHr(MainActivity.this) + " bpm).", C_GREEN);
                        return;
                    }
                    showStatus("Verifying Intervals.icu API key...", C_SECONDARY);
                    executor.execute(() -> {
                        try {
                            final IntervalsProtocol.AthleteProfile prof = IntervalsClient.verifyAndSaveKey(MainActivity.this, key);
                            runOnUiThread(() -> {
                                refreshIntervalsCard();
                                recomputeMerge();
                                String who = prof.name.isEmpty() ? prof.id : prof.name;
                                showStatus("Intervals.icu connected" + (who.isEmpty() ? "." : " as " + who + "."), C_GREEN);
                            });
                        } catch (final Exception e) {
                            runOnUiThread(() -> showStatus("Intervals.icu error: " + e.getMessage(), C_RED));
                        }
                    });
                })
                .setNegativeButton("Cancel", null);

        if (IntervalsClient.isConfigured(this)) {
            dlg.setNeutralButton("Disconnect", (d, w) -> {
                IntervalsClient.disconnect(MainActivity.this);
                refreshIntervalsCard();
                showStatus("Disconnected Intervals.icu.", C_TERTIARY);
            });
        }
        dlg.show();
    }

    private void onUploadIntervalsClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        if (!IntervalsClient.isConfigured(this)) {
            showIntervalsSetupDialog();
            return;
        }
        final String filename = buildOutputFilename();
        final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString() : "";
        setControlEnabled(btnUploadIntervals, false);
        showStatus("Uploading to Intervals.icu...", C_SECONDARY);
        executor.execute(() -> {
            try {
                final IntervalsClient.UploadResult res = IntervalsClient.uploadFit(
                        MainActivity.this, fitBytes, filename, title);
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadIntervals, true);
                    showStatus(res.message, res.ok ? C_GREEN : C_ORANGE);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadIntervals, true);
                    showStatus("Intervals.icu upload failed: " + e.getMessage(), C_RED);
                });
            }
        });
    }

    private void showStravaSetupDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView help = new TextView(this);
        help.setText("Optional Strava API setup (requires a paid Strava Subscription — free accounts should use Upload to Strava (Free)):\n\n"
                + "1. Visit strava.com/settings/api\n"
                + "2. Set Authorization Callback Domain to: localhost\n"
                + "3. Paste your Client ID and Client Secret below.");
        help.setTextSize(12.5f);
        help.setPadding(0, 0, 0, dp(10));
        box.addView(help);

        final EditText etId = new EditText(this);
        etId.setHint("Strava Client ID");
        etId.setInputType(InputType.TYPE_CLASS_NUMBER);
        etId.setText(StravaClient.getClientId(this));
        box.addView(etId);

        final EditText etSecret = new EditText(this);
        etSecret.setHint("Strava Client Secret");
        etSecret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etSecret.setText(StravaClient.getClientSecret(this));
        box.addView(etSecret);

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle("Strava API (Paid Sub)")
                .setView(box)
                .setPositiveButton("Connect", (d, which) -> {
                    String cid = etId.getText().toString().trim();
                    String csec = etSecret.getText().toString().trim();
                    if (cid.isEmpty() || csec.isEmpty()) {
                        showStatus("Enter both Client ID and Client Secret.", C_ORANGE);
                        return;
                    }
                    StravaClient.saveCredentials(MainActivity.this, cid, csec);
                    Intent auth = new Intent(Intent.ACTION_VIEW, StravaClient.buildAuthorizeUri(cid));
                    Bundle extras = new Bundle();
                    extras.putBinder("android.support.customtabs.extra.SESSION", null);
                    auth.putExtras(extras);
                    startActivity(auth);
                })
                .setNegativeButton("Cancel", null);

        if (StravaClient.isConnected(this)) {
            dlg.setNeutralButton("Disconnect", (d, which) -> {
                StravaClient.disconnect(MainActivity.this);
                refreshStravaHeader();
                showStatus("Disconnected Strava API.", C_TERTIARY);
            });
        }
        dlg.show();
    }

    private void showStatus(String msg, int color) {
        tvStatus.setText(msg);
        tvStatus.setTextColor(color);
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
