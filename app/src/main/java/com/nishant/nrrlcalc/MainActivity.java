package com.nishant.nrrlcalc;

import android.app.Activity;
import android.app.ActivityManager;
import android.os.PowerManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.MediaStore;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import android.util.Base64;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * NRRL Glass Calc: the calculator page runs inside a WebView and is served
 * from the app's own assets. The page itself can't reach the internet. The receipt
 * scanner reads on the phone (ML Kit); only "Read with Gemini" sends the photo to
 * Google's Gemini API, with the user's own free key.
 */
public class MainActivity extends Activity {

    private static final String HOST = "app.nrrl.local";
    private WebView web;
    private static final int REQ_CAMERA = 41, REQ_GALLERY = 42;
    private File pendingPhoto;   // where the camera app saves the receipt photo

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setHapticFeedbackEnabled(true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // history and last values are kept on the phone
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);                    // ignore system font scaling so the keypad keeps its layout
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(true);

        web.addJavascriptInterface(new Bridge(), "NRRL");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!HOST.equals(uri.getHost())) {
                    // Nothing leaves the phone.
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
                }
                String path = uri.getPath();
                if (path == null || path.equals("/") || path.isEmpty()) path = "/index.html";
                try {
                    InputStream in = getAssets().open(path.substring(1));
                    return new WebResourceResponse(mimeFor(path), "utf-8", in);
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !HOST.equals(request.getUrl().getHost());
            }
        });

        // Android 15+ draws apps edge to edge: pad the calculator away from the system bars and cutout.
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                android.graphics.Insets b = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(b.left, b.top, b.right, b.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(root);
        // Back gesture / button (Android 13+ predictive back; required when targeting Android 16)
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        if (savedInstanceState != null) {
            String pp = savedInstanceState.getString("pendingPhoto");
            if (pp != null) pendingPhoto = new File(pp);
            quick = savedInstanceState.getBoolean("quick", false);
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl("https://" + HOST + "/index.html");
            if (QUICK_ACTION.equals(getIntent().getAction())) web.postDelayed(() -> startScan("quick"), 250);
        }
    }

    private static String mimeFor(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".js")) return "application/javascript";
        if (path.endsWith(".woff2")) return "font/woff2";
        if (path.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
        if (pendingPhoto != null) outState.putString("pendingPhoto", pendingPhoto.getAbsolutePath());
        outState.putBoolean("quick", quick);
    }

    /* ---------- receipt scanner ---------- */

    private SharedPreferences prefs() { return getSharedPreferences("scanner", MODE_PRIVATE); }

    private void toPage(String json) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript("window.__nrrlScan&&window.__nrrlScan(" + json + ")", null);
        });
    }

    static final String QUICK_ACTION = "com.nishant.nrrlcalc.QUICK_SCAN";

    /** long-press the app icon > Quick scan, while the app is already open */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (QUICK_ACTION.equals(intent.getAction())) startScan("quick");
    }

    /** quick scan: camera straight away, read in Fast mode */
    private boolean quick = false;

    private void startScan(String source) {
        quick = "quick".equals(source);
        if (quick) source = "camera";
        try {
            if ("camera".equals(source)) {
                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) if (f.getName().startsWith("receipt-")) f.delete();
                pendingPhoto = new File(dir, "receipt-" + System.currentTimeMillis() + ".jpg");
                Uri out = FileProvider.getUriForFile(this, "com.nishant.nrrlcalc.files", pendingPhoto);
                Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                i.putExtra(MediaStore.EXTRA_OUTPUT, out);
                i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(i, REQ_CAMERA);
            } else {
                Intent i;
                if (Build.VERSION.SDK_INT >= 33) {
                    i = new Intent(MediaStore.ACTION_PICK_IMAGES);   // system photo picker, no permission needed
                } else {
                    i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("image/*");
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                }
                startActivityForResult(i, REQ_GALLERY);
            }
        } catch (Exception e) {
            toPage("{\"state\":\"error\",\"code\":\"other\",\"error\":\"" +
                    ("camera".equals(source) ? "No camera app found on this phone." : "Couldn't open your photos.") + "\"}");
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAMERA && requestCode != REQ_GALLERY) return;
        Uri img = null;
        if (resultCode == RESULT_OK) {
            if (requestCode == REQ_CAMERA && pendingPhoto != null && pendingPhoto.length() > 0) img = Uri.fromFile(pendingPhoto);
            else if (requestCode == REQ_GALLERY && data != null) img = data.getData();
        }
        if (img == null) { toPage("{\"state\":\"cancel\"}"); return; }
        final boolean auto = prefs().getBoolean("auto", false) && !prefs().getString("gkey", "").isEmpty();
        if (quick) runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.__nrrlQuick&&window.__nrrlQuick()", null); });
        final boolean fastNow = quick || prefs().getBoolean("fast", false);
        quick = false;
        toPage(auto ? "{\"state\":\"reading\",\"engine\":\"gemini\"}" : "{\"state\":\"reading\",\"engine\":\"phone\"}");
        if (auto) {
            // Gemini and the phone read at the same time; the phone's reading is the fallback
            ReceiptReader.fast = fastNow;
            final String mp = fastNow ? "gmodelf" : "gmodel";
            ReceiptReader.readBoth(getApplicationContext(), img, prefs().getString("gkey", ""), prefs().getString(mp, ""),
                    m -> prefs().edit().putString(mp, m).apply(), this::toPage);
        } else {
            ReceiptReader.readOnPhone(getApplicationContext(), img, this::toPage);
        }
    }

    private void readGemini() { readGemini(null); }

    /** the model that worked last, remembered separately for normal and fast mode */
    private String modelPref() { return prefs().getBoolean("fast", false) ? "gmodelf" : "gmodel"; }

    /** phoneJson: the phone's reading of the same photo, shown instead if Gemini fails */
    private void readGemini(final String phoneJson) {
        String key = prefs().getString("gkey", "");
        if (key.isEmpty()) { toPage("{\"state\":\"error\",\"code\":\"key\",\"error\":\"Add your free Gemini key first.\"}"); return; }
        toPage("{\"state\":\"reading\",\"engine\":\"gemini\"}");
        ReceiptReader.fast = prefs().getBoolean("fast", false);
        ReceiptReader.readWithGemini(getApplicationContext(), key, prefs().getString(modelPref(), ""),
                m -> prefs().edit().putString(modelPref(), m).apply(), json -> {
                    if (phoneJson != null && json.contains("\"state\":\"error\"")) {
                        try {
                            org.json.JSONObject err = new org.json.JSONObject(json);
                            org.json.JSONObject ph = new org.json.JSONObject(phoneJson);
                            ph.put("geminiError", err.optString("error"));
                            ph.put("geminiCode", err.optString("code"));
                            toPage(ph.toString());
                            return;
                        } catch (Exception ignored) {}
                    }
                    toPage(json);
                });
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack(); // Android 12 and older
    }

    /** Let the page close the history sheet first; otherwise leave the app. */
    private void handleBack() {
        if (web == null) { finish(); return; }
        web.evaluateJavascript("(window.__nrrlBack && window.__nrrlBack()) ? 'y' : 'n'", value -> {
            if (value == null || !value.contains("y")) finish();
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /** Small native helpers the page calls as window.NRRL.* */
    private class Bridge {
        @JavascriptInterface
        public void haptic() {
            runOnUiThread(() -> {
                if (web != null) web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            });
        }

        /** true on Battery Saver or a low-RAM phone: the page then drops decorative motion */
        @JavascriptInterface
        public boolean lite() {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            return (pm != null && pm.isPowerSaveMode()) || (am != null && am.isLowRamDevice());
        }

        /** whether a free Gemini key is saved (optional, for better reads of messy bills) */
        @JavascriptInterface
        public boolean hasKey() { return !prefs().getString("gkey", "").isEmpty(); }

        /** saved only in the app's private storage; an empty value removes it */
        @JavascriptInterface
        public void setKey(String key) {
            String k = key == null ? "" : key.trim();
            // handwritten bills need Gemini, so a new key turns on "read every scan with Gemini"
            prefs().edit().putString("gkey", k).putBoolean("auto", !k.isEmpty()).remove("gmodel").remove("gmodelf").remove("key").apply();
        }

        /** read every scan with Gemini too (when a key is saved) */
        @JavascriptInterface
        public boolean getAuto() { return prefs().getBoolean("auto", false); }

        @JavascriptInterface
        public void setAuto(boolean on) { prefs().edit().putBoolean("auto", on).apply(); }

        /** fast mode for Gemini scans: quicker, numbers only */
        @JavascriptInterface
        public boolean getFast() { return prefs().getBoolean("fast", false); }

        @JavascriptInterface
        public void setFast(boolean on) { prefs().edit().putBoolean("fast", on).apply(); }

        /** re-read the last scanned photo with Gemini */
        @JavascriptInterface
        public void readAI() { runOnUiThread(MainActivity.this::readGemini); }

        /** "camera" or "gallery"; the result comes back through window.__nrrlScan */
        @JavascriptInterface
        public void scan(final String source) { runOnUiThread(() -> startScan(source)); }

        /** opens an https link (the Anthropic console) in the browser */
        @JavascriptInterface
        public void openUrl(final String url) {
            if (url == null || !url.startsWith("https://")) return;
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
            });
        }

        /** Pay: keep the screen on while the full-screen QR is showing */
        @JavascriptInterface
        public void keepAwake(final boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        /** Pay: open the keyboard for a field the page focused itself */
        @JavascriptInterface
        public void showKeyboard() {
            runOnUiThread(() -> {
                if (web == null) return;
                web.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(web, InputMethodManager.SHOW_IMPLICIT);
            });
        }

        /** Pay: share the payment QR card image (JPEG) to WhatsApp or any app. Decoded off the UI thread. */
        @JavascriptInterface
        public void shareImage(final String base64, final String text) {
            try {
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                File dir = new File(getCacheDir(), "shared");
                dir.mkdirs();
                final File f = new File(dir, "payment-qr.jpg");
                try (FileOutputStream out = new FileOutputStream(f)) { out.write(bytes); }
                runOnUiThread(() -> {
                    try {
                        Uri uri = FileProvider.getUriForFile(MainActivity.this, "com.nishant.nrrlcalc.files", f);
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType("image/jpeg");
                        i.putExtra(Intent.EXTRA_STREAM, uri);
                        i.putExtra(Intent.EXTRA_TEXT, text);
                        i.setClipData(ClipData.newRawUri("payment-qr", uri));
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, "Share payment QR"));
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "Couldn't share the QR image", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Couldn't share the QR image", Toast.LENGTH_SHORT).show());
            }
        }

        @JavascriptInterface
        public void copy(final String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("NRRL Calc", text));
            });
        }
    }
}
