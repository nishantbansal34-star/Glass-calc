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
    private Pro pro;             // Play edition: Pro subscription; NRRL edition: always unlocked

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
        pro = new Pro(this, json -> runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript("window.__proUpdate&&window.__proUpdate(" + json + ")", null);
        }));
        pro.start();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!HOST.equals(uri.getHost())) {
                    // Nothing leaves the phone.
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
                }
                String path = uri.getPath();
                if (path != null && path.startsWith("/proofs/")) {
                    File f = proofFile(path.substring(8).replace(".jpg", ""));
                    try {
                        if (f != null && f.exists()) return new WebResourceResponse("image/jpeg", null, new java.io.FileInputStream(f));
                    } catch (IOException ignored) {}
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
                }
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
                android.graphics.Insets k = ins.getInsets(WindowInsets.Type.ime());   // keyboard: shrink the page so fields stay visible
                v.setPadding(b.left, b.top, b.right, Math.max(b.bottom, k.bottom));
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
        if (!pro.isPro()) {   // the scanner is a Pro feature in the Play edition
            if (web != null) web.evaluateJavascript("window.__paywall&&window.__paywall('scan')", null);
            return;
        }
        quick = "quick".equals(source);
        if (quick) source = "camera";
        try {
            if ("camera".equals(source)) {
                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) if (f.getName().startsWith("receipt-")) f.delete();
                pendingPhoto = new File(dir, "receipt-" + System.currentTimeMillis() + ".jpg");
                Uri out = FileProvider.getUriForFile(this, getPackageName() + ".files", pendingPhoto);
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
        if (requestCode == REQ_PROOF_CAMERA || requestCode == REQ_PROOF_GALLERY) { onProofResult(requestCode, resultCode, data); return; }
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

    /* ---------- Pay: payment screenshots ---------- */
    private static final int REQ_PROOF_CAMERA = 43, REQ_PROOF_GALLERY = 44;
    private String proofLabel = "";

    /** a saved payment screenshot, kept privately in the app; ids are letters and digits only */
    private File proofFile(String id) {
        if (id == null || !id.matches("[a-z0-9]{1,40}")) return null;
        return new File(new File(getFilesDir(), "proofs"), id + ".jpg");
    }

    private void toPay(String json) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.__payProof&&window.__payProof(" + json + ")", null); });
    }

    private void startProof(String source, String label) {
        proofLabel = label == null ? "" : label;
        try {
            if ("camera".equals(source)) {
                File dir = new File(getCacheDir(), "scans");
                if (!dir.exists()) dir.mkdirs();
                pendingPhoto = new File(dir, "proof-tmp.jpg");
                Uri out = FileProvider.getUriForFile(this, getPackageName() + ".files", pendingPhoto);
                Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                i.putExtra(MediaStore.EXTRA_OUTPUT, out);
                i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(i, REQ_PROOF_CAMERA);
            } else {
                Intent i;
                if (Build.VERSION.SDK_INT >= 33) i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                else { i = new Intent(Intent.ACTION_GET_CONTENT); i.setType("image/*"); i.addCategory(Intent.CATEGORY_OPENABLE); }
                startActivityForResult(i, REQ_PROOF_GALLERY);
            }
        } catch (Exception e) {
            toPay("{\"error\":\"" + ("camera".equals(source) ? "No camera app found on this phone." : "Couldn't open your photos.") + "\"}");
        }
    }

    private void onProofResult(int requestCode, int resultCode, Intent data) {
        Uri img = null;
        if (resultCode == RESULT_OK) {
            if (requestCode == REQ_PROOF_CAMERA && pendingPhoto != null && pendingPhoto.length() > 0) img = Uri.fromFile(pendingPhoto);
            else if (requestCode == REQ_PROOF_GALLERY && data != null) img = data.getData();
        }
        if (img == null) { toPay("{\"cancel\":true}"); return; }
        final Uri src = img;
        final String label = proofLabel;
        new Thread(() -> {
            try {
                android.graphics.Bitmap bmp = loadUpright(src, 1600);
                String id = "p" + System.currentTimeMillis();
                File f = proofFile(id);
                f.getParentFile().mkdirs();
                try (FileOutputStream os = new FileOutputStream(f)) { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, os); }
                boolean album = copyToAlbum(f, label);
                bmp.recycle();
                toPay("{\"id\":\"" + id + "\",\"album\":" + album + "}");
            } catch (Exception e) {
                toPay("{\"error\":\"Couldn't save that photo.\"}");
            }
        }).start();
    }

    /** decode at most maxSide, turned upright from the camera's EXIF */
    private android.graphics.Bitmap loadUpright(Uri uri, int maxSide) throws Exception {
        android.graphics.BitmapFactory.Options b = new android.graphics.BitmapFactory.Options();
        b.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) { android.graphics.BitmapFactory.decodeStream(in, null, b); }
        if (b.outWidth <= 0) throw new IOException("not an image");
        int sample = 1;
        while (Math.max(b.outWidth, b.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inSampleSize = sample;
        android.graphics.Bitmap bmp;
        try (InputStream in = getContentResolver().openInputStream(uri)) { bmp = android.graphics.BitmapFactory.decodeStream(in, null, o); }
        if (bmp == null) throw new IOException("not an image");
        int rot = 0;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            int e = new android.media.ExifInterface(in).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
            rot = e == 6 ? 90 : e == 3 ? 180 : e == 8 ? 270 : 0;
        } catch (Exception ignored) {}
        float scale = Math.min(1f, maxSide / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
        if (rot != 0 || scale < 1f) {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postScale(scale, scale);
            m.postRotate(rot);
            android.graphics.Bitmap t = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (t != bmp) bmp.recycle();
            bmp = t;
        }
        return bmp;
    }

    /** also keep a copy in the phone's gallery, album "NRRL Payments" (Android 10+, no permission needed) */
    private boolean copyToAlbum(File f, String label) {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            String name = (label == null || label.isEmpty() ? "Payment" : label).replaceAll("[^A-Za-z0-9 ._-]", "").trim();
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name + ".jpg");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/" + ("play".equals(getString(R.string.edition)) ? "Glass Calc Payments" : "NRRL Payments"));
            Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) return false;
            try (java.io.OutputStream os = getContentResolver().openOutputStream(u); java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[16384]; int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) { return false; }
    }

    /** share a file; with a phone number, open that person's WhatsApp chat directly (falls back to the share sheet) */
    private void sendFile(File f, String mime, String text, String phone) {
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_STREAM, uri);
        if (text != null && !text.isEmpty()) i.putExtra(Intent.EXTRA_TEXT, text);
        i.setClipData(ClipData.newRawUri(f.getName(), uri));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (phone != null && phone.matches("\\d{10,13}")) {
            for (String pkg : new String[]{"com.whatsapp.w4b", "com.whatsapp"}) {
                try {
                    Intent w = new Intent(i);
                    w.setPackage(pkg);
                    w.putExtra("jid", phone + "@s.whatsapp.net");
                    startActivity(w);
                    return;
                } catch (Exception ignored) {}
            }
        }
        try { startActivity(Intent.createChooser(i, "Share payment summary")); }
        catch (Exception e) { Toast.makeText(this, "Couldn't share the file", Toast.LENGTH_SHORT).show(); }
    }

    /** A4 PDF: header, totals, a table of payments, then the payment screenshots */
    private File buildPdf(org.json.JSONObject d) throws Exception {
        final int W = 595, H = 842, M = 40;
        android.graphics.pdf.PdfDocument doc = new android.graphics.pdf.PdfDocument();
        android.graphics.Paint t = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        android.graphics.Paint line = new android.graphics.Paint();
        line.setColor(0xFFDDD6C8); line.setStrokeWidth(0.8f);
        android.graphics.Paint gold = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        gold.setColor(0xFFB8862B);
        org.json.JSONArray rows = d.getJSONArray("rows");
        int pageNo = 1;
        android.graphics.pdf.PdfDocument.Page page = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(W, H, pageNo).create());
        android.graphics.Canvas c = page.getCanvas();
        // header band
        android.graphics.Paint band = new android.graphics.Paint(); band.setColor(0xFF111014);
        c.drawRect(0, 0, W, 118, band);
        c.drawRect(0, 118, W, 121, gold);
        t.setColor(0xFFE4B95C); t.setTextSize(11); t.setLetterSpacing(0.2f); t.setFakeBoldText(true);
        c.drawText(ell(d.optString("brand", "NRRL") + " · PAYMENTS RECEIVED", t, W - 2 * M), M, 34, t);
        t.setLetterSpacing(0); t.setColor(0xFFFFFFFF); t.setTextSize(22);
        c.drawText(ell(d.optString("holder"), t, W - 2 * M), M, 64, t);
        t.setFakeBoldText(false); t.setTextSize(11.5f); t.setColor(0xFFBFB9AE);
        c.drawText(ell(d.optString("vpa") + "   ·   " + d.optString("date"), t, W - 2 * M), M, 86, t);
        c.drawText(d.optString("generated"), M, 104, t);
        // totals
        int y = 160;
        t.setColor(0xFF6B6559); t.setTextSize(10); t.setLetterSpacing(0.12f);
        c.drawText("PAYMENTS", M, y, t); c.drawText("TOTAL RECEIVED", M + 170, y, t);
        t.setLetterSpacing(0); t.setColor(0xFF15130F); t.setTextSize(28); t.setFakeBoldText(true);
        c.drawText(d.optString("count"), M, y + 34, t);
        t.setColor(0xFFB8862B);
        c.drawText(d.optString("total"), M + 170, y + 34, t);
        t.setFakeBoldText(false);
        y += 64;
        if (d.has("target")) {   // QR with an amount to collect: target, received so far, pending
            android.graphics.Paint box = new android.graphics.Paint(); box.setColor(0xFFFFF6E5);
            c.drawRect(M, y - 6, W - M, y + 46, box);
            t.setTextSize(9.5f); t.setColor(0xFF6B6559); t.setLetterSpacing(0.1f);
            c.drawText("AMOUNT TO COLLECT", M + 12, y + 10, t); c.drawText("RECEIVED SO FAR", M + 190, y + 10, t); c.drawText("PENDING", M + 365, y + 10, t);
            t.setLetterSpacing(0); t.setTextSize(16); t.setFakeBoldText(true); t.setColor(0xFF15130F);
            c.drawText(d.optString("target"), M + 12, y + 34, t);
            c.drawText(d.optString("paidAll"), M + 190, y + 34, t);
            t.setColor(0xFFC0392B);
            c.drawText(d.optString("pending"), M + 365, y + 34, t);
            t.setFakeBoldText(false);
            y += 72;
        }
        // table
        float[] col = {M, M + 34, M + 110, M + 210};
        int amtRight = W - M;
        t.setTextSize(9.5f); t.setColor(0xFF6B6559); t.setLetterSpacing(0.1f);
        c.drawText("#", col[0], y, t); c.drawText("TIME", col[1], y, t); c.drawText("SCREENSHOT", col[2], y, t); c.drawText("NOTE", col[3], y, t);
        t.setTextAlign(android.graphics.Paint.Align.RIGHT); c.drawText("AMOUNT", amtRight, y, t); t.setTextAlign(android.graphics.Paint.Align.LEFT);
        t.setLetterSpacing(0);
        y += 8; c.drawLine(M, y, W - M, y, line); y += 18;
        java.util.List<Object[]> shots = new java.util.ArrayList<>();
        for (int r = 0; r < rows.length(); r++) {
            if (y > H - 70) {
                doc.finishPage(page); pageNo++;
                page = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(W, H, pageNo).create());
                c = page.getCanvas(); y = 60;
            }
            org.json.JSONObject row = rows.getJSONObject(r);
            String proof = row.optString("proof", "");
            t.setTextSize(11.5f); t.setColor(0xFF15130F);
            c.drawText(String.valueOf(r + 1), col[0], y, t);
            c.drawText(row.optString("time"), col[1], y, t);
            t.setColor(proof.isEmpty() ? 0xFFAAA399 : 0xFF2E8B57);
            c.drawText(proof.isEmpty() ? "—" : "Attached (" + (shots.size() + 1) + ")", col[2], y, t);
            t.setColor(0xFF4A453C);
            c.drawText(ell(row.optString("note"), t, amtRight - col[3] - 90), col[3], y, t);
            t.setColor(0xFF15130F); t.setFakeBoldText(true); t.setTextAlign(android.graphics.Paint.Align.RIGHT);
            c.drawText(row.optString("amt"), amtRight, y, t);
            t.setFakeBoldText(false); t.setTextAlign(android.graphics.Paint.Align.LEFT);
            if (!proof.isEmpty()) shots.add(new Object[]{proof, (r + 1) + " · " + row.optString("time") + " · " + row.optString("amt")});
            y += 10; c.drawLine(M, y, W - M, y, line); y += 18;
        }
        y += 4;
        t.setTextSize(12); t.setFakeBoldText(true); t.setColor(0xFF15130F);
        c.drawText("Total", col[1], y, t);
        t.setTextAlign(android.graphics.Paint.Align.RIGHT); t.setColor(0xFFB8862B);
        c.drawText(d.optString("total"), amtRight, y, t);
        t.setTextAlign(android.graphics.Paint.Align.LEFT); t.setFakeBoldText(false);
        // screenshots: 3 per row
        if (!shots.isEmpty()) {
            final int gap = 14, cw = (W - 2 * M - 2 * gap) / 3, ch = (int) (cw * 2.0);
            int x = 0;
            y += 34;
            boolean titled = false;
            for (Object[] sh : shots) {
                File pf = proofFile((String) sh[0]);
                if (pf == null || !pf.exists()) continue;
                if (!titled || y + ch + 24 > H - 30) {
                    if (y + ch + 50 > H - 30) {
                        doc.finishPage(page); pageNo++;
                        page = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(W, H, pageNo).create());
                        c = page.getCanvas(); y = 50; x = 0;
                    }
                    if (!titled) {
                        t.setTextSize(9.5f); t.setColor(0xFF6B6559); t.setLetterSpacing(0.1f);
                        c.drawText("PAYMENT SCREENSHOTS", M, y, t); t.setLetterSpacing(0); y += 14; titled = true;
                    }
                }
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = 2;
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(pf.getAbsolutePath(), o);
                if (bmp == null) continue;
                float sc = Math.min(cw / (float) bmp.getWidth(), ch / (float) bmp.getHeight());
                int bw = (int) (bmp.getWidth() * sc), bh = (int) (bmp.getHeight() * sc);
                int left = M + x * (cw + gap);
                android.graphics.Rect dst = new android.graphics.Rect(left + (cw - bw) / 2, y, left + (cw - bw) / 2 + bw, y + bh);
                c.drawBitmap(bmp, null, dst, new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
                android.graphics.Paint fr = new android.graphics.Paint(); fr.setStyle(android.graphics.Paint.Style.STROKE); fr.setColor(0xFFDDD6C8);
                c.drawRect(dst, fr);
                bmp.recycle();
                t.setTextSize(9); t.setColor(0xFF4A453C);
                c.drawText(ell((String) sh[1], t, cw), left, y + ch + 13, t);
                x++;
                if (x == 3) { x = 0; y += ch + 26; }
            }
        }
        doc.finishPage(page);
        File dir = new File(getCacheDir(), "shared");
        dir.mkdirs();
        File f = new File(dir, d.optString("file", "payments.pdf").replaceAll("[^A-Za-z0-9._-]", "_"));
        try (FileOutputStream os = new FileOutputStream(f)) { doc.writeTo(os); }
        doc.close();
        return f;
    }

    private static String ell(String s, android.graphics.Paint p, float max) {
        if (s == null) return "";
        if (p.measureText(s) <= max) return s;
        while (s.length() > 1 && p.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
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
        if (pro != null) pro.refresh();   // a subscription may have started, renewed or ended
    }

    @Override
    protected void onDestroy() {
        if (pro != null) pro.end();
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

        /** "play" (Glass Calc on Google Play) or "nrrl" (NRRL Calc) */
        @JavascriptInterface
        public String edition() { return getString(R.string.edition); }

        /** Pro subscription state and plans as JSON */
        @JavascriptInterface
        public String proState() { return pro.state(); }

        @JavascriptInterface
        public void buyPro(String plan) { pro.buy(plan); }

        @JavascriptInterface
        public void restorePro() { runOnUiThread(() -> pro.refresh()); }

        @JavascriptInterface
        public void managePro() { runOnUiThread(() -> pro.manage()); }

        /** Pay: attach a payment screenshot. source = "camera" or "gallery"; label names the gallery copy */
        @JavascriptInterface
        public void proofPhoto(final String source, final String label) { runOnUiThread(() -> startProof(source, label)); }

        @JavascriptInterface
        public void deleteProof(String id) { File f = proofFile(id); if (f != null) f.delete(); }

        /** Pay: the payments record, also kept natively in case the page's storage is ever cleared */
        @JavascriptInterface
        public void saveLog(String json) { getSharedPreferences("pay", MODE_PRIVATE).edit().putString("log", json).apply(); }

        @JavascriptInterface
        public String loadLog() { return getSharedPreferences("pay", MODE_PRIVATE).getString("log", ""); }

        /** Pay: build the day's payment summary as a PDF and send it (to the QR holder's WhatsApp when a number is given) */
        @JavascriptInterface
        public void sharePdf(final String json) {
            new Thread(() -> {
                try {
                    File f = buildPdf(new org.json.JSONObject(json));
                    final String phone = new org.json.JSONObject(json).optString("phone", "");
                    final String text = new org.json.JSONObject(json).optString("text", "");
                    runOnUiThread(() -> sendFile(f, "application/pdf", text, phone));
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Couldn't make the PDF", Toast.LENGTH_SHORT).show());
                }
            }).start();
        }

        /** Pay: send a day's summary as text to WhatsApp or any app */
        @JavascriptInterface
        public void shareText(final String text) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, "Send payment summary"));
                } catch (Exception ignored) {}
            });
        }

        /** Pay: share a text file (the year's payments as CSV) */
        @JavascriptInterface
        public void shareFile(final String name, final String text, final String mime) {
            try {
                File dir = new File(getCacheDir(), "shared");
                dir.mkdirs();
                final File f = new File(dir, name.replaceAll("[^A-Za-z0-9._-]", "_"));
                try (FileOutputStream out = new FileOutputStream(f)) { out.write(text.getBytes("UTF-8")); }
                runOnUiThread(() -> {
                    try {
                        Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType(mime);
                        i.putExtra(Intent.EXTRA_STREAM, uri);
                        i.setClipData(ClipData.newRawUri(name, uri));
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, "Save or send"));
                    } catch (Exception e) { Toast.makeText(MainActivity.this, "Couldn't share the file", Toast.LENGTH_SHORT).show(); }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Couldn't share the file", Toast.LENGTH_SHORT).show());
            }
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
                        Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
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
