package com.yingsheng.hayloufun.hr;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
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
 * Automatically attaches the staged .fit file to Strava's upload page via DataTransfer and
 * clicks Save & View once Strava finishes parsing (with an Auto ON/OFF toggle and clean
 * fallback to manual file chooser / login if sign-in or verification is required).
 */
public final class StravaWebUploadActivity extends Activity {

    private static final String TAG = "StravaWebUpload";
    public static final String EXTRA_FIT_FILE_NAME = "fit_file_name";
    public static final String EXTRA_FIT_SUMMARY = "fit_summary";
    public static final String EXTRA_FIT_TITLE = "fit_title";
    private static final String STRAVA_UPLOAD_URL = "https://www.strava.com/upload/select";
    private static final String PREFS_NAME = "strava_web_upload_v1";
    private static final String KEY_AUTO_PUBLISH = "auto_publish";

    private static final int C_BG = Color.parseColor("#000000");
    private static final int C_BAR = Color.parseColor("#1C1C1E");
    private static final int C_SEP = Color.parseColor("#2C2C2E");
    private static final int C_PILL = Color.parseColor("#2C2C2E");
    private static final int C_BLUE = Color.parseColor("#0A84FF");
    private static final int C_GREEN = Color.parseColor("#30D158");
    private static final int C_AMBER = Color.parseColor("#FFD60A");
    private static final int C_MUTED = Color.parseColor("#AEAEB2");

