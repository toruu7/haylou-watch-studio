package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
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
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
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
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Phone-only Android companion app for combining XOSS G+ Gen2 binary .fit rides
 * (pulled directly over BLE or shared from the XOSS app) with Haylou Watch 4S workout
 * heart rate exported by patched Haylou Fun v4.0.8, with a built-in $0 Free Strava Web Uploader.
 */
public final class MainActivity extends Activity {

    private static final int REQ_PICK_FIT = 1001;
    private static final int REQ_IMPORT_HR_BACKUP = 1002;
    private static final int REQ_BLE_PERMS = 1003;
    private static final String APP_PREFS = "xoss_merger_prefs";
    private static final String K_AUTO_UPLOAD = "auto_upload_on_share";
    private boolean pendingAutoUpload = false;
    private int pendingPermAction = 0; // 1=pair xoss, 2=sync xoss, 3=passive scan, 4=start hr bridge, 5=pick watch

    private static final int C_BG = Color.parseColor("#0F1115");
    private static final int C_CARD = Color.parseColor("#171C26");
    private static final int C_BORDER = Color.parseColor("#252D3D");
    private static final int C_TEXT = Color.parseColor("#F1F5F9");
    private static final int C_MUTED = Color.parseColor("#94A3B8");
    private static final int C_ACCENT = Color.parseColor("#FC4C02");
    private static final int C_BTN_SEC = Color.parseColor("#242C3B");
    private static final int C_GREEN = Color.parseColor("#22C55E");
    private static final int C_AMBER = Color.parseColor("#F59E0B");
    private static final int C_RED = Color.parseColor("#EF4444");
    private static final int C_CYAN = Color.parseColor("#38BDF8");

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat fmtDateTime = new SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault());
    private final SimpleDateFormat fmtFileDate = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US);

    private byte[] currentRawFit;
    private String currentFitFilename = "";
    private FitHrInjector.FitSummary currentFitSummary;
    private List<HrAligner.HrSession> hrSessions = new ArrayList<>();
    private int selectedSessionIdx = -1;
    private long manualOffsetSec = 0L;
    private FitHrInjector.MergeResult currentMerge;
    private long lastUploadedActivityId = 0L;

    // UI views
    private TextView tvStravaBadge;
    private Button btnStravaSetup;
    private TextView tvBridgeBpm;
    private TextView tvBridgeStatus;
    private Button btnToggleBridge;
    private Switch swAutoPpg;
    private TextView tvXossDevice;
    private TextView tvXossStatus;
    private Button btnSyncXoss;
    private Button btnUploadLatestReady;
    private Switch swAutoBle;
    private TextView tvFitInfo;
    private TextView tvFitDevice;
    private Spinner spSessions;
    private TextView tvSessionInfo;
    private HrSparklineView sparklineView;
    private TextView tvMetrics;
    private TextView tvRideAnalytics;
    private TextView tvOffsetInfo;
    private EditText etRideTitle;
    private Button btnUploadStrava;
    private Button btnSaveLocal;
    private Button btnUploadIntervals;
    private TextView tvIntervalsStatus;
    private Button btnViewStrava;
    private TextView tvStatus;
    private boolean updatingSpinner = false;

    private final BroadcastReceiver sessionUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (HrExportReceiver.ACTION_SESSIONS_UPDATED.equals(act)) {
                reloadSessions(true);
                refreshXossBleCard();
                showStatus("Received new Watch 4S HR session from Haylou Fun.", C_GREEN);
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
            } else if (WatchHrBridgeService.ACTION_BRIDGE_STATE.equals(act)) {
                refreshBridgeCard();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        XossSyncStore.ensureNotificationChannels(this);
        buildUi();
        reloadSessions(false);
        refreshStravaHeader();
        refreshBridgeCard();
        refreshXossBleCard();
        refreshIntervalsCard();
        if (XossSyncStore.isPaired(this) && XossSyncStore.isAutoBleEnabled(this)
                && XossBleSyncService.hasBlePermissions(this)) {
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
        IntentFilter filter = new IntentFilter();
        filter.addAction(HrExportReceiver.ACTION_SESSIONS_UPDATED);
        filter.addAction(XossBleSyncService.ACTION_SYNC_STATE);
        filter.addAction(WatchHrBridgeService.ACTION_BRIDGE_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(sessionUpdateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(sessionUpdateReceiver, filter);
        }
        reloadSessions(false);
        refreshStravaHeader();
        refreshBridgeCard();
        refreshXossBleCard();
        refreshIntervalsCard();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(sessionUpdateReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundedBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(dp(1), strokeColor);
        }
        return gd;
    }

    private Button makeButton(String label, int bgColor, int textColor) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundedBg(bgColor, 0, 10));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setMinHeight(dp(44));
        return b;
    }

    private LinearLayout makeCard(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedBg(C_CARD, C_BORDER, 14));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(C_TEXT);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(8);
        tvTitle.setLayoutParams(tlp);
        card.addView(tvTitle);
        return card;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        scroll.setFillViewport(true);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(root);

        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                    root.setPadding(dp(16), sys.top + dp(12), dp(16), sys.bottom + dp(24));
                    return insets;
                }
            });
        }

        // Top Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(14);
        header.setLayoutParams(hlp);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvApp = new TextView(this);
        tvApp.setText("XOSS FIT Merger");
        tvApp.setTextColor(C_TEXT);
        tvApp.setTextSize(21f);
        tvApp.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(tvApp);

        tvStravaBadge = new TextView(this);
        tvStravaBadge.setTextColor(C_MUTED);
        tvStravaBadge.setTextSize(12f);
        titleBox.addView(tvStravaBadge);
        header.addView(titleBox);

        btnStravaSetup = makeButton("Free Strava", C_ACCENT, Color.WHITE);
        btnStravaSetup.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFreeStravaWebUploader(null, null);
            }
        });
        header.addView(btnStravaSetup);
        root.addView(header);

        // Card A: Live Heart Rate Bridge (Watch 4S -> S24 BLE 0x180D -> XOSS G+ Gen2 Screen)
        LinearLayout cardBridge = makeCard("Live HR on XOSS Screen (BLE Bridge)");
        LinearLayout bridgeHeader = new LinearLayout(this);
        bridgeHeader.setOrientation(LinearLayout.HORIZONTAL);
        bridgeHeader.setGravity(Gravity.CENTER_VERTICAL);

        tvBridgeBpm = new TextView(this);
        tvBridgeBpm.setText("-- bpm");
        tvBridgeBpm.setTextColor(C_MUTED);
        tvBridgeBpm.setTextSize(26f);
        tvBridgeBpm.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams bpmlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bpmlp.rightMargin = dp(12);
        tvBridgeBpm.setLayoutParams(bpmlp);
        bridgeHeader.addView(tvBridgeBpm);

        tvBridgeStatus = new TextView(this);
        tvBridgeStatus.setText("Broadcast Watch 4S pulse as a standard BLE HR sensor (0x180D) for XOSS G+ Gen2.");
        tvBridgeStatus.setTextColor(C_MUTED);
        tvBridgeStatus.setTextSize(12.5f);
        tvBridgeStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bridgeHeader.addView(tvBridgeStatus);
        cardBridge.addView(bridgeHeader);

        LinearLayout bridgeBtns = new LinearLayout(this);
        bridgeBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bblp.topMargin = dp(10);
        bridgeBtns.setLayoutParams(bblp);

        btnToggleBridge = makeButton("Start Live HR Broadcast", Color.parseColor("#15803D"), Color.WHITE);
        btnToggleBridge.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        btnToggleBridge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggleBridgeClicked();
            }
        });
        bridgeBtns.addView(btnToggleBridge);

        View brSp = new View(this);
        brSp.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        bridgeBtns.addView(brSp);

        Button btnPickWatch = makeButton("Select Watch", C_BTN_SEC, C_TEXT);
        btnPickWatch.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
        btnPickWatch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!ensureBlePermissions(5)) return;
                showWatchPickerDialog();
            }
        });
        bridgeBtns.addView(btnPickWatch);
        cardBridge.addView(bridgeBtns);

        swAutoPpg = new Switch(this);
        swAutoPpg.setText("Auto-wake Watch 4S PPG sensor if no workout is running");
        swAutoPpg.setTextColor(C_TEXT);
        swAutoPpg.setTextSize(12f);
        swAutoPpg.setChecked(WatchHrBridgeService.isAutoTriggerPpgEnabled(this));
        LinearLayout.LayoutParams pplp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pplp.topMargin = dp(8);
        swAutoPpg.setLayoutParams(pplp);
        swAutoPpg.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                WatchHrBridgeService.setAutoTriggerPpgEnabled(MainActivity.this, isChecked);
            }
        });
        cardBridge.addView(swAutoPpg);
        root.addView(cardBridge);

        // Card 0: XOSS G+ Gen2 Direct BLE Sync (Zero-XOSS-App)
        LinearLayout cardBle = makeCard("XOSS G+ Gen2 Direct BLE Sync");
        tvXossDevice = new TextView(this);
        tvXossDevice.setTextColor(C_TEXT);
        tvXossDevice.setTextSize(13.5f);
        cardBle.addView(tvXossDevice);

        tvXossStatus = new TextView(this);
        tvXossStatus.setTextColor(C_MUTED);
        tvXossStatus.setTextSize(12.5f);
        tvXossStatus.setPadding(0, dp(4), 0, dp(8));
        cardBle.addView(tvXossStatus);

        LinearLayout bleBtns = new LinearLayout(this);
        bleBtns.setOrientation(LinearLayout.HORIZONTAL);
        Button btnPairXoss = makeButton("Pair XOSS G+ Gen2", C_BTN_SEC, C_TEXT);
        btnPairXoss.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnPairXoss.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPairXossFlow();
            }
        });
        bleBtns.addView(btnPairXoss);

        View bleSpacer = new View(this);
        bleSpacer.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        bleBtns.addView(bleSpacer);

        btnSyncXoss = makeButton("Sync XOSS Now", Color.parseColor("#1D4ED8"), Color.WHITE);
        btnSyncXoss.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnSyncXoss.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSyncXossFlow();
            }
        });
        bleBtns.addView(btnSyncXoss);
        cardBle.addView(bleBtns);

        swAutoBle = new Switch(this);
        swAutoBle.setText("Auto-sync XOSS over BLE when unit powers on");
        swAutoBle.setTextColor(C_TEXT);
        swAutoBle.setTextSize(12.5f);
        swAutoBle.setChecked(XossSyncStore.isAutoBleEnabled(this));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.topMargin = dp(10);
        swAutoBle.setLayoutParams(sblp);
        swAutoBle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                XossSyncStore.setAutoBleEnabled(MainActivity.this, isChecked);
                if (isChecked) {
                    if (ensureBlePermissions(3)) {
                        XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                    }
                } else {
                    XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                }
            }
        });
        cardBle.addView(swAutoBle);

        btnUploadLatestReady = makeButton("Upload Latest Auto-Merged Ride to Strava (Free)", C_ACCENT, Color.WHITE);
        btnUploadLatestReady.setVisibility(View.GONE);
        LinearLayout.LayoutParams urlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urlp.topMargin = dp(8);
        btnUploadLatestReady.setLayoutParams(urlp);
        btnUploadLatestReady.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File latest = XossSyncStore.getLatestReadyFit(MainActivity.this);
                if (latest != null) {
                    openFreeStravaWebUploader(latest.getName(), "Auto-merged ride ready");
                }
            }
        });
        cardBle.addView(btnUploadLatestReady);

        Button btnSkipOld = makeButton("Skip Old Rides on XOSS (Clear Queue)", C_BTN_SEC, C_MUTED);
        btnSkipOld.setTextSize(12f);
        LinearLayout.LayoutParams sklp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sklp.topMargin = dp(8);
        btnSkipOld.setLayoutParams(sklp);
        btnSkipOld.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cleared = XossSyncStore.clearPendingFits(MainActivity.this);
                File latestReady = XossSyncStore.getLatestReadyFit(MainActivity.this);
                if (latestReady != null) {
                    XossSyncStore.markUploadedReadyFile(MainActivity.this, latestReady.getName());
                }
                XossSyncStore.resetBaselineToNow(MainActivity.this);
                XossSyncStore.setLastStatus(MainActivity.this,
                        "Cleared " + cleared + " old cached ride(s). Next sync will mark all existing XOSS rides as skipped.", false);
                refreshXossBleCard();
                if (XossSyncStore.isPaired(MainActivity.this) && XossBleSyncService.hasBlePermissions(MainActivity.this)) {
                    XossBleSyncService.requestSync(MainActivity.this, false);
                }
            }
        });
        cardBle.addView(btnSkipOld);
        root.addView(cardBle);

        // Card 1: XOSS .fit ride
        LinearLayout cardFit = makeCard("1. XOSS G+ Gen2 Ride (.fit)");
        tvFitInfo = new TextView(this);
        tvFitInfo.setText("No .fit file loaded yet.\nTap 'Sync XOSS Now' above, share from the XOSS app, or pick a .fit file below.");
        tvFitInfo.setTextColor(C_MUTED);
        tvFitInfo.setTextSize(13f);
        cardFit.addView(tvFitInfo);

        tvFitDevice = new TextView(this);
        tvFitDevice.setTextColor(Color.parseColor("#60A5FA"));
        tvFitDevice.setTextSize(12f);
        tvFitDevice.setPadding(0, dp(4), 0, dp(8));
        tvFitDevice.setVisibility(View.GONE);
        cardFit.addView(tvFitDevice);

        Button btnPickFit = makeButton("Pick XOSS .fit File", C_BTN_SEC, C_TEXT);
        LinearLayout.LayoutParams b1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b1lp.topMargin = dp(8);
        btnPickFit.setLayoutParams(b1lp);
        btnPickFit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_PICK_FIT);
            }
        });
        cardFit.addView(btnPickFit);
        root.addView(cardFit);

        // Card 2: Watch 4S Heart Rate session
        LinearLayout cardHr = makeCard("2. Watch 4S Heart Rate");
        spSessions = new Spinner(this);
        spSessions.setBackground(roundedBg(C_BTN_SEC, C_BORDER, 8));
        spSessions.setPadding(dp(8), dp(6), dp(8), dp(6));
        spSessions.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (updatingSpinner) return;
                if (pos >= 0 && pos < hrSessions.size()) {
                    selectedSessionIdx = pos;
                    manualOffsetSec = 0L;
                    recomputeMerge();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        cardHr.addView(spSessions);

        tvSessionInfo = new TextView(this);
        tvSessionInfo.setTextColor(C_MUTED);
        tvSessionInfo.setTextSize(12.5f);
        tvSessionInfo.setPadding(0, dp(8), 0, 0);
        cardHr.addView(tvSessionInfo);

        LinearLayout hrActions = new LinearLayout(this);
        hrActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams halp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        halp.topMargin = dp(8);
        hrActions.setLayoutParams(halp);

        Button btnRefreshHr = makeButton("Refresh List", C_BTN_SEC, C_TEXT);
        btnRefreshHr.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnRefreshHr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadSessions(true);
            }
        });
        hrActions.addView(btnRefreshHr);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        hrActions.addView(spacer);

        Button btnOpenHaylou = makeButton("Open Haylou Fun", C_BTN_SEC, C_TEXT);
        btnOpenHaylou.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnOpenHaylou.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent launch = getPackageManager().getLaunchIntentForPackage("com.yingsheng.hayloufun");
                if (launch != null) {
                    startActivity(launch);
                } else {
                    Toast.makeText(MainActivity.this, "Haylou Fun is not installed", Toast.LENGTH_SHORT).show();
                }
            }
        });
        hrActions.addView(btnOpenHaylou);
        cardHr.addView(hrActions);

        Button btnRestoreBackup = makeButton("Restore HR Backup (.json from Downloads)", C_BTN_SEC, C_MUTED);
        btnRestoreBackup.setTextSize(12.5f);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.topMargin = dp(8);
        btnRestoreBackup.setLayoutParams(rblp);
        btnRestoreBackup.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_IMPORT_HR_BACKUP);
            }
        });
        cardHr.addView(btnRestoreBackup);
        root.addView(cardHr);

        // Card 3: Pre-upload alignment preview, Dual Elevation+HR chart, HR Zones & TRIMP
        LinearLayout cardPreview = makeCard("3. Ride Preview, Elevation & HR Zones");
        sparklineView = new HrSparklineView(this);
        sparklineView.setBackground(roundedBg(Color.parseColor("#11151E"), C_BORDER, 10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(178));
        slp.bottomMargin = dp(8);
        sparklineView.setLayoutParams(slp);
        cardPreview.addView(sparklineView);

        tvMetrics = new TextView(this);
        tvMetrics.setText("Load a XOSS .fit ride and Watch 4S HR session to preview alignment.");
        tvMetrics.setTextColor(C_MUTED);
        tvMetrics.setTextSize(13f);
        cardPreview.addView(tvMetrics);

        tvRideAnalytics = new TextView(this);
        tvRideAnalytics.setTextColor(C_CYAN);
        tvRideAnalytics.setTextSize(12.2f);
        tvRideAnalytics.setPadding(0, dp(4), 0, 0);
        tvRideAnalytics.setVisibility(View.GONE);
        cardPreview.addView(tvRideAnalytics);

        tvOffsetInfo = new TextView(this);
        tvOffsetInfo.setTextColor(C_MUTED);
        tvOffsetInfo.setTextSize(12f);
        tvOffsetInfo.setPadding(0, dp(4), 0, dp(8));
        cardPreview.addView(tvOffsetInfo);

        LinearLayout offsetRow = new LinearLayout(this);
        offsetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] labels = {"-10s", "-1s", "Auto", "+1s", "+10s"};
        final long[] deltas = {-10L, -1L, 0L, 1L, 10L};
        for (int i = 0; i < labels.length; i++) {
            final long delta = deltas[i];
            Button ob = makeButton(labels[i], C_BTN_SEC, C_TEXT);
            ob.setTextSize(12f);
            ob.setPadding(dp(4), dp(6), dp(4), dp(6));
            ob.setMinHeight(dp(36));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) olp.leftMargin = dp(6);
            ob.setLayoutParams(olp);
            ob.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (delta == 0L) manualOffsetSec = 0L;
                    else manualOffsetSec += delta;
                    recomputeMerge();
                }
            });
            offsetRow.addView(ob);
        }
        cardPreview.addView(offsetRow);
        root.addView(cardPreview);

        // Card 4: Export & Strava upload
        LinearLayout cardExport = makeCard("4. Export & Upload");

        Switch swAutoUpload = new Switch(this);
        swAutoUpload.setText("Auto-open Free Strava Uploader on Share (if HR >= 70%)");
        swAutoUpload.setTextColor(C_TEXT);
        swAutoUpload.setTextSize(13f);
        swAutoUpload.setChecked(isAutoUploadEnabled());
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.bottomMargin = dp(10);
        swAutoUpload.setLayoutParams(swlp);
        swAutoUpload.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(K_AUTO_UPLOAD, isChecked).apply();
            }
        });
        cardExport.addView(swAutoUpload);

        etRideTitle = new EditText(this);
        etRideTitle.setHint("Optional ride title (for optional Strava API)");
        etRideTitle.setHintTextColor(C_MUTED);
        etRideTitle.setTextColor(C_TEXT);
        etRideTitle.setTextSize(14f);
        etRideTitle.setSingleLine(true);
        etRideTitle.setBackground(roundedBg(Color.parseColor("#11151E"), C_BORDER, 8));
        etRideTitle.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etlp.bottomMargin = dp(10);
        etRideTitle.setLayoutParams(etlp);
        cardExport.addView(etRideTitle);

        btnUploadStrava = makeButton("Upload to Strava (Free — No Subscription)", C_ACCENT, Color.WHITE);
        btnUploadStrava.setEnabled(false);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.bottomMargin = dp(8);
        btnUploadStrava.setLayoutParams(ulp);
        btnUploadStrava.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onUploadStravaClicked();
            }
        });
        cardExport.addView(btnUploadStrava);

        btnSaveLocal = makeButton("Save Merged .fit to Downloads Only", C_BTN_SEC, C_TEXT);
        btnSaveLocal.setEnabled(false);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.bottomMargin = dp(10);
        btnSaveLocal.setLayoutParams(svlp);
        btnSaveLocal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSaveLocalClicked();
            }
        });
        cardExport.addView(btnSaveLocal);

        // Intervals.icu Free Auto-Sync & Cloud Analytics Section
        tvIntervalsStatus = new TextView(this);
        tvIntervalsStatus.setTextColor(C_MUTED);
        tvIntervalsStatus.setTextSize(12f);
        tvIntervalsStatus.setPadding(0, dp(2), 0, dp(6));
        cardExport.addView(tvIntervalsStatus);

        LinearLayout icuRow = new LinearLayout(this);
        icuRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iclp.bottomMargin = dp(8);
        icuRow.setLayoutParams(iclp);

        Button btnIntervalsSetup = makeButton("Intervals.icu Setup ($0)", C_BTN_SEC, C_TEXT);
        btnIntervalsSetup.setTextSize(12.5f);
        btnIntervalsSetup.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnIntervalsSetup.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showIntervalsSetupDialog();
            }
        });
        icuRow.addView(btnIntervalsSetup);

        View icSp = new View(this);
        icSp.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        icuRow.addView(icSp);

        btnUploadIntervals = makeButton("Upload to Intervals.icu", Color.parseColor("#0F766E"), Color.WHITE);
        btnUploadIntervals.setTextSize(12.5f);
        btnUploadIntervals.setEnabled(false);
        btnUploadIntervals.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnUploadIntervals.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onUploadIntervalsClicked();
            }
        });
        icuRow.addView(btnUploadIntervals);
        cardExport.addView(icuRow);

        LinearLayout extraRow = new LinearLayout(this);
        extraRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnWebUpload = makeButton("Open Strava in Chrome", C_BTN_SEC, C_MUTED);
        btnWebUpload.setTextSize(12f);
        btnWebUpload.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnWebUpload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/upload/select")));
            }
        });
        extraRow.addView(btnWebUpload);

        View exSp = new View(this);
        exSp.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        extraRow.addView(exSp);

        Button btnApiOpt = makeButton("Strava API (Paid Sub)", C_BTN_SEC, C_MUTED);
        btnApiOpt.setTextSize(12f);
        btnApiOpt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnApiOpt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStravaSetupDialog();
            }
        });
        extraRow.addView(btnApiOpt);
        cardExport.addView(extraRow);

        btnViewStrava = makeButton("Open Uploaded Ride on Strava", Color.parseColor("#14532D"), C_TEXT);
        btnViewStrava.setVisibility(View.GONE);
        LinearLayout.LayoutParams vslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vslp.topMargin = dp(8);
        btnViewStrava.setLayoutParams(vslp);
        btnViewStrava.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (lastUploadedActivityId > 0L) {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://www.strava.com/activities/" + lastUploadedActivityId)));
                }
            }
        });
        cardExport.addView(btnViewStrava);

        tvStatus = new TextView(this);
        tvStatus.setTextColor(C_MUTED);
        tvStatus.setTextSize(12.5f);
        tvStatus.setPadding(0, dp(10), 0, 0);
        cardExport.addView(tvStatus);
        root.addView(cardExport);

        setContentView(scroll);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri data = intent.getData();

        // 1) Strava OAuth2 callback: xossfitmerger://localhost?code=...
        if (Intent.ACTION_VIEW.equals(action) && data != null && "xossfitmerger".equals(data.getScheme())) {
            String err = data.getQueryParameter("error");
            final String code = data.getQueryParameter("code");
            if (err != null && !err.isEmpty()) {
                showStatus("Strava authorization cancelled: " + err, C_AMBER);
                return;
            }
            if (code != null && !code.isEmpty()) {
                showStatus("Finishing Strava sign-in...", C_TEXT);
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final String name = StravaClient.exchangeCode(MainActivity.this, code);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    refreshStravaHeader();
                                    showStatus("Connected to Strava" + (name.isEmpty() ? "." : " as " + name + "."), C_GREEN);
                                }
                            });
                        } catch (final Exception e) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    showStatus("Strava sign-in failed: " + e.getMessage(), C_RED);
                                }
                            });
                        }
                    }
                });
            }
            return;
        }

        // 2) Share Sheet from XOSS app (ACTION_SEND)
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

        // 3) Open .fit directly (ACTION_VIEW content://)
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
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] raw = readAllBytes(uri);
                    String txt = new String(raw, StandardCharsets.UTF_8);
                    final HrAligner.HrSession s = HrAligner.HrSession.fromJson(txt);
                    if (s == null) {
                        throw new IllegalArgumentException("Not a valid Watch 4S HR backup JSON.");
                    }
                    HrSessionStore.saveImported(MainActivity.this, s);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            reloadSessions(true);
                            showStatus("Restored HR backup (" + s.heartrate.length + " samples).", C_GREEN);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("HR backup restore failed: " + e.getMessage(), C_RED);
                        }
                    });
                }
            }
        });
    }

    private void loadFitFromUri(final Uri uri) {
        showStatus("Reading .fit file...", C_TEXT);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final String name = queryDisplayName(uri);
                    final byte[] bytes = readAllBytes(uri);
                    final FitHrInjector.FitSummary summary = FitHrInjector.inspect(
                            bytes, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            currentRawFit = bytes;
                            currentFitFilename = name;
                            currentFitSummary = summary;
                            manualOffsetSec = 0L;
                            lastUploadedActivityId = 0L;
                            btnViewStrava.setVisibility(View.GONE);
                            updateFitCard();
                            autoSelectMatchingSession();
                            recomputeMerge();
                            showStatus("Loaded " + name + " (" + summary.recordCount + " records).", C_GREEN);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Could not parse .fit file: " + e.getMessage(), C_RED);
                        }
                    });
                }
            }
        });
    }

    private void updateFitCard() {
        if (currentFitSummary == null) return;
        FitHrInjector.FitSummary s = currentFitSummary;
        String startStr = s.firstTimestampUnixSec > 0
                ? fmtDateTime.format(new Date(s.firstTimestampUnixSec * 1000L))
                : "Unknown time";
        double km = s.sessionDistanceM / 1000.0;
        String movStr = formatDurationSec(s.effectiveMovingSec());
        String elStr = formatDurationSec(s.effectiveElapsedSec());
        String altNote = s.altitudeRecordCount > 0
                ? String.format(Locale.US, "Elevation OK (+%dm, %.0f–%.0fm)",
                        s.effectiveAscentM(), s.minElevationM, s.maxElevationM)
                : "No altitude stream";
        String crcNote = (s.headerCrcValid && s.fileCrcValid) ? "CRC OK" : "CRC warning";

        tvFitInfo.setText(String.format(Locale.US,
                "%s\n%s  •  %.2f km  •  Mov %s / El %s  •  %d recs\n%s  •  Existing HR: %d  •  %s",
                currentFitFilename, startStr, km, movStr, elStr, s.recordCount, altNote, s.existingHrCount, crcNote));
        tvFitInfo.setTextColor(C_TEXT);

        tvFitDevice.setText("FIT file_id: " + s.describeDevice());
        tvFitDevice.setVisibility(View.VISIBLE);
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

    private void reloadSessions(boolean autoMatch) {
        hrSessions = HrSessionStore.loadAll(this);
        List<String> labels = new ArrayList<>();
        if (hrSessions.isEmpty()) {
            labels.add("No Watch 4S HR sessions received yet");
            selectedSessionIdx = -1;
            tvSessionInfo.setText("Sync Watch 4S in Haylou Fun (use Spinning for XOSS rides — keeps watch-only Cycling/Runs/Walks syncing to Strava).");
        } else {
            for (HrAligner.HrSession s : hrSessions) {
                String dt = fmtDateTime.format(new Date(s.startTimeMs));
                labels.add(String.format(Locale.US, "%s — %s (%d pts, avg %d bpm)",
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
                    ((TextView) v).setTextColor(C_TEXT);
                    ((TextView) v).setTextSize(13.5f);
                }
                return v;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                v.setBackgroundColor(C_CARD);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(C_TEXT);
                    ((TextView) v).setTextSize(13.5f);
                    ((TextView) v).setPadding(dp(12), dp(12), dp(12), dp(12));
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
                "%s (type=%d)  •  %d samples (valid %d)  •  dt=%.2fs (raw interval=%ds)  •  %d–%d bpm",
                s.sportTypeName(), s.sportType, s.heartrate.length, s.validSampleCount(),
                s.effectiveIntervalSec(), s.hearrateInterval, s.minValidBpm(), s.maxValidBpm()));
    }

    private void recomputeMerge() {
        if (currentRawFit == null || currentFitSummary == null) {
            currentMerge = null;
            sparklineView.setRideData(new int[0], new float[0], Float.NaN, Float.NaN, null);
            tvRideAnalytics.setVisibility(View.GONE);
            btnSaveLocal.setEnabled(false);
            btnUploadStrava.setEnabled(false);
            btnUploadIntervals.setEnabled(false);
            return;
        }
        if (selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
            currentMerge = null;
            FitHrInjector.FitSummary s = currentFitSummary;
            sparklineView.setRideData(
                    s.nativeHrSparklineBpm, s.elevationSparklineM, s.minElevationM, s.maxElevationM, s.nativeAnalytics);
            if (s.existingHrCount > 0) {
                double pct = s.recordCount > 0 ? (s.existingHrCount * 100.0 / s.recordCount) : 0.0;
                tvMetrics.setText(String.format(Locale.US,
                        "Native Live HR: %.1f%% (%d/%d pts)  •  Avg %d  •  Max %d  •  Min %d bpm",
                        pct, s.existingHrCount, s.recordCount, s.nativeAvgBpm, s.nativeMaxBpm, s.nativeMinBpm));
                tvMetrics.setTextColor(C_GREEN);
            } else {
                tvMetrics.setText("XOSS elevation loaded — sync Watch 4S in Haylou Fun to merge HR (or use Live HR Bridge next ride).");
                tvMetrics.setTextColor(C_MUTED);
            }
            updateRideAnalyticsText(s, s.nativeAnalytics);
            tvOffsetInfo.setText("Elevation & speed ready · Waiting for Watch 4S HR session");
            boolean canActRaw = s.existingHrCount > 0;
            btnSaveLocal.setEnabled(canActRaw);
            btnUploadStrava.setEnabled(canActRaw);
            btnUploadIntervals.setEnabled(canActRaw && IntervalsClient.isConfigured(this));
            return;
        }
        final byte[] fitSnapshot = currentRawFit;
        final HrAligner.HrSession sess = hrSessions.get(selectedSessionIdx);
        final long offsetSnapshot = manualOffsetSec;
        final int maxHr = IntervalsClient.getMaxHr(this);
        final int restHr = IntervalsClient.getRestingHr(this);
        updateSelectedSessionDetails();

        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final FitHrInjector.MergeResult mr = FitHrInjector.injectHeartRate(
                            fitSnapshot, sess, offsetSnapshot, maxHr, restHr);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            currentMerge = mr;
                            FitHrInjector.FitSummary s = mr.originalSummary;
                            sparklineView.setRideData(
                                    mr.sparklineBpm, s.elevationSparklineM, s.minElevationM, s.maxElevationM, mr.analytics);
                            double cov = mr.coveragePct();
                            int covColor = cov >= 85.0 ? C_GREEN : (cov >= 50.0 ? C_AMBER : C_RED);
                            tvMetrics.setText(String.format(Locale.US,
                                    "HR Coverage: %.1f%% (%d/%d pts)  •  Avg %d  •  Max %d  •  Min %d bpm",
                                    cov, mr.matchedRecords, mr.totalRecords, mr.avgBpm, mr.maxBpm, mr.minBpm));
                            tvMetrics.setTextColor(covColor);
                            updateRideAnalyticsText(s, mr.analytics);

                            long tzH = mr.alignment.autoTzShiftSec / 3600L;
                            String warn = cov < 80.0 ? "  •  Warning: low overlap — check session or offset" : "";
                            tvOffsetInfo.setText(String.format(Locale.US,
                                    "Auto TZ shift: %+dh  •  Manual offset: %+ds  •  Cadence: %.2fs%s",
                                    tzH, mr.alignment.manualOffsetSec, mr.alignment.intervalSec, warn));

                            boolean ready = mr.mergedFit != null && mr.mergedFit.length > 16;
                            btnSaveLocal.setEnabled(ready);
                            btnUploadStrava.setEnabled(ready);
                            btnUploadIntervals.setEnabled(ready && IntervalsClient.isConfigured(MainActivity.this));

                            if (pendingAutoUpload) {
                                pendingAutoUpload = false;
                                if (ready && cov >= 70.0) {
                                    onUploadStravaClicked();
                                } else {
                                    showStatus("Auto-upload paused (HR coverage " + String.format(Locale.US, "%.0f%%", cov)
                                            + "). Sync Watch 4S in Haylou Fun or adjust offset, then tap Upload.", C_AMBER);
                                }
                            }
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            currentMerge = null;
                            showStatus("Merge failed: " + e.getMessage(), C_RED);
                        }
                    });
                }
            }
        });
    }

    private void updateRideAnalyticsText(FitHrInjector.FitSummary s, FitHrInjector.RideAnalytics a) {
        if (s == null) {
            tvRideAnalytics.setVisibility(View.GONE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Moving ").append(formatDurationSec(s.effectiveMovingSec()))
                .append(" / Elapsed ").append(formatDurationSec(s.effectiveElapsedSec()));
        if (s.avgSpeedKmh > 0.5) {
            sb.append(String.format(Locale.US, "  •  %.1f km/h avg", s.avgSpeedKmh));
            if (s.maxSpeedKmh > s.avgSpeedKmh) {
                sb.append(String.format(Locale.US, " (max %.1f)", s.maxSpeedKmh));
            }
        }
        if (s.altitudeRecordCount > 0) {
            sb.append(String.format(Locale.US, "  •  +%dm elev", s.effectiveAscentM()));
        }
        if (a != null && a.totalHrSec > 0) {
            sb.append(String.format(Locale.US, "\nLoad: TRIMP %.0f (%s)  •  MaxHR %d / Rest %d",
                    a.trimp, a.loadLabel(), a.maxHrUsed, a.restingHrUsed));
        }
        tvRideAnalytics.setText(sb.toString());
        tvRideAnalytics.setVisibility(View.VISIBLE);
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

    private void onSaveLocalClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        final String filename = buildOutputFilename();
        showStatus("Saving " + filename + "...", C_TEXT);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final String path = saveFitToDownloads(fitBytes, filename);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Saved " + path + " (" + fitBytes.length + " bytes, CRC verified).", C_GREEN);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Save failed: " + e.getMessage(), C_RED);
                        }
                    });
                }
            }
        });
    }

    private void onUploadStravaClicked() {
        final byte[] fitBytes = getActiveFitBytesForExport();
        if (fitBytes == null) return;
        final FitHrInjector.MergeResult mr = currentMerge;
        final String filename = buildOutputFilename();

        // If user has optional paid Strava API connected, upload directly via OAuth API
        if (StravaClient.isConnected(this)) {
            final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString() : "";
            btnUploadStrava.setEnabled(false);
            showStatus("Saving local backup and uploading via Strava API...", C_TEXT);
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    String localPath = "";
                    try {
                        localPath = saveFitToDownloads(fitBytes, filename);
                    } catch (Exception ignored) {}
                    final String savedPath = localPath;
                    try {
                        final StravaClient.UploadOutcome out = StravaClient.uploadFit(
                                MainActivity.this, fitBytes, filename, title);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                btnUploadStrava.setEnabled(true);
                                if (out.error != null && !out.error.isEmpty()) {
                                    showStatus("Strava API rejected upload: " + out.error
                                            + (savedPath.isEmpty() ? "" : "\nLocal copy saved: " + savedPath), C_RED);
                                } else if (out.activityId > 0L) {
                                    lastUploadedActivityId = out.activityId;
                                    btnViewStrava.setVisibility(View.VISIBLE);
                                    showStatus("Uploaded to Strava (activity #" + out.activityId + ")."
                                            + (savedPath.isEmpty() ? "" : "\nLocal backup: " + savedPath), C_GREEN);
                                } else {
                                    showStatus("Upload queued on Strava (id #" + out.uploadId + "): " + out.status
                                            + (savedPath.isEmpty() ? "" : "\nLocal backup: " + savedPath), C_GREEN);
                                }
                            }
                        });
                    } catch (final Exception e) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                btnUploadStrava.setEnabled(true);
                                showStatus("Strava API error: " + e.getMessage()
                                        + (savedPath.isEmpty() ? "" : "\nFallback copy saved at " + savedPath), C_RED);
                            }
                        });
                    }
                }
            });
            return;
        }

        // Default ($0 Free — No Strava Subscription!): stage merged .fit (Downloads + ready_to_upload)
        // and open built-in Free Strava Web Uploader with zero file-picking!
        btnUploadStrava.setEnabled(false);
        showStatus("Staging " + filename + " for Free Strava Uploader...", C_TEXT);
        final String summaryStr = mr != null
                ? String.format(Locale.US, "Avg %d bpm · Max %d bpm · %.0f%% HR", mr.avgBpm, mr.maxBpm, mr.coveragePct())
                : String.format(Locale.US, "Native Live HR · Avg %d bpm · Max %d bpm",
                        currentFitSummary.nativeAvgBpm, currentFitSummary.nativeMaxBpm);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File staged = XossSyncStore.stageMergedFit(MainActivity.this, filename, fitBytes);
                    // Also auto-archive to Intervals.icu in background if configured & auto-upload is ON
                    String icuNote = "";
                    if (IntervalsClient.isConfigured(MainActivity.this) && IntervalsClient.isAutoUploadEnabled(MainActivity.this)) {
                        try {
                            String title = etRideTitle.getText() != null ? etRideTitle.getText().toString() : "";
                            IntervalsClient.UploadResult icu = IntervalsClient.uploadFit(MainActivity.this, fitBytes, filename, title);
                            if (icu.ok) icuNote = " · Intervals.icu synced";
                        } catch (Exception ignored) {}
                    }
                    final String finalIcuNote = icuNote;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btnUploadStrava.setEnabled(true);
                            refreshXossBleCard();
                            showStatus("Saved Downloads/XOSS_Merged/" + staged.getName() + finalIcuNote
                                    + " — opening Free Strava Uploader.", C_GREEN);
                            openFreeStravaWebUploader(staged.getName(), summaryStr);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btnUploadStrava.setEnabled(true);
                            showStatus("Could not stage merged .fit: " + e.getMessage(), C_RED);
                        }
                    });
                }
            }
        });
    }

    private void openFreeStravaWebUploader(String stagedName, String summary) {
        Intent i = new Intent(this, StravaWebUploadActivity.class);
        if (stagedName != null) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_FILE_NAME, stagedName);
        if (summary != null) i.putExtra(StravaWebUploadActivity.EXTRA_FIT_SUMMARY, summary);
        startActivity(i);
    }

    private void refreshXossBleCard() {
        if (tvXossDevice == null) return;
        if (XossSyncStore.isPaired(this)) {
            tvXossDevice.setText("Paired: " + XossSyncStore.getPairedName(this)
                    + " (" + XossSyncStore.getPairedMac(this) + ")");
            tvXossDevice.setTextColor(C_GREEN);
            btnSyncXoss.setEnabled(true);
        } else {
            tvXossDevice.setText("No XOSS bike computer paired yet (turn XOSS on & tap Pair)");
            tvXossDevice.setTextColor(C_MUTED);
            btnSyncXoss.setEnabled(false);
        }
        long lastMs = XossSyncStore.getLastSyncMs(this);
        String when = lastMs > 0L ? (" [" + fmtDateTime.format(new Date(lastMs)) + "]") : "";
        int pendingCount = XossSyncStore.listPendingFits(this).size();
        String pend = pendingCount > 0 ? (" · " + pendingCount + " ride(s) awaiting Watch 4S HR") : "";
        tvXossStatus.setText("Status: " + XossSyncStore.getLastStatus(this) + when + pend);

        File latestReady = XossSyncStore.getLatestReadyFit(this);
        if (latestReady != null) {
            btnUploadLatestReady.setText("Upload Ready Ride: " + latestReady.getName() + " (Free Web)");
            btnUploadLatestReady.setVisibility(View.VISIBLE);
        } else {
            btnUploadLatestReady.setVisibility(View.GONE);
        }
    }

    private boolean ensureBlePermissions(int actionIfNeeded) {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission("android.permission.BLUETOOTH_SCAN") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.BLUETOOTH_SCAN");
            }
            if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.BLUETOOTH_CONNECT");
            }
            if (checkSelfPermission("android.permission.BLUETOOTH_ADVERTISE") != PackageManager.PERMISSION_GRANTED) {
                needed.add("android.permission.BLUETOOTH_ADVERTISE");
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
        if (act == 4) {
            if (!WatchHrBridgeService.hasBridgePermissions(this)) {
                showStatus("Nearby Devices (Connect & Advertise) permission is required for Live HR Broadcast.", C_AMBER);
                return;
            }
            onToggleBridgeClicked();
            return;
        }
        if (act == 5) {
            showWatchPickerDialog();
            return;
        }
        if (!XossBleSyncService.hasBlePermissions(this)) {
            showStatus("Bluetooth (Nearby Devices) permission is required for direct XOSS BLE sync.", C_AMBER);
            return;
        }
        if (act == 1) showXossPairScannerDialog();
        else if (act == 2) startSyncXossFlow();
        else if (act == 3) XossBleSyncService.updatePassiveScanRegistration(this);
    }

    // ── Live HR Bridge (Watch 4S -> S24 0x180D -> XOSS G+ Gen2) ────────────────

    private void refreshBridgeCard() {
        if (tvBridgeBpm == null) return;
        boolean running = WatchHrBridgeService.isRunning();
        int bpm = WatchHrBridgeService.getLastBpm();
        if (running) {
            tvBridgeBpm.setText(bpm > 0 ? (bpm + " bpm") : "-- bpm");
            tvBridgeBpm.setTextColor(bpm > 0 ? C_GREEN : C_AMBER);
            tvBridgeStatus.setText(WatchHrBridgeService.getStatusText());
            tvBridgeStatus.setTextColor(C_TEXT);
            btnToggleBridge.setText("Stop Live HR Broadcast");
            btnToggleBridge.setBackground(roundedBg(C_RED, 0, 10));
        } else {
            tvBridgeBpm.setText("-- bpm");
            tvBridgeBpm.setTextColor(C_MUTED);
            String wMac = WatchHrBridgeService.getWatchMac(this);
            String watchLabel = wMac.isEmpty()
                    ? "Auto-detects Watch 4S"
                    : (WatchHrBridgeService.getWatchName(this) + " (" + wMac + ")");
            tvBridgeStatus.setText("Off · " + watchLabel + "\nPair phone in XOSS -> Sensors -> HR to see live BPM while riding.");
            tvBridgeStatus.setTextColor(C_MUTED);
            btnToggleBridge.setText("Start Live HR Broadcast");
            btnToggleBridge.setBackground(roundedBg(Color.parseColor("#15803D"), 0, 10));
        }
    }

    private void onToggleBridgeClicked() {
        if (WatchHrBridgeService.isRunning()) {
            WatchHrBridgeService.stopBridge(this);
            showStatus("Stopped Live HR Bridge.", C_MUTED);
            mainHandler.postDelayed(this::refreshBridgeCard, 250L);
            return;
        }
        if (!ensureBlePermissions(4)) return;
        BluetoothDevice watch = WatchHrBridgeService.findDefaultWatchDevice(this);
        if (watch == null) {
            showWatchPickerDialog();
            return;
        }
        boolean ok = WatchHrBridgeService.startBridge(this);
        if (ok) {
            showStatus("Live HR Bridge started — on XOSS G+ Gen2, scan Sensors -> Heart Rate to pair this phone.", C_GREEN);
        } else {
            showStatus("Could not start Live HR Bridge — verify Bluetooth is ON.", C_AMBER);
        }
        mainHandler.postDelayed(this::refreshBridgeCard, 300L);
    }

    private void showWatchPickerDialog() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Turn on Bluetooth first.", Toast.LENGTH_SHORT).show();
            return;
        }
        final LinkedHashMap<String, String> devices = new LinkedHashMap<>();
        try {
            for (BluetoothDevice d : bm.getConnectedDevices(BluetoothProfile.GATT)) {
                if (d != null && d.getAddress() != null) {
                    String n = d.getName();
                    devices.put(d.getAddress(), (n == null || n.trim().isEmpty()) ? d.getAddress() : n.trim());
                }
            }
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && d.getAddress() != null && !devices.containsKey(d.getAddress())) {
                        String n = d.getName();
                        devices.put(d.getAddress(), (n == null || n.trim().isEmpty()) ? d.getAddress() : n.trim());
                    }
                }
            }
        } catch (SecurityException se) {
            Toast.makeText(this, "Bluetooth connect permission required.", Toast.LENGTH_SHORT).show();
            return;
        }

        if (devices.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth watches found.", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> macs = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        // Put Watch 4S / Haylou devices first
        for (Map.Entry<String, String> e : devices.entrySet()) {
            if (BleHrProtocol.looksLikeWatch4S(e.getValue())) {
                macs.add(e.getKey());
                labels.add("★ " + e.getValue() + " (" + e.getKey() + ") [Watch 4S]");
            }
        }
        for (Map.Entry<String, String> e : devices.entrySet()) {
            if (!BleHrProtocol.looksLikeWatch4S(e.getValue())) {
                macs.add(e.getKey());
                labels.add(e.getValue() + " (" + e.getKey() + ")");
            }
        }

        new AlertDialog.Builder(this)
                .setTitle("Select Heart Rate Source Watch")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which >= 0 && which < macs.size()) {
                        String mac = macs.get(which);
                        String nm = devices.get(mac);
                        WatchHrBridgeService.saveWatchDevice(MainActivity.this, mac, nm);
                        refreshBridgeCard();
                        showStatus("Selected watch: " + nm + " (" + mac + ").", C_GREEN);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ── Intervals.icu Free Auto-Sync & HR Zone Settings ────────────────────────

    private void refreshIntervalsCard() {
        if (tvIntervalsStatus == null) return;
        int maxHr = IntervalsClient.getMaxHr(this);
        int restHr = IntervalsClient.getRestingHr(this);
        if (IntervalsClient.isConfigured(this)) {
            String nm = IntervalsClient.getAthleteName(this);
            String autoStr = IntervalsClient.isAutoUploadEnabled(this) ? "Auto-sync ON" : "Manual only";
            tvIntervalsStatus.setText("Intervals.icu: Connected"
                    + (nm.isEmpty() ? "" : " (" + nm + ")") + " · " + autoStr
                    + " · Zones " + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(C_GREEN);
        } else {
            tvIntervalsStatus.setText("Intervals.icu ($0 Free Cloud Backup & Analytics): Not configured · Zones "
                    + maxHr + "/" + restHr + " bpm");
            tvIntervalsStatus.setTextColor(C_MUTED);
        }
        if (btnUploadIntervals != null) {
            btnUploadIntervals.setEnabled(getActiveFitBytesForExport() != null && IntervalsClient.isConfigured(this));
        }
    }

    private void showIntervalsSetupDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView help = new TextView(this);
        help.setText("Intervals.icu gives $0 free automatic background uploads, CTL/ATL/TSB Fitness charts, HR Zones, and permanent .fit archiving:\n\n"
                + "1. Sign in free at intervals.icu\n"
                + "2. Open Settings -> Developer Settings -> API Key\n"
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
        swAuto.setText("Auto-upload every merged ride in background (0 taps)");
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
                .setTitle("Intervals.icu & HR Zones Setup")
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
                        showStatus("Saved HR Zone thresholds (Max " + IntervalsClient.getMaxHr(MainActivity.this)
                                + " / Rest " + IntervalsClient.getRestingHr(MainActivity.this) + " bpm).", C_GREEN);
                        return;
                    }
                    showStatus("Verifying Intervals.icu API key...", C_TEXT);
                    executor.execute(() -> {
                        try {
                            final IntervalsProtocol.AthleteProfile prof = IntervalsClient.verifyAndSaveKey(MainActivity.this, key);
                            runOnUiThread(() -> {
                                refreshIntervalsCard();
                                recomputeMerge();
                                String who = prof.name.isEmpty() ? prof.id : prof.name;
                                showStatus("Intervals.icu connected" + (who.isEmpty() ? "!" : " as " + who + "!")
                                        + " Auto-upload is " + (IntervalsClient.isAutoUploadEnabled(MainActivity.this) ? "ON." : "OFF."),
                                        C_GREEN);
                            });
                        } catch (final Exception e) {
                            runOnUiThread(() -> showStatus("Intervals.icu verification failed: " + e.getMessage(), C_RED));
                        }
                    });
                })
                .setNegativeButton("Cancel", null);

        if (IntervalsClient.isConfigured(this)) {
            dlg.setNeutralButton("Disconnect", (d, w) -> {
                IntervalsClient.disconnect(MainActivity.this);
                refreshIntervalsCard();
                showStatus("Disconnected Intervals.icu.", C_MUTED);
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
        btnUploadIntervals.setEnabled(false);
        showStatus("Uploading " + filename + " to Intervals.icu...", C_TEXT);
        executor.execute(() -> {
            try {
                final IntervalsClient.UploadResult res = IntervalsClient.uploadFit(
                        MainActivity.this, fitBytes, filename, title);
                runOnUiThread(() -> {
                    btnUploadIntervals.setEnabled(true);
                    showStatus(res.message, res.ok ? C_GREEN : C_AMBER);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> {
                    btnUploadIntervals.setEnabled(true);
                    showStatus("Intervals.icu upload failed: " + e.getMessage(), C_RED);
                });
            }
        });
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
        showStatus("Starting direct BLE sync with " + XossSyncStore.getPairedName(this) + "...", C_TEXT);
        boolean ok = XossBleSyncService.requestSync(this, false);
        if (!ok) {
            showStatus("Could not start BLE sync service — verify Bluetooth is ON.", C_AMBER);
        }
    }

    private void showXossPairScannerDialog() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Turn on Bluetooth first, then power on your XOSS G+ Gen2.", Toast.LENGTH_LONG).show();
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

        displayList.add("Scanning for XOSS G+ Gen2 (turn unit ON)...");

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
                if (!looksXoss && (name == null || name.trim().isEmpty())) {
                    return; // Skip anonymous background BLE beacons
                }
                String labelName = (name == null || name.trim().isEmpty()) ? "XOSS Device" : name.trim();
                boolean changed = !foundNames.containsKey(mac) || (!Boolean.TRUE.equals(foundIsXoss.get(mac)) && looksXoss);
                foundNames.put(mac, labelName);
                foundIsXoss.put(mac, looksXoss);
                if (!changed) return;

                mainHandler.post(() -> {
                    macOrder.clear();
                    displayList.clear();
                    // Show matching XOSS units first
                    for (Map.Entry<String, String> e : foundNames.entrySet()) {
                        if (Boolean.TRUE.equals(foundIsXoss.get(e.getKey()))) {
                            macOrder.add(e.getKey());
                            displayList.add("★ " + e.getValue() + "  (" + e.getKey() + ")  [XOSS]");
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
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, cb);
            mainHandler.postDelayed(stopScan, 12_000L);
        } catch (SecurityException se) {
            Toast.makeText(this, "Bluetooth scan permission denied.", Toast.LENGTH_SHORT).show();
            return;
        }

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle("Select Your XOSS G+ Gen2")
                .setAdapter(listAdapter, (d, which) -> {
                    stopScan.run();
                    if (which >= 0 && which < macOrder.size()) {
                        String mac = macOrder.get(which);
                        String nm = foundNames.get(mac);
                        XossSyncStore.savePairedDevice(MainActivity.this, mac, nm);
                        XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                        refreshXossBleCard();
                        showStatus("Paired " + nm + " (" + mac + ")! Tap 'Sync XOSS Now' to test.", C_GREEN);
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> stopScan.run())
                .setOnDismissListener(d -> stopScan.run());

        if (XossSyncStore.isPaired(this)) {
            dlg.setNeutralButton("Forget Paired", (d, w) -> {
                stopScan.run();
                XossSyncStore.clearPairedDevice(MainActivity.this);
                XossBleSyncService.updatePassiveScanRegistration(MainActivity.this);
                refreshXossBleCard();
            });
        }
        dlg.show();
    }

    private void loadFitFromFile(final File f) {
        executor.execute(() -> {
            try {
                final byte[] bytes = XossSyncStore.readBytes(f);
                final FitHrInjector.FitSummary summary = FitHrInjector.inspect(
                        bytes, IntervalsClient.getMaxHr(MainActivity.this), IntervalsClient.getRestingHr(MainActivity.this));
                runOnUiThread(() -> {
                    currentRawFit = bytes;
                    currentFitFilename = f.getName();
                    currentFitSummary = summary;
                    manualOffsetSec = 0L;
                    lastUploadedActivityId = 0L;
                    btnViewStrava.setVisibility(View.GONE);
                    updateFitCard();
                    autoSelectMatchingSession();
                    recomputeMerge();
                    showStatus("Loaded synced XOSS ride: " + f.getName() + " (" + summary.recordCount + " records).", C_GREEN);
                });
            } catch (final Exception e) {
                runOnUiThread(() -> showStatus("Could not parse synced .fit: " + e.getMessage(), C_RED));
            }
        });
    }

    private void refreshStravaHeader() {
        if (StravaClient.isConnected(this)) {
            String name = StravaClient.getAthleteName(this);
            tvStravaBadge.setText("Strava API: Connected" + (name.isEmpty() ? "" : " (" + name + ")"));
            tvStravaBadge.setTextColor(C_GREEN);
            btnStravaSetup.setText("Free Web");
        } else {
            tvStravaBadge.setText("Free Strava Web Uploader ready ($0 · No subscription needed)");
            tvStravaBadge.setTextColor(C_GREEN);
            btnStravaSetup.setText("Free Strava");
        }
    }

    private void showStravaSetupDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView help = new TextView(this);
        help.setText("Optional Strava API setup (requires a paid Strava Subscription to create an API app — free Strava accounts should use the built-in 'Upload to Strava (Free)' Web Uploader instead!):\n\n"
                + "1. Visit strava.com/settings/api\n"
                + "2. Set Authorization Callback Domain to: localhost\n"
                + "3. Paste your Client ID and Client Secret below.\n"
                + "4. Tap Connect Strava.");
        help.setTextSize(12.5f);
        help.setPadding(0, 0, 0, dp(10));
        box.addView(help);

        final EditText etId = new EditText(this);
        etId.setHint("Strava Client ID (numbers)");
        etId.setInputType(InputType.TYPE_CLASS_NUMBER);
        etId.setText(StravaClient.getClientId(this));
        box.addView(etId);

        final EditText etSecret = new EditText(this);
        etSecret.setHint("Strava Client Secret");
        etSecret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etSecret.setText(StravaClient.getClientSecret(this));
        box.addView(etSecret);

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle("Strava API Connection")
                .setView(box)
                .setPositiveButton("Connect Strava", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String cid = etId.getText().toString().trim();
                        String csec = etSecret.getText().toString().trim();
                        if (cid.isEmpty() || csec.isEmpty()) {
                            showStatus("Enter both Client ID and Client Secret first.", C_AMBER);
                            return;
                        }
                        StravaClient.saveCredentials(MainActivity.this, cid, csec);
                        Intent auth = new Intent(Intent.ACTION_VIEW, StravaClient.buildAuthorizeUri(cid));
                        // Hint Chrome Custom Tabs extras when Chrome is default browser
                        Bundle extras = new Bundle();
                        extras.putBinder("android.support.customtabs.extra.SESSION", null);
                        auth.putExtras(extras);
                        startActivity(auth);
                    }
                })
                .setNegativeButton("Cancel", null);

        if (StravaClient.isConnected(this)) {
            dlg.setNeutralButton("Disconnect", new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface d, int which) {
                    StravaClient.disconnect(MainActivity.this);
                    refreshStravaHeader();
                    showStatus("Disconnected Strava account.", C_MUTED);
                }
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
