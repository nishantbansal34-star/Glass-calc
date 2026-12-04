package com.nishant.nrrlcalc;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

/**
 * Reads a photo of a (handwritten) receipt with Claude and returns the line amounts.
 * The photo goes straight from the phone to Anthropic's API with the user's own key;
 * nothing else is sent anywhere.
 */
final class ReceiptReader {

    static final String MODEL = "claude-sonnet-5-5";
    private static final int MAX_SIDE = 1568;   // Claude reads images up to about this size without downscaling

    private static final String PROMPT =
            "This is a photo of a shop bill or receipt from India, usually handwritten (a kachcha bill), " +
            "possibly in English, Hindi or a mix. Read every line item and report it with the report_receipt tool.\n" +
            "Rules:\n" +
            "- amount is the final money amount written for that line (what gets added up). If only quantity and rate " +
            "are written, amount = quantity x rate.\n" +
            "- If quantity and rate are written, also give qty and rate exactly as written.\n" +
            "- Do NOT include dates, bill numbers, phone numbers, GST numbers, page totals carried forward, subtotals " +
            "or the grand total as line items. Put the grand total written on the bill (if any) in written_total.\n" +
            "- A deduction, return, advance paid or discount line gets a negative amount.\n" +
            "- Indian number grouping (1,25,000) and '/-' after amounts are common. Read digits carefully: " +
            "1/7, 4/9, 5/6, 0/6 are often confused in handwriting.\n" +
            "- If you are not sure of a digit, give your best reading and set unsure to true. Never invent lines.\n" +
            "- label: the item name as written (short, transliterate Hindi to English letters), or empty if none.";

    interface Callback { void done(String json); }

    private ReceiptReader() {}

    /** Runs on a background thread; calls back with a JSON string for the page. */
    static void read(Context ctx, Uri image, String apiKey, Callback cb) {
        new Thread(() -> {
            JSONObject out = new JSONObject();
            try {
                String b64 = loadJpegBase64(ctx, image);
                JSONObject result = callClaude(apiKey, b64);
                out.put("state", "done");
                out.put("result", result);
            } catch (ScanError e) {
                put(out, "state", "error");
                put(out, "error", e.getMessage());
                put(out, "code", e.code);
            } catch (UnknownHostException e) {
                put(out, "state", "error");
                put(out, "error", "No internet. Connect and try again.");
                put(out, "code", "offline");
            } catch (java.net.SocketTimeoutException e) {
                put(out, "state", "error");
                put(out, "error", "The connection timed out. Try again.");
                put(out, "code", "offline");
            } catch (Throwable e) {
                put(out, "state", "error");
                put(out, "error", "Couldn't read the receipt (" + e.getClass().getSimpleName() + ").");
                put(out, "code", "other");
            }
            cb.done(out.toString());
        }, "receipt-reader").start();
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (Exception ignored) {}
    }

    static final class ScanError extends Exception {
        final String code;
        ScanError(String code, String msg) { super(msg); this.code = code; }
    }

    /* ---------- photo: upright, at most MAX_SIDE, JPEG ---------- */

    private static String loadJpegBase64(Context ctx, Uri uri) throws Exception {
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
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 86, jpg);
        bmp.recycle();
        return Base64.encodeToString(jpg.toByteArray(), Base64.NO_WRAP);
    }

    /* ---------- Claude Messages API with a forced tool, so the answer is always clean JSON ---------- */

    private static JSONObject callClaude(String apiKey, String b64) throws Exception {
        JSONObject num = new JSONObject().put("type", new JSONArray().put("number").put("null"));
        JSONObject line = new JSONObject()
                .put("type", "object")
                .put("properties", new JSONObject()
                        .put("label", new JSONObject().put("type", "string"))
                        .put("qty", num)
                        .put("rate", num)
                        .put("amount", new JSONObject().put("type", "number"))
                        .put("unsure", new JSONObject().put("type", "boolean")))
                .put("required", new JSONArray().put("label").put("amount").put("unsure"));
        JSONObject schema = new JSONObject()
                .put("type", "object")
                .put("properties", new JSONObject()
                        .put("lines", new JSONObject().put("type", "array").put("items", line))
                        .put("written_total", num)
                        .put("note", new JSONObject().put("type", "string")
                                .put("description", "Anything the user should know, e.g. a cut-off or unreadable part. Empty if nothing.")))
                .put("required", new JSONArray().put("lines").put("written_total"));
        JSONObject tool = new JSONObject()
                .put("name", "report_receipt")
                .put("description", "Report the line items and the written grand total read from the receipt photo.")
                .put("input_schema", schema);

        JSONObject body = new JSONObject()
                .put("model", MODEL)
                .put("max_tokens", 4000)
                .put("tools", new JSONArray().put(tool))
                .put("tool_choice", new JSONObject().put("type", "tool").put("name", "report_receipt"))
                .put("messages", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("content", new JSONArray()
                                .put(new JSONObject().put("type", "image").put("source", new JSONObject()
                                        .put("type", "base64").put("media_type", "image/jpeg").put("data", b64)))
                                .put(new JSONObject().put("type", "text").put("text", PROMPT)))));

        HttpURLConnection c = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(90000);
        c.setDoOutput(true);
        c.setRequestProperty("content-type", "application/json");
        c.setRequestProperty("x-api-key", apiKey);
        c.setRequestProperty("anthropic-version", "2023-06-01");
        try (OutputStream os = c.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = c.getResponseCode();
        String text = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();

        if (code >= 400) {
            String msg = "";
            try { msg = new JSONObject(text).getJSONObject("error").optString("message", ""); } catch (Exception ignored) {}
            String low = msg.toLowerCase();
            if (code == 401 || code == 403) throw new ScanError("key", "Your API key wasn't accepted. Check it in the scanner settings.");
            if (low.contains("credit")) throw new ScanError("credit", "Your Anthropic account is out of credit. Add credit at console.anthropic.com.");
            if (code == 429) throw new ScanError("busy", "Too many scans at once. Wait a minute and try again.");
            if (code == 529 || code >= 500) throw new ScanError("busy", "Claude is busy right now. Try again in a moment.");
            if (code == 404 || low.contains("model")) throw new ScanError("model", "The reading model isn't available on your account (" + msg + ").");
            throw new ScanError("other", msg.isEmpty() ? "Couldn't read the receipt (error " + code + ")." : msg);
        }

        JSONArray content = new JSONObject(text).getJSONArray("content");
        for (int i = 0; i < content.length(); i++) {
            JSONObject block = content.getJSONObject(i);
            if ("tool_use".equals(block.optString("type"))) return block.getJSONObject("input");
        }
        throw new ScanError("other", "Claude didn't return the receipt lines. Try a clearer photo.");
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
