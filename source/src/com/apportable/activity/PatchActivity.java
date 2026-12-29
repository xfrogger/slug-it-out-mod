package com.apportable.activity;

import android.os.Build;
import android.os.Bundle;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;

public class PatchActivity extends VerdeActivity {
    static final String TAG = "SLUGPATCH";
    private static final int FONT_FD = 200;
    private Pad pad;

    @Override protected void onCreate(Bundle state) {
        exposeArmeabi();
        openFontConfig();
        super.onCreate(state);
        pad = new Pad(this);
    }

    @Override protected void onResume() { super.onResume(); if (pad != null) pad.resume(); }

    @Override protected void onPause() { if (pad != null) pad.pause(); super.onPause(); }

    // The game looks for lib/armeabi only if the device reports that ABI; the libraries run on armeabi-v7a anyway.
    private static void exposeArmeabi() {
        if ("armeabi".equals(Build.CPU_ABI2)) return;
        try {
            Field f = Build.class.getDeclaredField("CPU_ABI2");
            f.setAccessible(true);
            f.set(null, "armeabi");
        } catch (Exception e) {
            Log.e(TAG, "abi", e);
        }
    }

    // libCoreGraphics reads /proc/self/fd/200 instead of /sdcard: no storage permission needed.
    private void openFontConfig() {
        File f = new File(getFilesDir(), "system_fonts.xml");
        try (InputStream in = getAssets().open("system_fonts.xml"); FileOutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            out.flush();
            FileDescriptor fd = Os.open(f.getPath(), OsConstants.O_RDONLY, 0);
            Os.dup2(fd, FONT_FD);
            Os.close(fd);
        } catch (Exception e) {
            Log.e(TAG, "font config", e);
        }
    }
}
