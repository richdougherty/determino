import java.nio.ByteBuffer;
import java.security.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Ciphers of each kind and size, and what they say when something is wrong. */
public class Ciphers {
    static String hex(byte[] all) {
        if (all == null) return "null";
        StringBuilder s = new StringBuilder();
        for (byte b : all) s.append(String.format("%02x", b));
        return s.toString();
    }

    static byte[] text(int n) {
        byte[] all = new byte[n];
        for (int i = 0; i < n; i++) all[i] = (byte) (i * 7 + 3);
        return all;
    }

    interface Act { Object does() throws Exception; }

    static void says(String what, Act act) {
        String said;
        try {
            Object o = act.does();
            said = o instanceof byte[] ? hex((byte[]) o) : String.valueOf(o);
        } catch (Throwable t) {
            said = t.toString() + (t.getCause() == null ? "" : " by " + t.getCause());
        }
        System.out.println(what + ": " + said);
    }

    static void both(String name, String key, int size, java.security.spec.AlgorithmParameterSpec with, int... sizes) {
        for (int n : sizes) {
            says(name + " " + size * 8 + " of " + n, () -> {
                SecretKeySpec k = new SecretKeySpec(text(size), key);
                Cipher c = Cipher.getInstance(name);
                c.init(Cipher.ENCRYPT_MODE, k, with);
                int part = n / 3;
                byte[] first = c.update(text(n), 0, part), rest = c.doFinal(text(n), part, n - part);
                byte[] all = Arrays.copyOf(first == null ? new byte[0] : first, (first == null ? 0 : first.length) + rest.length);
                System.arraycopy(rest, 0, all, all.length - rest.length, rest.length);
                Cipher d = Cipher.getInstance(name);
                d.init(Cipher.DECRYPT_MODE, k, with);
                boolean same = Arrays.equals(d.doFinal(all), text(n));
                return c.getProvider().getName() + " " + (first == null ? "null" : first.length) + " " + hex(all) + " " + same + " " + c.getBlockSize() + " "
                        + c.getOutputSize(n);
            });
        }
    }

