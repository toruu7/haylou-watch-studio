package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * Built-in $0 Free Strava Web Uploader (no Strava API key or paid subscription required).
 * Styled with Apple iOS dark navigation chrome, full WindowInsets support, and strict
 * WebView pause/destroy lifecycle hygiene so Chromium consumes 0% background battery once closed.
 */
public final class StravaWebUploadActivity extends Activity {

    public static final String EXTRA_FIT_FILE_NAME = "fit_file_name";
    public static final String EXTRA_FIT_SUMMARY = "fit_summary";
    private static final String STRAVA_UPLOAD_URL = "https://www.strava.com/upload/select";

    private static final int C_BG = Color.parseColor("#000000");
    private static final int C_BAR = Color.parseColor("#1C1C1E");
    private static final int C_SEP = Color.parseColor("#2C2C2E");
    private static final int C_PILL = Color.parseColor("#2C2C2E");
    private static final int C_BLUE = Color.parseColor("#0A84FF");
    private static final int C_GREEN = Color.parseColor("#30D158");
    private static final int C_MUTED = Color.parseColor("#AEAEB2");

    private WebView webView;
    private ProgressBar progressBar;
    private TextView tvBanner;
    private String stagedFileName;
    private boolean fileSuppliedOnce = false;
    private boolean redirectedAfterLogin = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        stagedFileName = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_FIT_FILE_NAME);
        String summary = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_FIT_SUMMARY);

        if (stagedFileName == null || stagedFileName.isEmpty()) {
            File latest = XossSyncStore.getLatestReadyFit(this);
            if (latest != null) stagedFileName = latest.getName();
        }

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);

        // Apple-style Dark Navigation Chrome
        final LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(C_BAR);
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Strava Upload");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setLetterSpacing(-0.015f);
        topRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnChrome = makePill("Chrome", C_PILL, C_MUTED);
        btnChrome.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(STRAVA_UPLOAD_URL))));
        topRow.addView(btnChrome);

        TextView btnReload = makePill("Reload", C_PILL, Color.WHITE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = dp(8);
        btnReload.setOnClickListener(v -> {
            fileSuppliedOnce = false;
            webView.loadUrl(STRAVA_UPLOAD_URL);
        });
        topRow.addView(btnReload, rlp);

        TextView btnClose = makePill("Done", C_BLUE, Color.WHITE);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(8);
        btnClose.setOnClickListener(v -> finish());
        topRow.addView(btnClose, clp);

        bar.addView(topRow);

        tvBanner = new TextView(this);
        tvBanner.setTextColor(C_MUTED);
        tvBanner.setTextSize(12.5f);
        tvBanner.setLineSpacing(dp(2), 1.0f);
        tvBanner.setPadding(0, dp(8), 0, 0);
        if (stagedFileName != null) {
            String info = "Staged: " + stagedFileName
                    + (summary != null && !summary.isEmpty() ? "  ·  " + summary : "")
                    + "\nTap 'Choose Files' — your merged .fit attaches automatically.";
            tvBanner.setText(info);
        } else {
            tvBanner.setText("No merged .fit staged yet — merge a ride first or pick from Downloads/XOSS_Merged/.");
        }
        bar.addView(tvBanner);
        root.addView(bar);

        // 0.5dp Apple hairline separator
        View sep = new View(this);
        sep.setBackgroundColor(C_SEP);
        root.addView(sep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        root.addView(progressBar);

        webView = new WebView(this);
        webView.setBackgroundColor(C_BG);
        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                bar.setPadding(dp(16), sys.top + dp(10), dp(16), dp(12));
                root.setPadding(0, 0, 0, sys.bottom);
                return insets;
            });
        }

        setContentView(root);
        configureWebView();
        webView.loadUrl(STRAVA_UPLOAD_URL);
    }

    private void configureWebView() {
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(true);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request == null ? null : request.getUrl();
                if (uri == null) return false;
                return "strava".equalsIgnoreCase(uri.getScheme());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                if (url == null) return;
                if (!redirectedAfterLogin && !fileSuppliedOnce
                        && (url.contains("strava.com/dashboard") || url.contains("strava.com/onboarding"))) {
                    redirectedAfterLogin = true;
                    view.loadUrl(STRAVA_UPLOAD_URL);
                } else if (url.contains("strava.com/activities/")) {
                    if (stagedFileName != null && !stagedFileName.isEmpty()) {
                        XossSyncStore.markUploadedReadyFile(StravaWebUploadActivity.this, stagedFileName);
                    }
                    tvBanner.setTextColor(C_GREEN);
                    tvBanner.setText("Uploaded to Strava and cleared from queue. Tap Done to return.");
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public boolean onShowFileChooser(
                    WebView view, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (stagedFileName != null && !stagedFileName.isEmpty()) {
                    File f = new File(XossSyncStore.getReadyDir(StravaWebUploadActivity.this), stagedFileName);
                    if (f.isFile()) {
                        Uri contentUri = MergedFitProvider.uriForFileName(stagedFileName);
                        filePathCallback.onReceiveValue(new Uri[]{contentUri});
                        fileSuppliedOnce = true;
                        tvBanner.setTextColor(C_GREEN);
                        tvBanner.setText("Attached " + stagedFileName + " — wait for Strava to parse, then tap Save & View.");
                        Toast.makeText(StravaWebUploadActivity.this,
                                "Attached " + stagedFileName, Toast.LENGTH_SHORT).show();
                        return true;
                    }
                }
                filePathCallback.onReceiveValue(null);
                Toast.makeText(StravaWebUploadActivity.this,
                        "No staged .fit found. Merge a ride first.", Toast.LENGTH_LONG).show();
                return true;
            }
        });
    }

    private TextView makePill(String text, int bgColor, int textColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(16));
        tv.setBackground(bg);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                v.animate().scaleX(0.95f).scaleY(0.95f).alpha(0.82f).setDuration(80).start();
            } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(150)
                        .setInterpolator(new DecelerateInterpolator(2.2f)).start();
            }
            return false;
        });
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {}
        if (webView != null) {
            webView.onPause();
            webView.pauseTimers();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                ViewGroup parent = (ViewGroup) webView.getParent();
                if (parent != null) parent.removeView(webView);
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.clearHistory();
                webView.removeAllViews();
                webView.destroy();
            } catch (Throwable ignored) {}
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
