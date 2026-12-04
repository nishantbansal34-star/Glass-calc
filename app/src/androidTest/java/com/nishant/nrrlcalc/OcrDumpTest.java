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
 * on every .jpg in the app's external files dir "ocr/", and writes what it read to a .json
 * beside it. Used to tune the bill parser against real bills without putting them in the repo.
 */
@RunWith(AndroidJUnit4.class)
public class OcrDumpTest {
    @Test
    public void dumpWords() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File dir = ctx.getExternalFilesDir("ocr");
        File[] imgs = dir == null ? null : dir.listFiles((d, n) -> n.toLowerCase().endsWith(".jpg"));
        if (imgs == null) return;
        TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        for (File f : imgs) {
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
