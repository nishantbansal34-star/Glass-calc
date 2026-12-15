package com.nishant.nrrlcalc;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

/**
 * Reads receipt photos, two free ways:
 *  - on the phone with Google ML Kit (offline, no key): returns the words and where they sit,
 *    and the page works out the line amounts;
 *  - with Gemini (Google's free API key), when the user asks for a better read.
 */
final class ReceiptReader {

    private static final int MAX_SIDE = 2048;

    /** Fast mode: smaller photo, Flash-Lite first, almost no thinking, no item names. Quicker, a bit less careful. */
    static volatile boolean fast = false;

    interface Callback { void done(String json); }

    private ReceiptReader() {}

    static File lastPhoto(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "scans");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "last.jpg");
    }

    static final class ScanError extends Exception {
        final String code;
        ScanError(String code, String msg) { super(msg); this.code = code; }
    }

    private static String error(Throwable e) {
        JSONObject o = new JSONObject();
        try {
            o.put("state", "error");
            if (e instanceof ScanError) { o.put("error", e.getMessage()); o.put("code", ((ScanError) e).code); }
            else if (e instanceof UnknownHostException) { o.put("error", "No internet. Connect and try again, or use the on-phone reading."); o.put("code", "offline"); }
            else if (e instanceof java.net.SocketTimeoutException) { o.put("error", "The connection timed out. Try again."); o.put("code", "offline"); }
            else { o.put("error", "Couldn't read the receipt (" + e.getClass().getSimpleName() + ")."); o.put("code", "other"); }
        } catch (Exception ignored) {}
        return o.toString();
    }

    /* ---------- 1. photo: upright, at most MAX_SIDE, saved as the last scan ---------- */

    static Bitmap prepare(Context ctx, Uri uri) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new ScanError("image", "That file isn't a photo the app can open.");
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) throw new ScanError("image", "That file isn't a photo the app can open.");
        int rotate = 0;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            int o = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90) rotate = 90;
            else if (o == ExifInterface.ORIENTATION_ROTATE_180) rotate = 180;
            else if (o == ExifInterface.ORIENTATION_ROTATE_270) rotate = 270;
        } catch (Exception ignored) {}
        float scale = Math.min(1f, MAX_SIDE / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
        if (rotate != 0 || scale < 1f) {
            Matrix m = new Matrix();
            m.postScale(scale, scale);
            m.postRotate(rotate);
            Bitmap t = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (t != bmp) bmp.recycle();
            bmp = t;
        }
        try (OutputStream os = new FileOutputStream(lastPhoto(ctx))) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, os);
        }
        return bmp;
    }

    /* ---------- 2a. on the phone: ML Kit text recognition ---------- */

    static void readOnPhone(Context ctx, Uri uri, Callback cb) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            final Bitmap bmp;
            try { bmp = prepare(ctx, uri); }
            catch (Throwable e) { cb.done(error(e)); return; }
            main.post(() -> {
                TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
                rec.process(InputImage.fromBitmap(bmp, 0))
                        .addOnSuccessListener(text -> {
                            cb.done(wordsJson(text, bmp.getWidth(), bmp.getHeight()));
                            rec.close();
                            bmp.recycle();
                        })
                        .addOnFailureListener(e -> {
                            cb.done(error(new ScanError("other", "The phone couldn't read this photo. Try a clearer one, or read with Gemini.")));
                            rec.close();
                            bmp.recycle();
                        });
            });
        }, "receipt-prepare").start();
    }

    /**
     * Gemini and the phone read the same photo at the same time. Gemini's answer wins; if Gemini fails
     * (offline, quota, timeout) the phone's reading is sent instead, with Gemini's error attached.
     */
    static void readBoth(Context ctx, Uri uri, String key, String knownModel,
                         java.util.function.Consumer<String> saveModel, Callback cb) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            final Bitmap bmp;
            try { bmp = prepare(ctx, uri); }
            catch (Throwable e) { cb.done(error(e)); return; }
            final Object lock = new Object();
            final String[] phone = {null}, gem = {null};
            final boolean[] sent = {false};
            final Runnable settle = () -> {
                String out = null;
                synchronized (lock) {
                    if (sent[0] || gem[0] == null) return;
                    if (!gem[0].contains("\"state\":\"error\"")) out = gem[0];
                    else if (phone[0] != null) {
                        try {
                            JSONObject err = new JSONObject(gem[0]);
                            JSONObject ph = new JSONObject(phone[0]);
                            if (ph.optString("state").equals("ocr")) {
                                ph.put("geminiError", err.optString("error"));
                                ph.put("geminiCode", err.optString("code"));
                                out = ph.toString();
                            } else out = gem[0];
                        } catch (Exception ex) { out = gem[0]; }
                    }
                    if (out == null) return;
                    sent[0] = true;
                }
                cb.done(out);
            };
            readWithGemini(ctx, key, knownModel, saveModel, json -> { synchronized (lock) { gem[0] = json; } settle.run(); });
            main.post(() -> {
                TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
                rec.process(InputImage.fromBitmap(bmp, 0))
                        .addOnSuccessListener(text -> {
                            String j = wordsJson(text, bmp.getWidth(), bmp.getHeight());
                            rec.close(); bmp.recycle();
                            synchronized (lock) { phone[0] = j; } settle.run();
                        })
                        .addOnFailureListener(e -> {
                            rec.close(); bmp.recycle();
                            synchronized (lock) { phone[0] = error(new ScanError("other", "The phone couldn't read this photo either.")); }
                            settle.run();
                        });
            });
        }, "receipt-both").start();
    }

    /** Every word with its box, confidence and the slant of its line; the page groups them into rows. */
    static String wordsJson(Text text, int w, int h) {
        JSONObject out = new JSONObject();
        try {
            JSONArray words = new JSONArray();
            for (Text.TextBlock b : text.getTextBlocks()) {
                for (Text.Line l : b.getLines()) {
                    float angle = 0f;
                    try { angle = l.getAngle(); } catch (Throwable ignored) {}
                    for (Text.Element e : l.getElements()) {
                        Rect r = e.getBoundingBox();
                        if (r == null) continue;
                        float conf = -1f;
                        try { conf = e.getConfidence(); } catch (Throwable ignored) {}
                        words.put(new JSONObject()
                                .put("t", e.getText())
                                .put("x", r.left).put("y", r.top).put("w", r.width()).put("h", r.height())
                                .put("c", conf).put("a", angle));
                    }
                }
            }
            out.put("state", "ocr");
            out.put("w", w);
            out.put("h", h);
            out.put("words", words);
        } catch (Exception e) {
            return error(e);
        }
        return out.toString();
    }

    /* ---------- 2b. Gemini, free API key from Google AI Studio ---------- */

    private static final String PROMPT =
            "This is a photo of a shop bill / rough estimate from India, usually handwritten, possibly in English, " +
            "Hindi or a mix. A common layout is a printed table with columns  #  |  PARTICULARS  |  QTY  |  RATE  |  AMOUNT, " +
            "where the # column has PRINTED row numbers 1, 2, 3... (these are NOT quantities or amounts, ignore them), and " +
            "some rows have no item name (the item continues from the row above). The grand total is usually handwritten " +
            "at the END, below the last item, in the AMOUNT column (often boxed or underlined, with no label), or on the " +
            "printed TOTAL line.\n" +
            "Reply with JSON only, in exactly this shape:\n" +
            "{\"lines\":[{\"label\":string,\"qty\":number|null,\"rate\":number|null,\"amount\":number|null,\"unsure\":boolean}]," +
            "\"written_total\":number|null,\"note\":string}\n" +
            "Rules:\n" +
            "- One entry per item row, top to bottom. qty and rate exactly as written in the QTY and RATE columns; " +
            "amount exactly as written in the AMOUNT column (null if that cell is empty). Do NOT correct the bill's " +
            "arithmetic: if amount differs from qty x rate, report both as written.\n" +
            "- Do NOT put the grand total, subtotals, carried-forward amounts, dates, bill numbers or phone numbers in lines. " +
            "Put the grand total (the last, largest figure at the end) in written_total.\n" +
            "- A deduction, return, advance paid or discount row gets a negative amount.\n" +
            "- Read digits carefully: handwritten 1/7, 4/9, 5/6, 0/6, 2/7 are often confused. Use qty x rate = amount to " +
            "check your reading of each row. If you are still not sure of a digit, give your best reading and set unsure " +
            "to true. Never invent rows.\n" +
            "- label: item name as written, short, Hindi transliterated to English letters, or \"\" if the row has none.\n" +
            "- note: anything the user should know (cut-off or unreadable part), or \"\".";

    static void readWithGemini(Context ctx, String key, String knownModel, java.util.function.Consumer<String> saveModel, Callback cb) {
        new Thread(() -> {
            try {
                File f = lastPhoto(ctx);
                if (!f.exists()) throw new ScanError("image", "Scan a receipt first.");
                byte[] jpg = forUpload(f);
                String b64 = Base64.encodeToString(jpg, Base64.NO_WRAP);

                java.util.List<String> models = new java.util.ArrayList<>();
                if (knownModel != null && !knownModel.isEmpty()) models.add(knownModel);
                for (String m : pickModels(key)) if (!models.contains(m)) models.add(m);
                if (models.isEmpty()) throw new ScanError("model", "No free Gemini model is available for this key.");

                ScanError last = null;
                int timeouts = 0;
                for (String model : models) {
                    try {
                        JSONObject result;
                        try { result = generate(key, model, b64); }
                        catch (java.net.SocketTimeoutException t) {
                            // slow network or a slow model: try the next (faster) model, but give up after two timeouts
                            if (++timeouts >= 2) throw t;
                            throw new ScanError("busy", "The connection timed out. Try again.");
                        }
                        saveModel.accept(model);
                        JSONObject out = new JSONObject().put("state", "done").put("engine", "gemini").put("result", result);
                        cb.done(out.toString());
                        return;
                    } catch (ScanError e) {
                        last = e;
                        // try the next model when this one is out of free quota or gone; stop on a bad key
                        if (!"busy".equals(e.code) && !"model".equals(e.code)) throw e;
                    }
                }
                throw last;
            } catch (Throwable e) {
                cb.done(error(e));
            }
        }, "receipt-gemini").start();
    }

    /** The scan as a smaller JPEG for Gemini (1600 px is plenty for a bill and uploads faster on mobile data). */
    private static byte[] forUpload(File f) throws Exception {
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (b == null) return java.nio.file.Files.readAllBytes(f.toPath());
        float s = Math.min(1f, (fast ? 1100f : 1600f) / Math.max(b.getWidth(), b.getHeight()));
        if (s < 1f) { Bitmap t = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true); if (t != b) b.recycle(); b = t; }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, fast ? 80 : 85, out);
        b.recycle();
        return out.toByteArray();
    }

    /** Free-tier vision models on this key, best first: newest Flash, then Flash-Lite. */
    private static java.util.List<String> pickModels(String key) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("x-goog-api-key", key);
        int code = c.getResponseCode();
        String text = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code == 400 || code == 401 || code == 403) throw new ScanError("key", "Your Gemini key wasn't accepted. Check it in the scanner settings.");
        if (code >= 400) throw new ScanError("busy", "Gemini isn't answering right now. Try again in a moment.");

        java.util.List<String[]> found = new java.util.ArrayList<>();  // {name, rank}
        JSONArray arr = new JSONObject(text).optJSONArray("models");
        if (arr != null) for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.getJSONObject(i);
            String name = m.optString("name", "").replace("models/", "");
            JSONArray methods = m.optJSONArray("supportedGenerationMethods");
            if (methods == null || !methods.toString().contains("generateContent")) continue;
            String n = name.toLowerCase();
            if (!n.startsWith("gemini-") || !n.contains("flash")) continue;
            if (n.matches(".*(image|tts|audio|live|embedding|thinking-exp|robotics|computer).*")) continue;
            double ver = 0;
            java.util.regex.Matcher vm = java.util.regex.Pattern.compile("gemini-(\\d+(?:\\.\\d+)?)").matcher(n);
            if (vm.find()) ver = Double.parseDouble(vm.group(1));
            else if (n.contains("latest")) ver = 99;
            double rank = ver * 10 + (n.contains("lite") ? 0 : 5) - (n.contains("preview") || n.contains("exp") ? 2 : 0);
            found.add(new String[]{name, String.valueOf(rank)});
        }
        found.sort((a, b) -> Double.compare(Double.parseDouble(b[1]), Double.parseDouble(a[1])));
        if (fast) {   // Flash-Lite answers quickest: newest Lite first, then the rest in the same order
            java.util.List<String[]> lite = new java.util.ArrayList<>(), rest = new java.util.ArrayList<>();
            for (String[] f : found) (f[0].contains("lite") ? lite : rest).add(f);
            found.clear(); found.addAll(lite); found.addAll(rest);
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String[] f : found) { if (out.size() < 4) out.add(f[0]); }
        // make sure a Flash-Lite model is in the list as a fallback (bigger free daily quota)
        for (String[] f : found) if (f[0].contains("lite") && !out.contains(f[0])) { out.add(f[0]); break; }
        return out;
    }

    private static JSONObject generate(String key, String model, String b64) throws Exception {
        try { return generate(key, model, b64, true); }
        catch (ScanError e) {
            if (!"thinking".equals(e.code)) throw e;
            return generate(key, model, b64, false);
        }
    }

    /** Light thinking: enough to check qty x rate on each line, without the long default think. */
    private static JSONObject thinking(String model) throws Exception {
        String n = model.toLowerCase();
        if (n.startsWith("gemini-2.5")) return new JSONObject().put("thinkingBudget", (fast || n.contains("lite")) ? 0 : 512);
        if (n.startsWith("gemini-2")) return null;                       // 2.0 models don't think
        return new JSONObject().put("thinkingLevel", fast ? "minimal" : "low");   // Gemini 3 and newer
    }

    private static JSONObject generate(String key, String model, String b64, boolean light) throws Exception {
        JSONObject gen = new JSONObject().put("responseMimeType", "application/json").put("temperature", 0);
        JSONObject th = light ? thinking(model) : null;
        if (th != null) gen.put("thinkingConfig", th);
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("parts", new JSONArray()
                                .put(new JSONObject().put("inline_data", new JSONObject()
                                        .put("mime_type", "image/jpeg").put("data", b64)))
                                .put(new JSONObject().put("text", fast ? PROMPT +
                                        "\nFAST MODE: only the numbers matter. Set every label to \"\" and note to \"\"." : PROMPT)))))
                .put("generationConfig", gen);
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(75000);
        c.setDoOutput(true);
        c.setRequestProperty("content-type", "application/json");
        c.setRequestProperty("x-goog-api-key", key);
        try (OutputStream os = c.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = c.getResponseCode();
        String text = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        if (code >= 400) {
            String msg = "";
            try { msg = new JSONObject(text).getJSONObject("error").optString("message", ""); } catch (Exception ignored) {}
            if (light && code == 400 && msg.toLowerCase().contains("think")) throw new ScanError("thinking", msg);
            if (code == 401 || code == 403 || msg.toLowerCase().contains("api key")) throw new ScanError("key", "Your Gemini key wasn't accepted. Check it in the scanner settings.");
            if (code == 429) throw new ScanError("busy", "Today's free Gemini scans are used up. Use the on-phone reading, or try again tomorrow.");
            if (code == 404) throw new ScanError("model", "That Gemini model isn't available.");
            if (code >= 500) throw new ScanError("busy", "Gemini is busy right now. Try again in a moment.");
            throw new ScanError("other", msg.isEmpty() ? "Gemini couldn't read it (error " + code + ")." : msg);
        }
        JSONObject res = new JSONObject(text);
        JSONArray cands = res.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) throw new ScanError("other", "Gemini didn't return anything. Try a clearer photo.");
        JSONArray parts = cands.getJSONObject(0).getJSONObject("content").getJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) sb.append(parts.getJSONObject(i).optString("text", ""));
        String s = sb.toString().trim();
        int a = s.indexOf('{'), b = s.lastIndexOf('}');
        if (a < 0 || b <= a) throw new ScanError("other", "Gemini's answer couldn't be read. Try again.");
        return new JSONObject(s.substring(a, b + 1));
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        try (InputStream s = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }
}
