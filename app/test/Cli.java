import com.slugmod.patcher.Patcher;
import java.io.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.X509Certificate;

/** Desktop check of the phone patcher: Cli game.apk out.apk normal|infinite-coins bin-folder keystore password */
public class Cli {
    public static void main(String[] a) throws Exception {
        File copy = new File(a[1] + ".in"), raw = new File(a[1] + ".raw");
        try (InputStream in = new FileInputStream(a[0])) { Patcher.copyChecked(in, new File(a[0]).length(), copy, (s, p) -> {}); }
        Patcher.patch(copy, raw, a[2].equals("infinite-coins"), Files.readAllBytes(Paths.get(a[3], "classes.dex")), Files.readAllBytes(Paths.get(a[3], "libslugbridge.so")), (s, p) -> {});
        KeyStore k = KeyStore.getInstance("PKCS12"); try (InputStream in = new FileInputStream(a[4])) { k.load(in, a[5].toCharArray()); }
        String n = k.aliases().nextElement(); Patcher.sign(raw, new File(a[1]), (java.security.PrivateKey) k.getKey(n, a[5].toCharArray()), (X509Certificate) k.getCertificate(n));
        copy.delete(); raw.delete();
        try { Patcher.copyChecked(new ByteArrayInputStream(new byte[9]), 9, copy, (s, p) -> {}); throw new AssertionError("wrong file accepted"); } catch (Patcher.BadApk expected) { copy.delete(); }
    }
}
