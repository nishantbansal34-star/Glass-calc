package com.nishant.nrrlcalc;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Runs the app's on-phone receipt reading (same photo preparation, same ML Kit model)
 * on every bill in test-bills/ (packed into the test app's assets), and writes what it read
 * to files/ocr/<name>.json in the app's private storage (read back with adb run-as). Used to tune the bill parser against real bills without putting them in the repo.
 */
@RunWith(AndroidJUnit4.class)
public class OcrDumpTest {
    @Test
    public void dumpWords() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.res.AssetManager am = InstrumentationRegistry.getInstrumentation().getContext().getAssets();
        File dir = new File(ctx.getFilesDir(), "ocr");
        dir.mkdirs();
        TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        for (String name : am.list("")) {
            if (!name.toLowerCase().endsWith(".jpg")) continue;
            File f = new File(dir, name);
            try (java.io.InputStream in = am.open(name); FileOutputStream os = new FileOutputStream(f)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            Bitmap bmp = ReceiptReader.prepare(ctx, Uri.fromFile(f));
            Text text = Tasks.await(rec.process(InputImage.fromBitmap(bmp, 0)));
            String json = ReceiptReader.wordsJson(text, bmp.getWidth(), bmp.getHeight());
            try (FileOutputStream os = new FileOutputStream(new File(dir, f.getName() + ".json"))) {
                os.write(json.getBytes(StandardCharsets.UTF_8));
            }
            bmp.recycle();
        }
        rec.close();
    }
}
