package com.slugmod.patcher;

import com.android.apksig.ApkSigner;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.zip.*;

/** Same edits as patch.py, in plain Java so they run on the phone and in the desktop test. Every edit keeps the file length. */
public final class Patcher {
    public interface Progress { void at(String step, int percent); }
    public static final class BadApk extends IOException { BadApk(String m) { super(m); } }

    static final String SHA256 = "399203245dec22831c74ae558785a04415c62c0ccd93891063164edbe88f4b0b", PKG = "com.nerdcorps.slugitout";
    static final String NORMAL = "com.nerdcorps.slugbase1", COINS = "com.nerdcorps.slugsoldi";

    /** Knows where the next entry starts, so uncompressed data can begin at a multiple of 4, as zipalign does. */
    private static final class Counter extends BufferedOutputStream {
        long at;
        Counter(File f) throws IOException { super(new FileOutputStream(f), 1 << 20); }
        @Override public synchronized void write(int b) throws IOException { super.write(b); at++; }
        @Override public synchronized void write(byte[] b, int o, int n) throws IOException { super.write(b, o, n); at += n; }
        /** Android alignment field (0xD935): the multiple, then padding. The zip header takes 30 bytes plus the name. */
        byte[] pad(String name) {
            byte[] e = new byte[6 + (int) (-(at + 36 + name.getBytes(StandardCharsets.UTF_8).length) & 3)];
            e[0] = 0x35; e[1] = (byte) 0xD9; e[2] = (byte) (e.length - 4); e[4] = 4; return e;
        }
    }

