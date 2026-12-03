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
 * Luma iOS / Apple Liquid Glass dark OLED companion app for XOSS G+ Gen2 + Watch 4S.
 * Organized into 3 focused, swipeable tabs (Sync · Ride · Cloud) with a 120Hz
 * velocity-seeded spring pager and a floating frosted capsule bottom tab bar.
 */
public final class MainActivity extends Activity {

    private static final int REQ_PICK_FIT = 1001;
    private static final int REQ_IMPORT_HR_BACKUP = 1002;
    private static final int REQ_BLE_PERMS = 1003;
    private static final String APP_PREFS = "xoss_merger_prefs";
    private static final String K_AUTO_UPLOAD = "auto_upload_on_share";

    private static final int TAB_SYNC = 0;
    private static final int TAB_RIDE = 1;
    private static final int TAB_CLOUD = 2;

    private static boolean passiveScanArmedOnce = false;

    // Luma iOS / Apple Dark OLED palette (true #000000 canvas, monochrome white primary controls, restrained accents)
    private static final int C_BG = Color.parseColor("#000000");
    private static final int C_SURFACE = Color.parseColor("#141416");
    private static final int C_SURFACE_DEEP = Color.parseColor("#0D0D0F");
    private static final int C_FILL = Color.parseColor("#222226");
    private static final int C_FILL_ACTIVE = Color.parseColor("#323238");
    private static final int C_RIM = Color.parseColor("#1CFFFFFF");
    private static final int C_SEP = Color.parseColor("#14FFFFFF");
    private static final int C_TEXT = Color.parseColor("#FFFFFF");
    private static final int C_SECONDARY = Color.parseColor("#AEAEB2");
    private static final int C_TERTIARY = Color.parseColor("#8E8E93");
    private static final int C_ACCENT = Color.parseColor("#FF5A1F"); // Reserved for Strava upload CTA & ready dot
    private static final int C_BLUE = Color.parseColor("#0A84FF");
    private static final int C_GREEN = Color.parseColor("#30D158");
    private static final int C_ORANGE = Color.parseColor("#FF9F0A");
    private static final int C_PINK = Color.parseColor("#FF375F");   // Heart rate data
    private static final int C_CYAN = Color.parseColor("#64D2FF");   // Elevation data
    private static final int C_RED = Color.parseColor("#FF453A");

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

    // Tab navigation chrome
    private FluidTabPager tabPager;
    private AppleFloatingTabBar floatingTabBar;
    private final LinearLayout[] tabRoots = new LinearLayout[3];

    // Tab 0: Sync views
    private TextView tvSyncSubtitle;
    private LinearLayout heroReadyBanner;
    private TextView tvHeroReadySub;
    private View dotXossStatus;
    private TextView tvXossDevice;
    private TextView tvXossStatus;
    private TextView btnSyncXoss;
    private Switch swAutoBle;
    private TextView tvOverviewFit;
    private TextView tvOverviewHr;

    // Tab 1: Ride views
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
    private TextView btnQuickUploadRide;

    // Tab 2: Cloud views
    private EditText etRideTitle;
    private TextView btnUploadStrava;
    private TextView btnViewStrava;
    private TextView tvIntervalsStatus;
    private TextView btnUploadIntervals;
    private TextView btnSaveLocal;