    private WebView webView;
    private ProgressBar progressBar;
    private TextView tvBanner;
    private TextView btnAuto;
    private String stagedFileName;
    private String stagedRideTitle;
    private boolean autoPublishEnabled = true;
    private boolean fileSuppliedOnce = false;
    private boolean autoScriptInjected = false;
    private boolean redirectedAfterLogin = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        stagedFileName = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_FIT_FILE_NAME);
        String summary = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_FIT_SUMMARY);
        stagedRideTitle = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_FIT_TITLE);

        if (stagedFileName == null || stagedFileName.isEmpty()) {
            File latest = XossSyncStore.getLatestReadyFit(this);
            if (latest != null) stagedFileName = latest.getName();
        }
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        autoPublishEnabled = prefs.getBoolean(KEY_AUTO_PUBLISH, true);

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

        btnAuto = makePill(autoPublishEnabled ? "Auto: ON" : "Auto: OFF",
                autoPublishEnabled ? Color.parseColor("#1D3B26") : C_PILL,
                autoPublishEnabled ? C_GREEN : C_MUTED);
        btnAuto.setOnClickListener(v -> {
            autoPublishEnabled = !autoPublishEnabled;
            prefs.edit().putBoolean(KEY_AUTO_PUBLISH, autoPublishEnabled).apply();
            btnAuto.setText(autoPublishEnabled ? "Auto: ON" : "Auto: OFF");
            btnAuto.setTextColor(autoPublishEnabled ? C_GREEN : C_MUTED);
            GradientDrawable bg = (GradientDrawable) btnAuto.getBackground();
            bg.setColor(autoPublishEnabled ? Color.parseColor("#1D3B26") : C_PILL);
            Toast.makeText(this, autoPublishEnabled
                    ? "Auto-attach & Save enabled" : "Manual Save mode (auto-attach still active)",
                    Toast.LENGTH_SHORT).show();
        });
        topRow.addView(btnAuto);

        TextView btnReload = makePill("Reload", C_PILL, Color.WHITE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = dp(8);
        btnReload.setOnClickListener(v -> {
            fileSuppliedOnce = false;
            autoScriptInjected = false;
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
                    + "\nLoading Strava — will auto-attach"
                    + (autoPublishEnabled ? " & Save & View automatically." : " (.fit ready for Save & View).");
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

    private final class XossUploadBridge {
        @JavascriptInterface
        public String getFitBase64() {
            if (stagedFileName == null || stagedFileName.isEmpty()) return "";
            try {
                File f = new File(XossSyncStore.getReadyDir(StravaWebUploadActivity.this), stagedFileName);
                if (!f.isFile()) return "";
                byte[] bytes = XossSyncStore.readBytes(f);
                return Base64.encodeToString(bytes, Base64.NO_WRAP);
            } catch (Exception e) {
                Log.w(TAG, "Could not read staged FIT for WebView bridge: " + e.getMessage());
                return "";
            }
        }

        @JavascriptInterface
        public String getFitName() {
            return stagedFileName == null ? "" : stagedFileName;
        }

        @JavascriptInterface
        public String getRideTitle() {
            return stagedRideTitle == null ? "" : stagedRideTitle;
        }

        @JavascriptInterface
        public boolean isAutoPublish() {
            return autoPublishEnabled;
        }

        @JavascriptInterface
        public void onStatus(final String msg, final boolean isWarn) {
            runOnUiThread(() -> {
                if (tvBanner != null && msg != null && !msg.isEmpty()) {
                    tvBanner.setTextColor(isWarn ? C_AMBER : C_GREEN);
                    tvBanner.setText(msg);
                }
            });
        }

        @JavascriptInterface
        public void markAttached() {
            fileSuppliedOnce = true;
        }

        @JavascriptInterface
        public void markDuplicateOrUploaded() {
            runOnUiThread(() -> {
                if (stagedFileName != null && !stagedFileName.isEmpty()) {
                    XossSyncStore.markUploadedReadyFile(StravaWebUploadActivity.this, stagedFileName);
                    RideArchiveStore.markUploaded(StravaWebUploadActivity.this, stagedFileName, true, false);
                }
            });
        }
    }

    private void injectAutoUploadScript(WebView view) {
        if (stagedFileName == null || stagedFileName.isEmpty() || autoScriptInjected || fileSuppliedOnce) {
            return;
        }
        File f = new File(XossSyncStore.getReadyDir(this), stagedFileName);
        if (!f.isFile()) return;
        autoScriptInjected = true;

        String js = "(function(){"
                + "if(window.__xossAutoStarted) return; window.__xossAutoStarted=true;"
                + "var B = window.XossUploadBridge; if(!B) return;"
                + "function hasChallenge(){return !!document.querySelector('iframe[src*=\"recaptcha\"],iframe[src*=\"hcaptcha\"],iframe[src*=\"turnstile\"],.g-recaptcha,.cf-turnstile');}"
                + "if(hasChallenge()){B.onStatus('Verification required — please complete it on the page.', true); return;}"
                + "function attachOnce(){"
                + "  var inp = document.querySelector('input[type=\"file\"]');"
                + "  if(!inp) return false;"
                + "  var b64 = B.getFitBase64(); var fname = B.getFitName();"
                + "  if(!b64 || !fname) return false;"
                + "  var bin = atob(b64); var arr = new Uint8Array(bin.length);"
                + "  for(var i=0;i<bin.length;i++) arr[i]=bin.charCodeAt(i);"
                + "  var file = new File([arr], fname, {type:'application/octet-stream'});"
                + "  var dt = new DataTransfer(); dt.items.add(file);"
                + "  inp.files = dt.files;"
                + "  inp.dispatchEvent(new Event('input', {bubbles:true}));"
                + "  inp.dispatchEvent(new Event('change', {bubbles:true}));"
                + "  B.markAttached();"
                + "  B.onStatus('Auto-attached ' + fname + ' — waiting for Strava to parse...', false);"
                + "  watchForSave();"
                + "  return true;"
                + "}"
                + "function watchForSave(){"
                + "  var tries = 0;"
                + "  var timer = setInterval(function(){"
                + "    tries++;"
                + "    if(hasChallenge()){clearInterval(timer); B.onStatus('Verification required — please complete it on the page.', true); return;}"
                + "    var bodyTxt = (document.body && document.body.innerText) ? document.body.innerText : '';"
                + "    if(/duplicate of|already exists|already uploaded/i.test(bodyTxt)){"
                + "      clearInterval(timer);"
                + "      B.markDuplicateOrUploaded();"
                + "      B.onStatus('Already on Strava — cleared from upload queue! Tap Done.', false);"
                + "      return;"
                + "    }"
                + "    if(/could not be processed|error uploading/i.test(bodyTxt)){"
                + "      clearInterval(timer);"
                + "      B.onStatus('Strava reported an upload issue — check page below.', true);"
                + "      return;"
                + "    }"
                + "    var title = B.getRideTitle();"
                + "    if(title && !window.__xossTitleSet){"
                + "      var tInp = document.querySelector('input[name*=\"name\"], input[id*=\"activity_name\"], input[placeholder*=\"Title\"]');"
                + "      if(tInp && !tInp.disabled){"
                + "        var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;"
                + "        setter.call(tInp, title);"
                + "        tInp.dispatchEvent(new Event('input', {bubbles:true}));"
                + "        tInp.dispatchEvent(new Event('change', {bubbles:true}));"
                + "        window.__xossTitleSet = true;"
                + "      }"
                + "    }"
                + "    var btns = document.querySelectorAll('button, input[type=\"submit\"], a.btn, a.button');"
                + "    for(var i=0;i<btns.length;i++){"
                + "      var el = btns[i];"
                + "      var txt = ((el.innerText || el.value || '').trim());"
                + "      if(/^(Save & View|Save and View|Save)$/i.test(txt) && !el.disabled && el.offsetParent !== null){"
                + "        clearInterval(timer);"
                + "        if(B.isAutoPublish()){"
                + "          B.onStatus('Parsed! Auto-publishing to Strava...', false);"
                + "          el.click();"
                + "        } else {"
                + "          B.onStatus('Ready! Tap Save & View below to publish.', false);"
                + "        }"
                + "        return;"
                + "      }"
                + "    }"
                + "    if(tries > 65){ clearInterval(timer); B.onStatus('Parsed slowly — tap Save & View when ready.', true); }"
                + "  }, 700);"
                + "}"
                + "var attTries = 0;"
                + "var attTimer = setInterval(function(){"
                + "  attTries++;"
                + "  if(attachOnce() || attTries > 20){ clearInterval(attTimer); }"
                + "}, 400);"
                + "})();";
        view.evaluateJavascript(js, null);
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

        webView.addJavascriptInterface(new XossUploadBridge(), "XossUploadBridge");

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
                if (url.contains("strava.com/login") || url.contains("strava.com/session")) {
                    tvBanner.setTextColor(C_AMBER);
                    tvBanner.setText("Sign in to Strava once — your ride will auto-upload right after login.");
                } else if (!redirectedAfterLogin && !fileSuppliedOnce
                        && (url.contains("strava.com/dashboard") || url.contains("strava.com/onboarding"))) {
                    redirectedAfterLogin = true;
                    view.loadUrl(STRAVA_UPLOAD_URL);
                } else if (url.contains("strava.com/upload/select")) {
                    injectAutoUploadScript(view);
                } else if (url.contains("strava.com/activities/")
                        || (fileSuppliedOnce && url.contains("strava.com/dashboard"))) {
                    if (stagedFileName != null && !stagedFileName.isEmpty()) {
                        XossSyncStore.markUploadedReadyFile(StravaWebUploadActivity.this, stagedFileName);
                        RideArchiveStore.markUploaded(StravaWebUploadActivity.this, stagedFileName, true, false);
                    }
                    tvBanner.setTextColor(C_GREEN);
                    tvBanner.setText("Uploaded to Strava and cleared from queue! Tap Done to return.");
                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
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
