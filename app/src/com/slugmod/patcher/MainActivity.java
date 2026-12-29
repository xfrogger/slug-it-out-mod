package com.slugmod.patcher;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.security.keystore.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import javax.security.auth.x500.X500Principal;

public class MainActivity extends Activity {
    // shortcut: the work lives in this screen, so closing the app stops it; use a foreground service if people need it in the background
    private static MainActivity shown;
    private static final long NEEDED = 1700L << 20;
    private RadioButton coins; private RadioGroup version; private Button pick; private ProgressBar bar; private TextView status;

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s); shown = this;
        int m = (int) (24 * getResources().getDisplayMetrics().density);
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(m, m, m, m);
        text(l, "Choose your own copy of Slugterra: Slug It Out! 2.9.3 (APK, about 373 MB). This app adds the mod and installs the result. No computer needed.\n\nThe game is not included.", 16);
        version = new RadioGroup(this); RadioButton normal = new RadioButton(this); normal.setText("Normal coins"); normal.setId(View.generateViewId());
        coins = new RadioButton(this); coins.setText("Infinite coins"); coins.setId(View.generateViewId()); version.addView(normal); version.addView(coins); version.check(normal.getId()); version.setPadding(0, m, 0, m / 2); l.addView(version);
        pick = new Button(this); pick.setText("Choose the game APK"); pick.setOnClickListener(v -> choose()); l.addView(pick);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); bar.setVisibility(View.INVISIBLE); bar.setPadding(0, m, 0, 0); l.addView(bar);
        status = text(l, "", 16); status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ScrollView sc = new ScrollView(this); sc.setFitsSystemWindows(true); sc.addView(l); setContentView(sc);
        clean();
        if (Build.SUPPORTED_32_BIT_ABIS.length == 0) { version.setVisibility(View.GONE); pick.setEnabled(false); status.setText("This device only runs 64-bit apps. The game is 32-bit, so it cannot run here."); }
    }
    @Override protected void onDestroy() { if (shown == this) shown = null; super.onDestroy(); }
    private TextView text(LinearLayout l, String t, int sp) { TextView v = new TextView(this); v.setText(t); v.setTextSize(sp); l.addView(v); return v; }
    private File file(String n) { return new File(getFilesDir(), n); }
    private void clean() { for (String n : new String[]{"game.apk", "raw.apk", "mod.apk"}) file(n).delete(); }

    private void choose() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            status.setText("Allow this app to install apps, then come back and press the button again.");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); return;
        }
        if (getFilesDir().getUsableSpace() < NEEDED) { status.setText("Not enough free space: 1.7 GB are needed while the mod is being applied."); return; }
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1);
    }
    @Override protected void onActivityResult(int q, int r, Intent i) {
        if (r != RESULT_OK || i == null || i.getData() == null) return;
        boolean c = coins.isChecked(); Uri u = i.getData(); busy(true); new Thread(() -> work(u, c)).start();
    }
    private void busy(boolean on) {
        pick.setEnabled(!on); for (int i = 0; i < 2; i++) version.getChildAt(i).setEnabled(!on); bar.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private String step = ""; private int percent = -1;
    private void progress(String s, int p) { if (s.equals(step) && p == percent) return; step = s; percent = p; runOnUiThread(() -> { bar.setIndeterminate(p < 0); if (p >= 0) bar.setProgress(p); status.setText(s + "… Keep this screen open."); }); }
    private void finish(String s) { runOnUiThread(() -> { busy(false); status.setText(s); }); }

    private void work(Uri u, boolean c) {
        try {
            File game = file("game.apk"), raw = file("raw.apk"), mod = file("mod.apk"); long size = -1;
            try (AssetFileDescriptor f = getContentResolver().openAssetFileDescriptor(u, "r")) { size = f.getLength(); }
            try (InputStream in = getContentResolver().openInputStream(u)) { Patcher.copyChecked(in, size, game, this::progress); }
            Patcher.patch(game, raw, c, Patcher.read(getAssets().open("classes.dex")), Patcher.read(getAssets().open("libslugbridge.so")), this::progress); game.delete();
            progress("Signing", -1); KeyStore.PrivateKeyEntry k = key(); Patcher.sign(raw, mod, k.getPrivateKey(), (X509Certificate) k.getCertificate()); raw.delete();
            progress("Preparing the installation", -1); install(mod, c ? Patcher.COINS : Patcher.NORMAL);
        } catch (Patcher.BadApk e) { finish(e.getMessage()); }
        catch (Throwable e) { android.util.Log.e("SlugPatcher", "failed", e); finish("Something went wrong: " + e); }
        finally { clean(); }
    }
    /** Created on this device and never leaves it; updates of the modded game need the same key. */
    private static KeyStore.PrivateKeyEntry key() throws Exception {
        KeyStore s = KeyStore.getInstance("AndroidKeyStore"); s.load(null);
        if (!s.containsAlias("mod")) {
            Calendar end = Calendar.getInstance(); end.add(Calendar.YEAR, 27);
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder("mod", KeyProperties.PURPOSE_SIGN).setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256).setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(new X500Principal("CN=SlugItOutMod")).setCertificateSerialNumber(BigInteger.ONE).setCertificateNotAfter(end.getTime()).build());
            g.generateKeyPair();
        }
        return (KeyStore.PrivateKeyEntry) s.getEntry("mod", null);
    }
    private void install(File apk, String pkg) throws IOException {
        PackageInstaller pi = getPackageManager().getPackageInstaller(); PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL); p.setAppPackageName(pkg); p.setSize(apk.length());
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream o = s.openWrite("mod.apk", 0, apk.length())) { byte[] b = new byte[1 << 20]; for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n); s.fsync(o); }
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(this, id, new Intent(this, Result.class), fl).getIntentSender());
        } catch (IOException | RuntimeException e) { pi.abandonSession(id); throw e; }
    }
    public static class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            MainActivity a = shown; if (a == null) return;
            int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) { a.status.setText("Confirm the installation."); a.startActivity(i.<Intent>getParcelableExtra(Intent.EXTRA_INTENT)); return; }
            a.finish(s == PackageInstaller.STATUS_SUCCESS ? "Done! \"Slug it Out!\" is installed: you can open it from your apps." : s == PackageInstaller.STATUS_FAILURE_ABORTED ? "Installation cancelled."
                : s == PackageInstaller.STATUS_FAILURE_CONFLICT ? "A copy of this version made elsewhere is already installed. Android cannot update it. Uninstalling it also deletes its save."
                : "Android refused the installation: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        }
    }
}
