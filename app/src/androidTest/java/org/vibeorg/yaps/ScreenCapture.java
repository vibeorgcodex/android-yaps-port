package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class ScreenCapture {
    static String save(Instrumentation runner, String scope, String name) throws IOException {
        SystemClock.sleep(400);
        Bitmap frame = runner.getUiAutomation().takeScreenshot();
        File file = new File(runner.getTargetContext().getExternalFilesDir(null), "qa-" + scope + "-" + name + ".png");
        if (frame == null) throw new IOException("Missing window " + name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (!frame.compress(Bitmap.CompressFormat.PNG,100,out)) throw new IOException("Save failed");
        } finally { frame.recycle(); }
        return "QA_SCREEN_" + name + "=" + file.getAbsolutePath();
    }

    private ScreenCapture() {}
}