    /** Copies the chosen file and accepts only the supported game version. */
    public static void copyChecked(InputStream in, long size, File to, Progress p) throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256"); byte[] b = new byte[1 << 20]; long done = 0;
        try (OutputStream o = new FileOutputStream(to)) {
            for (int n; (n = in.read(b)) > 0; ) { h.update(b, 0, n); o.write(b, 0, n); done += n; p.at("Reading the game", size > 0 ? (int) (done * 100 / size) : 0); }
        }
        StringBuilder s = new StringBuilder(); for (byte x : h.digest()) s.append(String.format("%02x", x));
        if (!s.toString().equals(SHA256)) throw new BadApk("This is not the supported game file. You need Slugterra: Slug It Out! 2.9.3 with the game data inside (about 373 MB).");
    }

    public static void patch(File src, File out, boolean coins, byte[] dex, byte[] bridge, Progress p) throws IOException {
        String pkg = coins ? COINS : NORMAL;
        Set<String> left = new HashSet<>(Arrays.asList("AndroidManifest.xml", "resources.arsc", "lib/armeabi/libSystem.so", "lib/armeabi/libApplication.so", "lib/armeabi/libCoreGraphics.so"));
        try (ZipFile z = new ZipFile(src); Counter to = new Counter(out); ZipOutputStream o = new ZipOutputStream(to)) {
            o.setLevel(Deflater.BEST_SPEED);
            long total = src.length(), done = 0; byte[] b = new byte[1 << 20];
            for (Enumeration<? extends ZipEntry> all = z.entries(); all.hasMoreElements(); ) {
                ZipEntry i = all.nextElement(); String n = i.getName();
                p.at("Applying the mod", (int) (done * 100 / total)); done += i.getCompressedSize();
                if (n.startsWith("META-INF/") && (n.endsWith(".SF") || n.endsWith(".RSA") || n.endsWith("MANIFEST.MF"))) continue;
                boolean lib = n.startsWith("lib/");
                if (!lib && !left.contains(n)) {
                    ZipEntry e = new ZipEntry(n); e.setTime(Math.max(i.getTime(), 315705600000L)); // January 1st 1980 would add a time field that breaks the alignment
                    e.setMethod(i.getMethod());
                    if (i.getMethod() == ZipEntry.STORED) { e.setSize(i.getSize()); e.setCompressedSize(i.getSize()); e.setCrc(i.getCrc()); e.setExtra(to.pad(n)); }
                    o.putNextEntry(e); try (InputStream r = z.getInputStream(i)) { for (int k; (k = r.read(b)) > 0; ) o.write(b, 0, k); } o.closeEntry(); continue;
                }
                byte[] d = read(z.getInputStream(i));
                switch (n) {
                    case "AndroidManifest.xml": manifest(d, pkg); break;
                    case "resources.arsc": rename(d, PKG, pkg); break;
                    case "lib/armeabi/libSystem.so": libSystem(d); break;
                    case "lib/armeabi/libApplication.so": application(d, coins); break;
                    case "lib/armeabi/libCoreGraphics.so": check(replace(d, "/sdcard/system_fonts.xml\0".getBytes(), Arrays.copyOf("/proc/self/fd/200".getBytes(), 25)) == 1, n); break;
                }
                left.remove(n);
                // from targetSdk 23 "libicu.so" resolves to the system one first (Android 12+): the other libraries use the copy libicv.so
                if (lib) replace(d, "\0libicu.so\0".getBytes(), "\0libicv.so\0".getBytes());
                List<String> names = new ArrayList<>(); names.add(n);
                // the game reads lib/armeabi; some phones install only if armeabi-v7a exists (same code)
                if (n.startsWith("lib/armeabi/")) names.add(n.replace("lib/armeabi/", "lib/armeabi-v7a/"));
                if (n.equals("lib/armeabi/libicu.so")) for (String x : new ArrayList<>(names)) names.add(x.replace("libicu", "libicv"));
                for (String x : names) add(to, o, x, d, i.getMethod());
            }
            check(left.isEmpty(), left.toString());
            add(to, o, "classes2.dex", dex, ZipEntry.DEFLATED);
            for (String abi : new String[]{"armeabi", "armeabi-v7a"}) add(to, o, "lib/" + abi + "/libslugbridge.so", bridge, ZipEntry.DEFLATED);
        }
    }

    /** apksig keeps the alignment made above. */
    public static void sign(File in, File out, PrivateKey key, X509Certificate cert) throws Exception {
        ApkSigner.SignerConfig who = new ApkSigner.SignerConfig.Builder("mod", key, Collections.singletonList(cert)).build();
        new ApkSigner.Builder(Collections.singletonList(who)).setInputApk(in).setOutputApk(out).setMinSdkVersion(24)
            .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(false).setV4SigningEnabled(false).build().sign();
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[1 << 16];
        try (InputStream r = in) { for (int n; (n = r.read(b)) > 0; ) o.write(b, 0, n); }
        return o.toByteArray();
    }
    private static void add(Counter to, ZipOutputStream o, String name, byte[] d, int method) throws IOException {
        ZipEntry e = new ZipEntry(name); e.setMethod(method);
        if (method == ZipEntry.STORED) { CRC32 c = new CRC32(); c.update(d); e.setSize(d.length); e.setCompressedSize(d.length); e.setCrc(c.getValue()); e.setExtra(to.pad(name)); }
        o.putNextEntry(e); o.write(d); o.closeEntry();
    }
    private static void check(boolean ok, String what) throws BadApk { if (!ok) throw new BadApk("Unexpected game data: " + what); }
    private static int replace(byte[] d, byte[] a, byte[] b) {
        int hits = 0;
        search: for (int i = 0; i + a.length <= d.length; i++) {
            for (int k = 0; k < a.length; k++) if (d[i + k] != a[k]) continue search;
            System.arraycopy(b, 0, d, i, b.length); hits++; i += a.length - 1;
        }
        return hits;
    }
    private static void rename(byte[] d, String a, String b) throws BadApk {
        int n = 0; for (Charset c : new Charset[]{StandardCharsets.UTF_8, StandardCharsets.UTF_16LE}) n += replace(d, a.getBytes(c), b.getBytes(c));
        check(a.length() == b.length() && n > 0, a);
    }
    private static ByteBuffer le(byte[] d) { return ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN); }

    private static void manifest(byte[] d, String pkg) throws BadApk {
        rename(d, PKG, pkg); rename(d, "com.apportable.activity.VerdeActivity", "com.apportable.activity.PatchActivity");
        // targetSdkVersion: resource 0x01010270, integer 22 -> 24 (the minimum Android 15 accepts)
        ByteBuffer b = le(d); int ids = 0, count = 0, done = 0;
        for (int p = 8; p < d.length; p += b.getInt(p + 4)) {
            int t = b.getShort(p);
            if (t == 0x180) { ids = p + 8; count = (b.getInt(p + 4) - 8) / 4; }
            if (t == 0x102) for (int i = 0; i < b.getShort(p + 28); i++) {
                int q = p + 36 + 20 * i, k = b.getInt(q + 4);
                if (k >= 0 && k < count && b.getInt(ids + 4 * k) == 0x01010270) { check(b.getInt(q + 16) == 22, "targetSdk"); b.putInt(q + 16, 24); done++; }
            }
        }
        check(done == 1, "manifest");
    }
    /** Text relocations -> writable segment: allowed with targetSdk 24-25. */
    private static void libSystem(byte[] d) throws BadApk {
        ByteBuffer b = le(d); int ph = b.getInt(28), es = b.getShort(42), n = b.getShort(44), hit = 0;
        for (int i = 0; i < n; i++) {
            int q = ph + i * es, t = b.getInt(q), off = b.getInt(q + 4), size = b.getInt(q + 16), fl = b.getInt(q + 24);
            if (t == 1 && (fl & 1) != 0) b.putInt(q + 24, fl | 2);
            if (t == 2) for (int e = off; e < off + size; e += 8) {
                int tag = b.getInt(e), v = b.getInt(e + 4);
                if (tag == 22) { b.putInt(e, 21); b.putInt(e + 4, 0); hit++; }
                if (tag == 30 && (v & 4) != 0) { b.putInt(e + 4, v & ~4); hit++; }
            }
        }
        check(hit > 0, "libSystem");
    }
    /** The supported source APK always returns 5242880 coins, and makes every reward worth as much, unless these are restored. */
    private static void application(byte[] d, boolean coins) throws BadApk {
        ByteBuffer b = le(d).order(ByteOrder.BIG_ENDIAN);
        int[] at = {0x4c1340, 0x360024, 0x38df14, 0x4c2a68}; long[] real = {0x10109fe510209fe5L, 0x14109fe514209fe5L, 0x10109fe510209fe5L, 0x10109fe510209fe5L};
        for (int i = 0; i < 4; i++) {
            check(b.getLong(at[i]) == 0x0506a0e31eff2fe1L && b.getLong(at[i] + 8) == 0x01108fe0011092e7L, "libApplication");
            if (!coins) b.putLong(at[i], real[i]);
        }
    }
}