    public static void main(String[] args) throws Exception {
        IvParameterSpec iv = new IvParameterSpec(text(16)), iv8 = new IvParameterSpec(text(8));
        for (int k : new int[] {16, 24, 32}) {
            both("AES/ECB/PKCS5Padding", "AES", k, null, 0, 15, 16, 50);
            both("AES/CBC/PKCS5Padding", "AES", k, iv, 0, 16, 47);
            both("AES/CBC/NoPadding", "AES", k, iv, 48, 20);
            both("AES/CTR/NoPadding", "AES", k, iv, 0, 1, 33);
            both("AES/GCM/NoPadding", "AES", k, new GCMParameterSpec(128, text(12)), 0, 1, 40);
        }
        both("AES/GCM/NoPadding", "AES", 16, new GCMParameterSpec(96, text(12)), 20);
        both("AES/GCM/NoPadding", "AES", 16, new GCMParameterSpec(128, text(16)), 20);
        both("AES/GCM-SIV/NoPadding", "AES", 16, new GCMParameterSpec(128, text(12)), 0, 20);
        both("AES/GCM-SIV/NoPadding", "AES", 32, new GCMParameterSpec(128, text(12)), 37);
        both("DESede/CBC/PKCS5Padding", "DESede", 24, iv8, 0, 8, 21);
        both("DESede/CBC/NoPadding", "DESede", 24, iv8, 16, 9);
        both("ChaCha20", "ChaCha20", 32, new IvParameterSpec(text(12)), 0, 70);
        both("ChaCha20/Poly1305/NoPadding", "ChaCha20", 32, new IvParameterSpec(text(12)), 0, 70);
        both("RC4", "RC4", 16, null, 1, 30);
        both("RC4", "RC4", 5, null, 30);

        SecretKeySpec aes = new SecretKeySpec(text(16), "AES");
        says("wrong size", () -> { Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, aes, iv); return c.doFinal(text(20)); });
        says("nothing", () -> { Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, aes, iv); return c.doFinal(text(0)); });
        says("bad padding", () -> { Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, aes, iv); return c.doFinal(text(32)); });
        says("not sealed", () -> { Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, aes, new GCMParameterSpec(128, text(12))); return c.doFinal(text(32)); });
        says("too short", () -> { Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, aes, new GCMParameterSpec(128, text(12))); return c.doFinal(text(3)); });
        says("chacha not sealed", () -> { Cipher c = Cipher.getInstance("ChaCha20/Poly1305/NoPadding"); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(text(32), "ChaCha20"), new IvParameterSpec(text(12))); return c.doFinal(text(32)); });
        says("key of 15", () -> { Cipher c = Cipher.getInstance("AES/ECB/NoPadding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(text(15), "AES")); return "fine"; });
        says("iv of 15", () -> { Cipher c = Cipher.getInstance("AES/CBC/NoPadding"); c.init(Cipher.ENCRYPT_MODE, aes, new IvParameterSpec(text(15))); return "fine"; });
        says("no iv to decrypt", () -> { Cipher c = Cipher.getInstance("AES/CBC/NoPadding"); c.init(Cipher.DECRYPT_MODE, aes); return "fine"; });
        says("the iv twice", () -> { Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, aes, new GCMParameterSpec(128, text(12))); c.doFinal(text(3)); return c.doFinal(text(3)); });
        says("small room", () -> { Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding"); c.init(Cipher.ENCRYPT_MODE, aes, iv); return c.doFinal(text(20), 0, 20, new byte[31], 0); });
        says("beside", () -> { Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, aes, new GCMParameterSpec(128, text(12))); c.updateAAD(text(5)); c.updateAAD(text(20)); return c.doFinal(text(30)); });
        says("direct", () -> { Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, aes, new GCMParameterSpec(128, text(12)));
            ByteBuffer in = ByteBuffer.allocateDirect(30), out = ByteBuffer.allocateDirect(60); in.put(text(30)).flip(); int n = c.doFinal(in, out); out.flip(); byte[] b = new byte[out.remaining()]; out.get(b); return n + " " + hex(b); });
        says("wraps", () -> { Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding"); c.init(Cipher.WRAP_MODE, aes); byte[] w = c.wrap(new SecretKeySpec(text(16), "AES")); c.init(Cipher.UNWRAP_MODE, aes); return hex(w) + " " + hex(c.unwrap(w, "AES", Cipher.SECRET_KEY).getEncoded()); });
        says("cmac", () -> { Mac m = Mac.getInstance("AESCMAC"); m.init(aes); m.update(text(5)); byte[] a = m.doFinal(text(20)); return m.getProvider().getName() + " " + hex(a) + " " + hex(m.doFinal()) + " " + hex(m.doFinal(text(16))) + " " + hex(m.doFinal(text(17))); });
        says("cmac key", () -> { Mac m = Mac.getInstance("AESCMAC"); m.init(new SecretKeySpec(text(15), "AES")); return "fine"; });
        says("random", () -> { KeyGenerator g = KeyGenerator.getInstance("AES"); g.init(192); return g.generateKey().getEncoded().length; });
        for (String n : new String[] {"AES", "DES/CBC/PKCS5Padding", "Blowfish", "AES/CFB/NoPadding", "None/None"})
            says(n, () -> Cipher.getInstance(n).getProvider().getName());
        says("scrypt", () -> { SecretKeyFactory f = SecretKeyFactory.getInstance("SCRYPT"); Class<?> c = Class.forName("com.android.org.conscrypt.ScryptKeySpec");
            Object spec = c.getConstructor(char[].class, byte[].class, int.class, int.class, int.class, int.class).newInstance("password".toCharArray(), text(8), 16, 8, 1, 256);
            return f.generateSecret((java.security.spec.KeySpec) spec).getEncoded(); });
    }
}