    // Transient floating status capsule
    private TextView tvStatusPill;
    private final Runnable hideStatusRunnable = () -> {
        if (tvStatusPill != null) {
            tvStatusPill.animate().alpha(0f).translationY(dp(6)).setDuration(200)
                    .setInterpolator(appleEaseOut)
                    .withEndAction(() -> tvStatusPill.setVisibility(View.GONE))
                    .start();
        }
    };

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
                showStatus("Received Watch 4S heart rate session.", C_GREEN);
            } else if (XossBleSyncService.ACTION_SYNC_STATE.equals(act)) {
                String st = intent.getStringExtra(XossBleSyncService.EXTRA_STATUS);
                String fitPath = intent.getStringExtra(XossBleSyncService.EXTRA_SYNCED_FIT_PATH);
                refreshXossBleCard();
                if (st != null && !st.isEmpty()) {
                    showStatus(st, C_TEXT);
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
    public void onBackPressed() {
        if (tabPager != null && tabPager.getCurrentPage() != TAB_SYNC) {
            tabPager.setCurrentPage(TAB_SYNC, true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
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

    // ── Design System Primitives (Luma iOS + Apple Fluid Interfaces) ──────────

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int hairlinePx() {
        return Math.max(1, Math.round(0.6f * getResources().getDisplayMetrics().density));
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

    private void attachApplePressPhysics(final View view, final boolean heavy) {
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnTouchListener((v, ev) -> {
            if (!v.isEnabled()) return false;
            int action = ev.getActionMasked();
            float downScale = heavy ? 0.975f : 0.95f;
            if (action == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (reducedMotion) {
                    v.animate().alpha(0.75f).setDuration(75).start();
                } else {
                    v.animate().scaleX(downScale).scaleY(downScale).alpha(0.86f)
                            .setDuration(75).setInterpolator(appleEaseOut).start();
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                float x = ev.getX(), y = ev.getY();
                int slop = dp(10);
                if (x < -slop || y < -slop || x > v.getWidth() + slop || y > v.getHeight() + slop) {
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
        if (v == null) return;
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1.0f : 0.34f);
    }

    private TextView makePill(String label, int bgColor, int strokeColor, int textColor, boolean primaryLarge) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(primaryLarge ? 16f : 13.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        if (primaryLarge) {
            tv.setBackground(roundedBg(bgColor, strokeColor, 16));
            tv.setPadding(dp(20), dp(15), dp(20), dp(15));
            tv.setMinHeight(dp(52));
        } else {
            tv.setBackground(roundedBg(bgColor, strokeColor, 18));
            tv.setPadding(dp(15), dp(8), dp(15), dp(8));
            tv.setMinHeight(dp(36));
        }
        attachApplePressPhysics(tv, primaryLarge);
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
        attachApplePressPhysics(tv, false);
        return tv;
    }

    private TextView makeSectionHeading(String title, boolean first) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(18f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setLetterSpacing(-0.02f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(first ? 2 : 24);
        lp.bottomMargin = dp(10);
        lp.leftMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makePageHeader(String titleText, TextView rightAction, TextView[] subtitleOut) {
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
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(34f);
        tvTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvTitle.setLetterSpacing(-0.03f);
        col.addView(tvTitle);

        if (subtitleOut != null) {
            TextView tvSub = new TextView(this);
            tvSub.setTextColor(C_TERTIARY);
            tvSub.setTextSize(13f);
            tvSub.setPadding(0, dp(3), 0, 0);
            col.addView(tvSub);
            subtitleOut[0] = tvSub;
        }
        header.addView(col);

        if (rightAction != null) {
            header.addView(rightAction);
        }
        return header;
    }

    private LinearLayout makeGroupedSurface() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedBg(C_SURFACE, C_RIM, 22));
        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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

    private LinearLayout makeMetricCell(String label, int valueColor, TextView[] outRef, int idx) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cell.setPadding(dp(2), dp(4), dp(4), dp(4));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(C_TERTIARY);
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

    private ScrollView makeTabScrollContainer(int tabIndex) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        sv.setFillViewport(true);
        sv.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        sv.setVerticalScrollBarEnabled(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(122));
        sv.addView(content);
        tabRoots[tabIndex] = content;
        return sv;
    }

    // ── Main Frame + 3 Swipeable Tabs + Floating Liquid Glass Tab Bar ────────

    private void buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(C_BG);

        // 1. 120Hz Apple Fluid Swipe Pager hosting 3 independent tab ScrollViews
        tabPager = new FluidTabPager(this);
        tabPager.setReducedMotion(reducedMotion);
        tabPager.addView(buildSyncTab());
        tabPager.addView(buildRideTab());
        tabPager.addView(buildCloudTab());
        frame.addView(tabPager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Top status-bar scroll-edge fade scrim (smoothly masks scrolled content behind clock)
        final View topEdgeScrim = new View(this);
        topEdgeScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#FF000000"), Color.parseColor("#E6000000"), Color.parseColor("#00000000")}));
        final FrameLayout.LayoutParams topScrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46), Gravity.TOP);
        frame.addView(topEdgeScrim, topScrimLp);

        // 3. Bottom scroll-edge fade scrim behind floating tab bar
        final View bottomEdgeScrim = new View(this);
        bottomEdgeScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.parseColor("#F5000000"), Color.parseColor("#CC000000"), Color.parseColor("#00000000")}));
        final FrameLayout.LayoutParams botScrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(114), Gravity.BOTTOM);
        frame.addView(bottomEdgeScrim, botScrimLp);

        // 4. Floating transient status pill right above the tab bar
        tvStatusPill = new TextView(this);
        tvStatusPill.setBackground(roundedBg(Color.parseColor("#F01F1F24"), C_RIM, 20));
        tvStatusPill.setTextColor(C_TEXT);
        tvStatusPill.setTextSize(12.5f);
        tvStatusPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvStatusPill.setGravity(Gravity.CENTER);
        tvStatusPill.setPadding(dp(16), dp(9), dp(16), dp(9));
        tvStatusPill.setVisibility(View.GONE);
        final FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusLp.bottomMargin = dp(92);
        statusLp.leftMargin = dp(24);
        statusLp.rightMargin = dp(24);
        frame.addView(tvStatusPill, statusLp);

        // 5. Luma iOS / Apple Liquid Glass Floating Bottom Capsule Tab Bar
        floatingTabBar = new AppleFloatingTabBar(this);
        final FrameLayout.LayoutParams tabBarLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        tabBarLp.leftMargin = dp(12);
        tabBarLp.rightMargin = dp(12);
        tabBarLp.bottomMargin = dp(10);
        frame.addView(floatingTabBar, tabBarLp);

        // Single source of truth: pager continuous scroll -> floating tab bar 1:1 pill + color blend
        tabPager.setOnProgressListener(new FluidTabPager.OnProgressListener() {
            @Override
            public void onScrollProgress(float progress, int settledPage) {
                floatingTabBar.setScrollProgress(progress);
            }

            @Override
            public void onPageSettled(int page) {
                floatingTabBar.setScrollProgress(page);
            }
        });
        floatingTabBar.setOnTabSelectedListener(index -> tabPager.setCurrentPage(index, true));

        // Edge-to-edge WindowInsets for status bar + gesture nav pill
        if (Build.VERSION.SDK_INT >= 30) {
            frame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                int topPad = sys.top + dp(12);
                int botPad = sys.bottom + dp(106);
                for (LinearLayout root : tabRoots) {
                    if (root != null) root.setPadding(dp(18), topPad, dp(18), botPad);
                }
                topScrimLp.height = sys.top + dp(16);
                topEdgeScrim.setLayoutParams(topScrimLp);

                botScrimLp.height = sys.bottom + dp(102);
                bottomEdgeScrim.setLayoutParams(botScrimLp);

                tabBarLp.bottomMargin = sys.bottom + dp(12);
                floatingTabBar.setLayoutParams(tabBarLp);

                statusLp.bottomMargin = sys.bottom + dp(86);
                tvStatusPill.setLayoutParams(statusLp);
                return insets;
            });
        }

        setContentView(frame);
    }

    // ── Tab 0: Sync (Bike Computer + Queue Overview) ──────────────────────────

    private View buildSyncTab() {
        ScrollView sv = makeTabScrollContainer(TAB_SYNC);
        LinearLayout root = tabRoots[TAB_SYNC];

        TextView btnStravaQuick = makePill("Strava Web", C_FILL, C_RIM, C_TEXT, false);
        btnStravaQuick.setOnClickListener(v -> openFreeStravaWebUploader(null, null));

        TextView[] subHolder = new TextView[1];
        root.addView(makePageHeader("Sync", btnStravaQuick, subHolder));
        tvSyncSubtitle = subHolder[0];

        // Conditional Merged Ride Ready Banner
        heroReadyBanner = new LinearLayout(this);
        heroReadyBanner.setOrientation(LinearLayout.HORIZONTAL);
        heroReadyBanner.setGravity(Gravity.CENTER_VERTICAL);
        heroReadyBanner.setBackground(roundedBg(C_ACCENT, 0, 20));
        heroReadyBanner.setPadding(dp(18), dp(15), dp(18), dp(15));
        LinearLayout.LayoutParams hrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hrlp.bottomMargin = dp(18);
        heroReadyBanner.setLayoutParams(hrlp);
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

        // Bike Computer Surface
        root.addView(makeSectionHeading("Bike Computer", true));
        LinearLayout cardBle = makeGroupedSurface();

        LinearLayout bleTopRow = new LinearLayout(this);
        bleTopRow.setOrientation(LinearLayout.HORIZONTAL);
        bleTopRow.setGravity(Gravity.CENTER_VERTICAL);
        bleTopRow.setPadding(dp(16), dp(16), dp(14), dp(16));

        dotXossStatus = new View(this);
        dotXossStatus.setBackground(roundedBg(C_TERTIARY, 0, 5));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dlp.rightMargin = dp(11);
        dotXossStatus.setLayoutParams(dlp);
        bleTopRow.addView(dotXossStatus);

        LinearLayout xossTextCol = new LinearLayout(this);
        xossTextCol.setOrientation(LinearLayout.VERTICAL);
        xossTextCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        xossTextCol.setPadding(0, 0, dp(10), 0);

        tvXossDevice = new TextView(this);
        tvXossDevice.setTextColor(C_TEXT);
        tvXossDevice.setTextSize(16.5f);
        tvXossDevice.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        xossTextCol.addView(tvXossDevice);

        tvXossStatus = new TextView(this);
        tvXossStatus.setTextColor(C_TERTIARY);
        tvXossStatus.setTextSize(12.5f);
        tvXossStatus.setLineSpacing(dp(2), 1.0f);
        tvXossStatus.setPadding(0, dp(3), 0, 0);
        xossTextCol.addView(tvXossStatus);
        bleTopRow.addView(xossTextCol);

        // Luma signature high-contrast monochrome white primary pill
        btnSyncXoss = makePill("Sync", C_TEXT, 0, Color.BLACK, false);
        btnSyncXoss.setOnClickListener(v -> startSyncXossFlow());
        bleTopRow.addView(btnSyncXoss);
        cardBle.addView(bleTopRow);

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

        LinearLayout bleUtilRow = new LinearLayout(this);
        bleUtilRow.setOrientation(LinearLayout.HORIZONTAL);
        bleUtilRow.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnPair = makeTextAction("Pair Unit", C_TEXT);
        btnPair.setOnClickListener(v -> startPairXossFlow());
        bleUtilRow.addView(btnPair, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        bleUtilRow.addView(vDiv, vdlp);

        TextView btnSkipOld = makeTextAction("Skip Old Rides", C_TERTIARY);
        btnSkipOld.setOnClickListener(v -> confirmSkipOldRides());
        bleUtilRow.addView(btnSkipOld, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardBle.addView(bleUtilRow);
        root.addView(cardBle);

        // Quick Current Session Overview (links smoothly into Ride tab)
        root.addView(makeSectionHeading("Workspace", false));
        LinearLayout cardOverview = makeGroupedSurface();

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
        tvOvFitTitle.setTextColor(C_TEXT);
        tvOvFitTitle.setTextSize(15f);
        ovFitCol.addView(tvOvFitTitle);

        tvOverviewFit = new TextView(this);
        tvOverviewFit.setText("No .fit loaded — sync or pick a ride");
        tvOverviewFit.setTextColor(C_TERTIARY);
        tvOverviewFit.setTextSize(12.5f);
        tvOverviewFit.setPadding(0, dp(2), 0, 0);
        ovFitCol.addView(tvOverviewFit);
        ovFitRow.addView(ovFitCol);

        TextView btnOvPick = makePill("Pick .fit", C_FILL, C_RIM, C_TEXT, false);
        btnOvPick.setOnClickListener(v -> openFitPicker());
        ovFitRow.addView(btnOvPick);
        cardOverview.addView(ovFitRow);

        cardOverview.addView(makeInsetDivider());

        LinearLayout ovHrRow = new LinearLayout(this);
        ovHrRow.setOrientation(LinearLayout.HORIZONTAL);
        ovHrRow.setGravity(Gravity.CENTER_VERTICAL);
        ovHrRow.setPadding(dp(16), dp(14), dp(14), dp(14));
        attachApplePressPhysics(ovHrRow, false);
        ovHrRow.setOnClickListener(v -> tabPager.setCurrentPage(TAB_RIDE, true));

        LinearLayout ovHrCol = new LinearLayout(this);
        ovHrCol.setOrientation(LinearLayout.VERTICAL);
        ovHrCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvOvHrTitle = new TextView(this);
        tvOvHrTitle.setText("Watch 4S Heart Rate");
        tvOvHrTitle.setTextColor(C_TEXT);
        tvOvHrTitle.setTextSize(15f);
        ovHrCol.addView(tvOvHrTitle);

        tvOverviewHr = new TextView(this);
        tvOverviewHr.setText("Checking saved Watch 4S sessions...");
        tvOverviewHr.setTextColor(C_TERTIARY);
        tvOverviewHr.setTextSize(12.5f);
        tvOverviewHr.setPadding(0, dp(2), 0, 0);
        ovHrCol.addView(tvOverviewHr);
        ovHrRow.addView(ovHrCol);

        TextView tvGoRide = new TextView(this);
        tvGoRide.setText("Ride ›");
        tvGoRide.setTextColor(C_SECONDARY);
        tvGoRide.setTextSize(14f);
        tvGoRide.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        ovHrRow.addView(tvGoRide);
        cardOverview.addView(ovHrRow);
        root.addView(cardOverview);

        return sv;
    }

    // ── Tab 1: Ride (Telemetry, Bezier Chart, Zones, Offset & HR Sources) ────

    private View buildRideTab() {
        ScrollView sv = makeTabScrollContainer(TAB_RIDE);
        LinearLayout root = tabRoots[TAB_RIDE];

        TextView btnPickTop = makePill("Pick .fit", C_TEXT, 0, Color.BLACK, false);
        btnPickTop.setOnClickListener(v -> openFitPicker());
        root.addView(makePageHeader("Ride", btnPickTop, null));

        // Telemetry Surface
        LinearLayout cardPreview = makeGroupedSurface();
        cardPreview.setPadding(dp(14), dp(14), dp(14), dp(14));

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

        sparklineView = new HrSparklineView(this);
        sparklineView.setBackground(roundedBg(C_SURFACE_DEEP, C_SEP, 14));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(196));
        slp.bottomMargin = dp(10);
        sparklineView.setLayoutParams(slp);
        cardPreview.addView(sparklineView);

        tvMetrics = new TextView(this);
        tvMetrics.setText("Pick a .fit file or sync XOSS to inspect elevation and heart rate.");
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

        // Apple iOS Segmented Control for Clock Alignment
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

        // Sources Card inside Ride Tab
        root.addView(makeSectionHeading("Sources", false));
        LinearLayout cardSources = makeGroupedSurface();

        LinearLayout fitMetaBox = new LinearLayout(this);
        fitMetaBox.setOrientation(LinearLayout.VERTICAL);
        fitMetaBox.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView tvFitLbl = new TextView(this);
        tvFitLbl.setText("Loaded FIT File");
        tvFitLbl.setTextColor(C_TEXT);
        tvFitLbl.setTextSize(15f);
        tvFitLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        fitMetaBox.addView(tvFitLbl);

        tvFitInfo = new TextView(this);
        tvFitInfo.setText("No .fit file loaded yet.");
        tvFitInfo.setTextColor(C_TERTIARY);
        tvFitInfo.setTextSize(12.5f);
        tvFitInfo.setLineSpacing(dp(2), 1.0f);
        tvFitInfo.setPadding(0, dp(3), 0, 0);
        fitMetaBox.addView(tvFitInfo);
        cardSources.addView(fitMetaBox);

        cardSources.addView(makeInsetDivider());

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

        TextView btnRefreshHr = makePill("Refresh", C_FILL, C_RIM, C_TEXT, false);
        btnRefreshHr.setOnClickListener(v -> {
            lastSessionsSignature = "";
            reloadSessions(true);
        });
        hrHeader.addView(btnRefreshHr);
        hrBox.addView(hrHeader);

        spSessions = new Spinner(this);
        spSessions.setBackground(roundedBg(C_FILL, C_SEP, 12));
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

        TextView btnOpenHaylou = makeTextAction("Open Haylou Fun", C_TEXT);
        btnOpenHaylou.setOnClickListener(v -> {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.yingsheng.hayloufun");
            if (launch != null) startActivity(launch);
            else Toast.makeText(MainActivity.this, "Haylou Fun is not installed", Toast.LENGTH_SHORT).show();
        });
        hrLinks.addView(btnOpenHaylou, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        hrLinks.addView(vDiv, vdlp);

        TextView btnRestore = makeTextAction("Restore Backup", C_TERTIARY);
        btnRestore.setOnClickListener(v -> openBackupPicker());
        hrLinks.addView(btnRestore, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardSources.addView(hrLinks);
        root.addView(cardSources);

        // Quick Export CTA right below preview when a merged ride is active
        btnQuickUploadRide = makePill("Upload to Strava (Free)", C_ACCENT, 0, Color.WHITE, true);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.topMargin = dp(18);
        btnQuickUploadRide.setLayoutParams(qlp);
        setControlEnabled(btnQuickUploadRide, false);
        btnQuickUploadRide.setOnClickListener(v -> onUploadStravaClicked());
        root.addView(btnQuickUploadRide);

        return sv;
    }

    // ── Tab 2: Cloud (Strava, Intervals.icu, Local Archive) ──────────────────

    private View buildCloudTab() {
        ScrollView sv = makeTabScrollContainer(TAB_CLOUD);
        LinearLayout root = tabRoots[TAB_CLOUD];

        root.addView(makePageHeader("Cloud", null, null));

        // 1. Strava Export Surface
        root.addView(makeSectionHeading("Strava", true));
        LinearLayout cardStrava = makeGroupedSurface();

        LinearLayout ctaBox = new LinearLayout(this);
        ctaBox.setOrientation(LinearLayout.VERTICAL);
        ctaBox.setPadding(dp(16), dp(14), dp(16), dp(14));

        etRideTitle = new EditText(this);
        etRideTitle.setHint("Ride title (optional)");
        etRideTitle.setHintTextColor(C_TERTIARY);
        etRideTitle.setTextColor(C_TEXT);
        etRideTitle.setTextSize(14.5f);
        etRideTitle.setSingleLine(true);
        etRideTitle.setBackground(roundedBg(C_FILL, C_SEP, 12));
        etRideTitle.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etlp.bottomMargin = dp(12);
        etRideTitle.setLayoutParams(etlp);
        ctaBox.addView(etRideTitle);

        btnUploadStrava = makePill("Upload to Strava (Free)", C_ACCENT, 0, Color.WHITE, true);
        setControlEnabled(btnUploadStrava, false);
        btnUploadStrava.setOnClickListener(v -> onUploadStravaClicked());
        ctaBox.addView(btnUploadStrava);

        btnViewStrava = makePill("Open Uploaded Ride on Strava", C_GREEN, 0, Color.BLACK, true);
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
        tvAuTitle.setTextColor(C_TEXT);
        tvAuTitle.setTextSize(15f);
        autoUpCol.addView(tvAuTitle);

        TextView tvAuSub = new TextView(this);
        tvAuSub.setText("Opens Strava Web when HR overlap ≥ 70%");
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
        cardStrava.addView(autoUpRow);

        cardStrava.addView(makeInsetDivider());

        LinearLayout extraRow = new LinearLayout(this);
        extraRow.setOrientation(LinearLayout.HORIZONTAL);
        extraRow.setPadding(dp(8), dp(4), dp(8), dp(4));

        TextView btnWebUpload = makeTextAction("Open in Chrome", C_SECONDARY);
        btnWebUpload.setOnClickListener(v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/upload/select"))));
        extraRow.addView(btnWebUpload, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(this);
        vDiv.setBackgroundColor(C_SEP);
        LinearLayout.LayoutParams vdlp = new LinearLayout.LayoutParams(hairlinePx(), dp(20));
        vdlp.gravity = Gravity.CENTER_VERTICAL;
        extraRow.addView(vDiv, vdlp);

        TextView btnApiOpt = makeTextAction("Strava API (Paid)", C_TERTIARY);
        btnApiOpt.setOnClickListener(v -> showStravaSetupDialog());
        extraRow.addView(btnApiOpt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardStrava.addView(extraRow);
        root.addView(cardStrava);

        // 2. Intervals.icu Free Cloud Surface
        root.addView(makeSectionHeading("Intervals.icu", false));
        LinearLayout cardIcu = makeGroupedSurface();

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
        tvIcuTitle.setTextColor(C_TEXT);
        tvIcuTitle.setTextSize(15f);
        icuCol.addView(tvIcuTitle);

        tvIntervalsStatus = new TextView(this);
        tvIntervalsStatus.setTextColor(C_TERTIARY);
        tvIntervalsStatus.setTextSize(12f);
        tvIntervalsStatus.setPadding(0, dp(2), 0, 0);
        icuCol.addView(tvIntervalsStatus);
        icuRow.addView(icuCol);

        TextView btnIcuSetup = makePill("Setup", C_FILL, C_RIM, C_TEXT, false);
        btnIcuSetup.setOnClickListener(v -> showIntervalsSetupDialog());
        icuRow.addView(btnIcuSetup);

        btnUploadIntervals = makePill("Upload", C_TEXT, 0, Color.BLACK, false);
        setControlEnabled(btnUploadIntervals, false);
        LinearLayout.LayoutParams uilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uilp.leftMargin = dp(8);
        btnUploadIntervals.setLayoutParams(uilp);
        btnUploadIntervals.setOnClickListener(v -> onUploadIntervalsClicked());
        icuRow.addView(btnUploadIntervals);
        cardIcu.addView(icuRow);
        root.addView(cardIcu);

        // 3. Local Files & Backups Surface
        root.addView(makeSectionHeading("Local Archive", false));
        LinearLayout cardLocal = makeGroupedSurface();

        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        saveRow.setPadding(dp(16), dp(14), dp(14), dp(14));

        LinearLayout saveCol = new LinearLayout(this);
        saveCol.setOrientation(LinearLayout.VERTICAL);
        saveCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvSaveTitle = new TextView(this);
        tvSaveTitle.setText("Save Merged .fit");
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

        btnSaveLocal = makePill("Save", C_FILL, C_RIM, C_TEXT, false);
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
        tvRestTitle.setTextColor(C_TEXT);
        tvRestTitle.setTextSize(15f);
        restCol.addView(tvRestTitle);

        TextView tvRestSub = new TextView(this);
        tvRestSub.setText("Downloads/XOSS_Merged/hr_backups/");
        tvRestSub.setTextColor(C_TERTIARY);
        tvRestSub.setTextSize(12f);
        tvRestSub.setPadding(0, dp(2), 0, 0);
        restCol.addView(tvRestSub);
        restRow.addView(restCol);

        TextView btnRest = makePill("Restore", C_FILL, C_RIM, C_TEXT, false);
        btnRest.setOnClickListener(v -> openBackupPicker());
        restRow.addView(btnRest);
        cardLocal.addView(restRow);
        root.addView(cardLocal);

        return sv;
    }

    // ── Shared UI Helpers ─────────────────────────────────────────────────────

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
            if (i == 2 && manualOffsetSec == 0L) {
                seg.setBackground(roundedBg(C_FILL_ACTIVE, C_RIM, 9));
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
                .setMessage("Clears queued files and marks all rides currently stored on your XOSS G+ Gen2 as skipped. Only new rides recorded after now will sync.")
                .setPositiveButton("Skip Old Rides", (d, w) -> {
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
                showStatus("Finishing Strava sign-in...", C_TEXT);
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
        showStatus("Importing HR backup JSON...", C_TEXT);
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
                    showStatus("Restored HR backup (" + s.heartrate.length + " samples).", C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("HR backup restore failed: " + e.getMessage(), C_RED));
            }
        });
    }

    private void loadFitFromUri(final Uri uri) {
        showStatus("Reading .fit file...", C_TEXT);
        executor.execute(() -> {
            try {
                final String name = queryDisplayName(uri);
                final byte[] bytes = readAllBytes(uri);
                final FitHrInjector.FitSummary summary = FitHrInjector.inspect(
                        bytes, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                runOnUiThread(() -> applyLoadedFit(bytes, name, summary,
                        "Loaded " + name + " (" + summary.recordCount + " records)."));
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Could not parse .fit: " + e.getMessage(), C_RED));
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
                        "Loaded synced ride: " + f.getName() + "."));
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
        // Glide smoothly into the Ride tab so the telemetry chart is immediately in view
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
        tvFitInfo.setText(String.format(Locale.US, "%s  ·  %s\n%s  ·  %d recs  ·  %s",
                currentFitFilename, startStr, s.describeDevice(), s.recordCount, crcNote));
        tvFitInfo.setTextColor(C_SECONDARY);

        if (tvOverviewFit != null) {
            tvOverviewFit.setText(String.format(Locale.US, "%s · %.2f km",
                    currentFitFilename, s.sessionDistanceM / 1000.0));
            tvOverviewFit.setTextColor(C_SECONDARY);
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

        List<String> labels = new ArrayList<>();
        if (hrSessions.isEmpty()) {
            labels.add("No Watch 4S HR sessions yet");
            selectedSessionIdx = -1;
            tvSessionInfo.setText("Record Spinning on Watch 4S and sync in Haylou Fun.");
            if (tvOverviewHr != null) tvOverviewHr.setText("No Watch 4S HR sessions saved yet");
        } else {
            for (HrAligner.HrSession s : hrSessions) {
                String dt = fmtDateTime.format(new Date(s.startTimeMs));
                labels.add(String.format(Locale.US, "%s — %s (%d pts · %d bpm)",
                        dt, s.sportTypeName(), s.heartrate.length, s.avgValidBpm()));
            }
            if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
                selectedSessionIdx = 0;
            }
            if (tvOverviewHr != null) {
                HrAligner.HrSession first = hrSessions.get(0);
                tvOverviewHr.setText(String.format(Locale.US, "%d session(s) · Latest %s (%d bpm avg)",
                        hrSessions.size(), fmtDateTime.format(new Date(first.startTimeMs)), first.avgValidBpm()));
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
            tvMetrics.setText("Pick a .fit file or sync XOSS to preview elevation & HR.");
            tvMetrics.setTextColor(C_TERTIARY);
            tvOffsetInfo.setText("Clock offset: Auto");
            updateExportButtonsEnabled(false);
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
                tvMetrics.setText("Elevation & speed ready — sync Watch 4S in Haylou Fun for HR.");
                tvMetrics.setTextColor(C_SECONDARY);
            }
            tvOffsetInfo.setText(String.format(Locale.US, "Elapsed %s  ·  Waiting for Watch 4S session",
                    formatDurationSec(s.effectiveElapsedSec())));
            updateExportButtonsEnabled(s.existingHrCount > 0);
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
                    updateExportButtonsEnabled(ready);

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
        showStatus("Saving " + filename + "...", C_TEXT);
        executor.execute(() -> {
            try {
                final String path = saveFitToDownloads(fitBytes, filename);
                runOnUiThread(() -> showStatus("Saved " + path, C_GREEN));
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
            setControlEnabled(btnQuickUploadRide, false);
            showStatus("Uploading via Strava API...", C_TEXT);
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
                        setControlEnabled(btnQuickUploadRide, true);
                        if (out.error != null && !out.error.isEmpty()) {
                            showStatus("Strava rejected: " + out.error, C_RED);
                        } else if (out.activityId > 0L) {
                            lastUploadedActivityId = out.activityId;
                            btnViewStrava.setVisibility(View.VISIBLE);
                            showStatus("Uploaded to Strava (#" + out.activityId + ")."
                                    + (savedPath.isEmpty() ? "" : " Backup saved."), C_GREEN);
                        } else {
                            showStatus("Upload queued (#" + out.uploadId + ")", C_GREEN);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(() -> {
                        setControlEnabled(btnUploadStrava, true);
                        setControlEnabled(btnQuickUploadRide, true);
                        showStatus("Strava API error: " + e.getMessage(), C_RED);
                    });
                }
            });
            return;
        }

        setControlEnabled(btnUploadStrava, false);
        setControlEnabled(btnQuickUploadRide, false);
        showStatus("Staging " + filename + "...", C_TEXT);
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
                    setControlEnabled(btnQuickUploadRide, true);
                    refreshXossBleCard();
                    showStatus("Staged " + staged.getName() + finalIcuNote, C_GREEN);
                    openFreeStravaWebUploader(staged.getName(), summaryStr);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    setControlEnabled(btnUploadStrava, true);
                    setControlEnabled(btnQuickUploadRide, true);
                    showStatus("Stage failed: " + e.getMessage(), C_RED);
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

    // ── Header, XOSS BLE & Intervals Refresh ──────────────────────────────────

    private void refreshStravaHeader() {
        if (tvSyncSubtitle == null) return;
        if (StravaClient.isConnected(this)) {
            String name = StravaClient.getAthleteName(this);
            tvSyncSubtitle.setText("Strava API connected" + (name.isEmpty() ? "" : " · " + name));
            tvSyncSubtitle.setTextColor(C_GREEN);
        } else {
            tvSyncSubtitle.setText("XOSS G+ Gen2 · Watch 4S");
            tvSyncSubtitle.setTextColor(C_TERTIARY);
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
            tvHeroReadySub.setText(latestReady.getName() + " · Tap Choose Files → Save");
            heroReadyBanner.setVisibility(View.VISIBLE);
            if (floatingTabBar != null) floatingTabBar.setShowSyncBadge(true);
        } else {
            heroReadyBanner.setVisibility(View.GONE);
            if (floatingTabBar != null) floatingTabBar.setShowSyncBadge(false);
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
            tvIntervalsStatus.setText("$0 cloud archive & analytics · Zones " + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(C_TERTIARY);
        }
        setControlEnabled(btnUploadIntervals, getActiveFitBytesForExport() != null && IntervalsClient.isConfigured(this));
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
            showStatus("Nearby Devices permission required for XOSS BLE sync.", C_ORANGE);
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
        showStatus("Connecting to " + XossSyncStore.getPairedName(this) + "...", C_TEXT);
        if (!XossBleSyncService.requestSync(this, false)) {
            showStatus("Could not start BLE sync — check Bluetooth.", C_ORANGE);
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
                        showStatus("Paired " + nm + ". Tap Sync to baseline.", C_GREEN);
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

    // ── Intervals.icu & Strava API Dialogs ────────────────────────────────────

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
                    showStatus("Verifying Intervals.icu key...", C_TEXT);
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
                showStatus("Disconnected Intervals.icu.", C_SECONDARY);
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
        showStatus("Uploading to Intervals.icu...", C_TEXT);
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
                showStatus("Disconnected Strava API.", C_SECONDARY);
            });
        }
        dlg.show();
    }

    private void showStatus(String msg, int color) {
        if (tvStatusPill == null || msg == null || msg.isEmpty()) return;
        mainHandler.removeCallbacks(hideStatusRunnable);
        tvStatusPill.setText(msg);
        tvStatusPill.setTextColor(color);
        tvStatusPill.setVisibility(View.VISIBLE);
        tvStatusPill.animate().cancel();
        if (reducedMotion) {
            tvStatusPill.setAlpha(1f);
            tvStatusPill.setTranslationY(0f);
        } else {
            tvStatusPill.setAlpha(0f);
            tvStatusPill.setTranslationY(dp(8));
            tvStatusPill.animate().alpha(1f).translationY(0f)
                    .setDuration(200).setInterpolator(appleEaseOut).start();
        }
        mainHandler.postDelayed(hideStatusRunnable, 3800L);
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
