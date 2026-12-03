package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * Built-in $0 Free Strava Web Uploader (no Strava API key or paid subscription required).
 *
 * Loads https://www.strava.com/upload/select inside a persistent-cookie WebView.
 * When the user taps "Choose Files", WebChromeClient.onShowFileChooser immediately
 * supplies the staged merged .fit file via MergedFitProvider (content://) with zero
 * file-picker hunting. The user reviews the parsed ride and taps "Save & View".
 */
public final class StravaWebUploadActivity extends Activity {

    public static final String EXTRA_FIT_FILE_NAME = "fit_file_name";
    public static final String EXTRA_FIT_SUMMARY = "fit_summary";
    private static final String STRAVA_UPLOAD_URL = "https://www.strava.com/upload/select";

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

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0D1117"));

        // Top control & status bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Color.parseColor("#161B22"));
        bar.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Free Strava Uploader");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        topRow.addView(title, tlp);

        Button btnChrome = smallBtn("Chrome", "#30363D");
        btnChrome.setOnClickListener(v -> {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(STRAVA_UPLOAD_URL)));
        });
        topRow.addView(btnChrome);

        Button btnReload = smallBtn("Upload Page", "#1F6FEB");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = dp(6);
        btnReload.setOnClickListener(v -> {
            fileSuppliedOnce = false;
            webView.loadUrl(STRAVA_UPLOAD_URL);
        });
        topRow.addView(btnReload, rlp);

        Button btnClose = smallBtn("Done", "#238636");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(6);
        btnClose.setOnClickListener(v -> finish());
        topRow.addView(btnClose, clp);

        bar.addView(topRow);

        tvBanner = new TextView(this);
        tvBanner.setTextColor(Color.parseColor("#8B949E"));
        tvBanner.setTextSize(12f);
        tvBanner.setPadding(0, dp(6), 0, 0);
        if (stagedFileName != null) {
            String info = "Ready: " + stagedFileName
                    + (summary != null && !summary.isEmpty() ? "  (" + summary + ")" : "")
                    + "\nTap 'Choose Files' below — this merged .fit attaches automatically! (Use Strava email/password or email code for 1st login; cookies stay saved.)";
            tvBanner.setText(info);
        } else {
            tvBanner.setText("No merged .fit staged yet — merge a ride first, or pick one manually from Downloads/XOSS_Merged/.");
        }
        bar.addView(tvBanner);

        root.addView(bar);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));
        root.addView(progressBar);

        webView = new WebView(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(webView, wlp);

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
                String scheme = uri.getScheme();
                // Keep http/https inside the uploader; don't bounce into Strava native app deep links
                if ("strava".equalsIgnoreCase(scheme)) {
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                if (url == null) return;
                // After first-time sign-in, Strava redirects to /dashboard — take the user straight to /upload/select!
                if (!redirectedAfterLogin && !fileSuppliedOnce
                        && (url.contains("strava.com/dashboard") || url.contains("strava.com/onboarding"))) {
                    redirectedAfterLogin = true;
                    view.loadUrl(STRAVA_UPLOAD_URL);
                } else if (url.contains("strava.com/activities/")) {
                    if (stagedFileName != null && !stagedFileName.isEmpty()) {
                        XossSyncStore.markUploadedReadyFile(StravaWebUploadActivity.this, stagedFileName);
                    }
                    tvBanner.setTextColor(Color.parseColor("#3FB950"));
                    tvBanner.setText("Uploaded to Strava! Cleared from pending queue. Tap 'Done' to return.");
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress >= 100 ? ProgressBar.GONE : ProgressBar.VISIBLE);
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
                        tvBanner.setTextColor(Color.parseColor("#3FB950"));
                        tvBanner.setText("Attached " + stagedFileName + " automatically! Wait a moment for Strava to parse it, then tap 'Save & View'.");
                        Toast.makeText(StravaWebUploadActivity.this,
                                "Attached " + stagedFileName + " — tap Save & View!", Toast.LENGTH_SHORT).show();
                        return true;
                    }
                }
                filePathCallback.onReceiveValue(null);
                Toast.makeText(StravaWebUploadActivity.this,
                        "No staged .fit found. Save/merge a ride first.", Toast.LENGTH_LONG).show();
                return true;
            }
        });
    }

    private Button smallBtn(String text, String hexBg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(hexBg));
        bg.setCornerRadius(dp(6));
        b.setBackground(bg);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {}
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
