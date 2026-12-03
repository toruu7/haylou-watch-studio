package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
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
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Samsung Galaxy S24 Share-Target companion app for merging XOSS G+ Gen2 binary .fit rides
 * with Haylou Watch 4S workout heart rate exported by patched Haylou Fun v4.0.8.
 */
public final class MainActivity extends Activity {

    private static final int REQ_PICK_FIT = 1001;
    private static final int REQ_IMPORT_HR_BACKUP = 1002;
    private static final String APP_PREFS = "xoss_merger_prefs";
    private static final String K_AUTO_UPLOAD = "auto_upload_on_share";
    private boolean pendingAutoUpload = false;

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

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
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
    private TextView tvFitInfo;
    private TextView tvFitDevice;
    private Spinner spSessions;
    private TextView tvSessionInfo;
    private HrSparklineView sparklineView;
    private TextView tvMetrics;
    private TextView tvOffsetInfo;
    private EditText etRideTitle;
    private Button btnUploadStrava;
    private Button btnSaveLocal;
    private Button btnViewStrava;
    private TextView tvStatus;
    private boolean updatingSpinner = false;

    private final BroadcastReceiver sessionUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            reloadSessions(true);
            showStatus("Received new Watch 4S HR session from Haylou Fun.", C_GREEN);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        reloadSessions(false);
        refreshStravaHeader();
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
        IntentFilter filter = new IntentFilter(HrExportReceiver.ACTION_SESSIONS_UPDATED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(sessionUpdateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(sessionUpdateReceiver, filter);
        }
        reloadSessions(false);
        refreshStravaHeader();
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

        btnStravaSetup = makeButton("Strava", C_BTN_SEC, C_TEXT);
        btnStravaSetup.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStravaSetupDialog();
            }
        });
        header.addView(btnStravaSetup);
        root.addView(header);

        // Card 1: XOSS .fit ride
        LinearLayout cardFit = makeCard("1. XOSS G+ Gen2 Ride (.fit)");
        tvFitInfo = new TextView(this);
        tvFitInfo.setText("No .fit file loaded yet.\nShare a ride from the XOSS app or pick a .fit file below.");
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

        // Card 3: Pre-upload alignment preview & HR sparkline
        LinearLayout cardPreview = makeCard("3. Alignment Preview");
        sparklineView = new HrSparklineView(this);
        sparklineView.setBackground(roundedBg(Color.parseColor("#11151E"), C_BORDER, 10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(125));
        slp.bottomMargin = dp(8);
        sparklineView.setLayoutParams(slp);
        cardPreview.addView(sparklineView);

        tvMetrics = new TextView(this);
        tvMetrics.setText("Load a XOSS .fit ride and Watch 4S HR session to preview alignment.");
        tvMetrics.setTextColor(C_MUTED);
        tvMetrics.setTextSize(13f);
        cardPreview.addView(tvMetrics);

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
        swAutoUpload.setText("Auto-upload to Strava when shared (if HR coverage >= 70%)");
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
        etRideTitle.setHint("Optional Strava ride title");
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

        btnUploadStrava = makeButton("Upload to Strava (+ Save Local Backup)", C_ACCENT, Color.WHITE);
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

        btnSaveLocal = makeButton("Save Merged .fit to Downloads", C_BTN_SEC, C_TEXT);
        btnSaveLocal.setEnabled(false);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.bottomMargin = dp(8);
        btnSaveLocal.setLayoutParams(svlp);
        btnSaveLocal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSaveLocalClicked();
            }
        });
        cardExport.addView(btnSaveLocal);

        Button btnWebUpload = makeButton("Open strava.com/upload/select in Browser", C_BTN_SEC, C_MUTED);
        btnWebUpload.setTextSize(12.5f);
        btnWebUpload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/upload/select")));
            }
        });
        cardExport.addView(btnWebUpload);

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
                pendingAutoUpload = isAutoUploadEnabled() && StravaClient.isConnected(this);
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
        return getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE).getBoolean(K_AUTO_UPLOAD, false);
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
                    final FitHrInjector.FitSummary summary = FitHrInjector.inspect(bytes);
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
        int elapsedMin = (int) Math.round((s.sessionElapsedSec > 0 ? s.sessionElapsedSec
                : Math.max(0, s.lastTimestampUnixSec - s.firstTimestampUnixSec)) / 60.0);
        String altNote = s.altitudeRecordCount > 0
                ? ("Altitude OK (" + s.altitudeRecordCount + " pts, +" + s.sessionAscentM + "m)")
                : "No altitude stream";
        String crcNote = (s.headerCrcValid && s.fileCrcValid) ? "CRC OK" : "CRC warning";

        tvFitInfo.setText(String.format(Locale.US,
                "%s\n%s  •  %.2f km  •  %d min  •  %d records\n%s  •  Existing HR: %d  •  %s",
                currentFitFilename, startStr, km, elapsedMin, s.recordCount, altNote, s.existingHrCount, crcNote));
        tvFitInfo.setTextColor(C_TEXT);

        tvFitDevice.setText("FIT file_id: " + s.describeDevice());
        tvFitDevice.setVisibility(View.VISIBLE);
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
        if (currentRawFit == null || selectedSessionIdx < 0 || selectedSessionIdx >= hrSessions.size()) {
            currentMerge = null;
            sparklineView.setPoints(new int[0]);
            btnSaveLocal.setEnabled(false);
            btnUploadStrava.setEnabled(false);
            return;
        }
        final byte[] fitSnapshot = currentRawFit;
        final HrAligner.HrSession sess = hrSessions.get(selectedSessionIdx);
        final long offsetSnapshot = manualOffsetSec;
        updateSelectedSessionDetails();

        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final FitHrInjector.MergeResult mr = FitHrInjector.injectHeartRate(fitSnapshot, sess, offsetSnapshot);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            currentMerge = mr;
                            sparklineView.setPoints(mr.sparklineBpm);
                            double cov = mr.coveragePct();
                            int covColor = cov >= 85.0 ? C_GREEN : (cov >= 50.0 ? C_AMBER : C_RED);
                            tvMetrics.setText(String.format(Locale.US,
                                    "HR Coverage: %.1f%% (%d/%d pts)  •  Avg %d  •  Max %d  •  Min %d bpm",
                                    cov, mr.matchedRecords, mr.totalRecords, mr.avgBpm, mr.maxBpm, mr.minBpm));
                            tvMetrics.setTextColor(covColor);

                            long tzH = mr.alignment.autoTzShiftSec / 3600L;
                            String warn = cov < 80.0 ? "  •  Warning: low overlap — check session or offset" : "";
                            tvOffsetInfo.setText(String.format(Locale.US,
                                    "Auto TZ shift: %+dh  •  Manual offset: %+ds  •  Cadence: %.2fs%s",
                                    tzH, mr.alignment.manualOffsetSec, mr.alignment.intervalSec, warn));

                            boolean ready = mr.mergedFit != null && mr.mergedFit.length > 16;
                            btnSaveLocal.setEnabled(ready);
                            btnUploadStrava.setEnabled(ready);

                            if (pendingAutoUpload) {
                                pendingAutoUpload = false;
                                if (ready && cov >= 70.0 && StravaClient.isConnected(MainActivity.this)) {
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
        final FitHrInjector.MergeResult mr = currentMerge;
        if (mr == null) return;
        final String filename = buildOutputFilename();
        showStatus("Saving " + filename + "...", C_TEXT);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final String path = saveFitToDownloads(mr.mergedFit, filename);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Saved " + path + " (" + mr.mergedFit.length + " bytes, CRC verified).", C_GREEN);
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
        final FitHrInjector.MergeResult mr = currentMerge;
        if (mr == null) return;
        if (!StravaClient.isConnected(this)) {
            showStravaSetupDialog();
            return;
        }
        final String filename = buildOutputFilename();
        final String title = etRideTitle.getText() != null ? etRideTitle.getText().toString() : "";
        btnUploadStrava.setEnabled(false);
        showStatus("Saving local backup and uploading to Strava...", C_TEXT);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                String localPath = "";
                try {
                    localPath = saveFitToDownloads(mr.mergedFit, filename);
                } catch (Exception ignored) {
                }
                final String savedPath = localPath;
                try {
                    final StravaClient.UploadOutcome out = StravaClient.uploadFit(
                            MainActivity.this, mr.mergedFit, filename, title);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btnUploadStrava.setEnabled(true);
                            if (out.error != null && !out.error.isEmpty()) {
                                showStatus("Strava rejected upload: " + out.error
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
                            showStatus("Strava upload error: " + e.getMessage()
                                    + (savedPath.isEmpty() ? "" : "\nFallback copy saved at " + savedPath), C_RED);
                        }
                    });
                }
            }
        });
    }

    private void refreshStravaHeader() {
        if (StravaClient.isConnected(this)) {
            String name = StravaClient.getAthleteName(this);
            tvStravaBadge.setText("Strava: Connected" + (name.isEmpty() ? "" : " (" + name + ")"));
            tvStravaBadge.setTextColor(C_GREEN);
            btnStravaSetup.setText("Strava OK");
        } else {
            tvStravaBadge.setText("Strava: Not connected (local .fit export ready)");
            tvStravaBadge.setTextColor(C_MUTED);
            btnStravaSetup.setText("Strava Setup");
        }
    }

    private void showStravaSetupDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView help = new TextView(this);
        help.setText("One-time free personal Strava API setup:\n"
                + "1. Visit strava.com/settings/api\n"
                + "2. Set Authorization Callback Domain to: localhost\n"
                + "3. Paste your Client ID and Client Secret below.\n"
                + "4. Tap Connect Strava (opens browser, returns here).");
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
