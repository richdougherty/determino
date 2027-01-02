import java.io.*;
import java.lang.reflect.*;
import java.math.BigInteger;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;

/** Keys that stay in Java, with which the native library signs and deciphers by calling back. */
public class KeysOfJava {
    static final String P = "com.android.org.conscrypt.";
    static final Map<String, Method> all = new HashMap<>();
    static final List<Object> keep = new ArrayList<>();

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16)); return s.toString(); }
    static String show(Object o) {
        if (o instanceof byte[]) { byte[] b = (byte[]) o; return b.length > 80 ? b.length + " bytes " + Arrays.hashCode(b) : hex(b); }
        if (o instanceof Object[]) { String s = "["; for (Object b : (Object[]) o) s += show(b) + ", "; return s + "]"; }
        return String.valueOf(o);
    }
    interface Act { Object does() throws Throwable; }
    static void says(String what, Act act) {
        String said;
        try { said = show(act.does()); } catch (Throwable t) { said = t.toString(); for (t = t.getCause(); t != null; t = t.getCause()) said += " by " + t; }
        System.out.println(what + ": " + said);
    }
    static Object c(String name, Object... a) throws Throwable {
        Method m = all.get(name + a.length);
        if (m == null) throw new Error("no " + name + " of " + a.length);
        try { return m.invoke(null, a); } catch (InvocationTargetException e) { throw e.getCause(); }
    }
    static Object ref(String kind, Object address) throws Throwable {
        Constructor<?> c = Class.forName(P + "NativeRef$" + kind).getDeclaredConstructor(long.class);
        c.setAccessible(true);
        Object o = c.newInstance(address);
        keep.add(o);
        return o;
    }

    static class Held implements PrivateKey {
        final String algorithm; final PrivateKey inner;
        Held(String algorithm, PrivateKey inner) { this.algorithm = algorithm; this.inner = inner; }
        public String getAlgorithm() { return algorithm; }
        public String getFormat() { return null; }
        public byte[] getEncoded() { return null; }
        public String toString() { return "held " + algorithm; }
    }

    static int mode;
    static byte[] bend(byte[] made) {
        switch (mode) {
            case 1: return null;
            case 2: throw new IllegalStateException("not now");
            case 3: return new byte[1000];
            case 4: return new byte[] {1, 2, 3};
            case 5: return new byte[0];
            default: return made;
        }
    }

    public static class Signs extends SignatureSpi {
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        PrivateKey key;
        protected void engineInitVerify(PublicKey k) throws InvalidKeyException { throw new InvalidKeyException("no"); }
        protected void engineInitSign(PrivateKey k) throws InvalidKeyException { if (!(k instanceof Held)) throw new InvalidKeyException("only held ones"); key = ((Held) k).inner; if (mode == 6) throw new IllegalStateException("not begun"); }
        protected void engineUpdate(byte b) { text.write(b); }
        protected void engineUpdate(byte[] b, int from, int count) { text.write(b, from, count); }
        protected byte[] engineSign() throws SignatureException {
            System.out.println("  signs " + hex(text.toByteArray()));
            return bend(new byte[] {0x30, 6, 2, 1, 5, 2, 1, 7});
        }
        protected boolean engineVerify(byte[] b) { return false; }
        protected void engineSetParameter(String n, Object o) {}
        protected Object engineGetParameter(String n) { return null; }
    }
    static class Cipherer extends CipherSpi {
        final String padding;
        boolean ends; BigInteger n, d; int size;
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        Cipherer(String padding) { this.padding = padding; }
        protected void engineSetMode(String m) {}
        protected void engineSetPadding(String p) {}
        protected int engineGetBlockSize() { return 0; }
        protected int engineGetOutputSize(int n) { return size; }
        protected byte[] engineGetIV() { return null; }
        protected AlgorithmParameters engineGetParameters() { return null; }
        protected void engineInit(int mode, Key key, SecureRandom r) throws InvalidKeyException {
            if (!(key instanceof Held)) throw new InvalidKeyException("only held ones");
            if (KeysOfJava.mode == 6) throw new IllegalStateException("not begun");
            java.security.interfaces.RSAPrivateKey k = (java.security.interfaces.RSAPrivateKey) ((Held) key).inner;
            n = k.getModulus(); d = k.getPrivateExponent(); size = (n.bitLength() + 7) / 8; ends = mode == Cipher.ENCRYPT_MODE;
        }
        protected void engineInit(int mode, Key key, AlgorithmParameterSpec s, SecureRandom r) throws InvalidKeyException { engineInit(mode, key, r); }
        protected void engineInit(int mode, Key key, AlgorithmParameters s, SecureRandom r) throws InvalidKeyException { engineInit(mode, key, r); }
        protected byte[] engineUpdate(byte[] b, int from, int count) { text.write(b, from, count); return null; }
        protected int engineUpdate(byte[] b, int from, int count, byte[] to, int at) { text.write(b, from, count); return 0; }
        protected int engineDoFinal(byte[] b, int from, int count, byte[] to, int at) { throw new Error(); }
        protected byte[] engineDoFinal(byte[] b, int from, int count) throws BadPaddingException {
            if (count > 0) text.write(b, from, count);
            byte[] in = text.toByteArray();
            System.out.println("  " + (ends ? "enciphers " : "deciphers ") + padding + " " + show(in));
            if (padding.equals("PKCS1Padding") && ends) {
                byte[] all = new byte[size];
                Arrays.fill(all, (byte) -1);
                all[0] = 0; all[1] = 1; all[size - in.length - 1] = 0;
                System.arraycopy(in, 0, all, size - in.length, in.length);
                in = all;
            }
            byte[] made = new BigInteger(1, in).modPow(d, n).toByteArray();
            if (made[0] == 0) made = Arrays.copyOfRange(made, 1, made.length);
            return bend(made);
        }
    }
    public static class Pkcs1 extends Cipherer { public Pkcs1() { super("PKCS1Padding"); } }
    public static class Plain extends Cipherer { public Plain() { super("NoPadding"); } }
    static class Mine extends Provider {
        Mine() {
            super("Mine", 1.0, "keeps keys");
            put("Signature.NONEwithECDSA", "KeysOfJava$Signs");
            put("Cipher.RSA/ECB/PKCS1Padding", "KeysOfJava$Pkcs1");
            put("Cipher.RSA/ECB/NoPadding", "KeysOfJava$Plain");
        }
    }

    public static void main(String[] args) throws Throwable {
        java.util.logging.Logger.getLogger(P + "CryptoUpcalls").setLevel(java.util.logging.Level.OFF);
        for (Method m : Class.forName(P + "NativeCrypto").getDeclaredMethods()) { m.setAccessible(true); all.put(m.getName() + m.getParameterCount(), m); }
        BigInteger n = new BigInteger("b4eddb970d435ec6cb28a37293bb0fa72e863bb3012b782692a92e4f8586ed12640d39fffeaca7025b3c2f9b7d6b622b5d079eddc5f94cf4e4ec4e595343bc895bd450000d4f86e13d259da7e2c0920e900a27dbac3c79ae89a188eb9d1c2f070b8bba25f8de90bc0ae4d88da21dbcf1181908946838a785f5575dbeac5b969f", 16), d = new BigInteger("8e9803ffd979264220ad879beea8781eb7c11d5de7e71d8bb0fcdb3ddb2bcabe3ad25dcacf29bd7a52f36d45eba3ed3be5d6f2b330ab59a68ca15ce273882816fa561d5cc415a2dbcab2ffa3668bd4d3c74f54775aee0bacfa7e00237686b8617d67fb8d00f5675766c305ba9dd77cf732ad8521d9c03fd09018f4554a250459", 16);
        KeyFactory f = KeyFactory.getInstance("RSA");
        PrivateKey rsa = f.generatePrivate(new RSAPrivateKeySpec(n, d));
        PublicKey open = f.generatePublic(new RSAPublicKeySpec(n, BigInteger.valueOf(65537)));
        Provider mine = new Mine();
        Security.addProvider(mine);
        Held held = new Held("RSA", rsa), curved = new Held("EC", null);
        Object r = ref("EVP_PKEY", c("getRSAPrivateKeyWrapper", held, n.toByteArray()));
        Object group = ref("EC_GROUP", c("EC_GROUP_new_by_curve_name", "prime256v1"));
        Object e = ref("EVP_PKEY", c("getECPrivateKeyWrapper", curved, group));
        Object real = ref("EVP_PKEY", c("EVP_parse_public_key", open.getEncoded()));
        says("no key", () -> c("getRSAPrivateKeyWrapper", held, null));
        says("no curve", () -> c("getECPrivateKeyWrapper", curved, null));
        says("cmp rsa", () -> c("EVP_PKEY_cmp", r, real));
        says("print", () -> c("EVP_PKEY_print_public", e));
        says("verify", () -> c("ECDSA_verify", new byte[32], 32, new byte[] {0x30, 6, 2, 1, 5, 2, 1, 7}, e));
        says("agree", () -> c("ECDH_compute_key", new byte[32], 0, e, e));
        Object z = ref("EVP_PKEY", c("getRSAPrivateKeyWrapper", null, n.toByteArray())), y = ref("EVP_PKEY", c("getECPrivateKeyWrapper", null, group));
        says("signs", () -> c("RSA_private_encrypt", 5, new byte[5], new byte[256], z, 1));
        says("signs", () -> c("ECDSA_sign", new byte[32], 32, new byte[100], y));
        for (Object k : new Object[] {r, e}) {
            says("type", () -> c("EVP_PKEY_type", k));
            says("params", () -> c("EVP_PKEY_print_params", k));
            says("private", () -> c("EVP_marshal_private_key", k));
            says("raw", () -> c("EVP_PKEY_get_raw_private_key", k));
            says("RSA size", () -> c("RSA_size", k));
            says("EC size", () -> c("ECDSA_size", k));
            says("public numbers", () -> c("get_RSA_public_params", k));
            says("private numbers", () -> c("get_RSA_private_params", k));
            says("group", () -> c("EC_GROUP_get_curve_name", ref("EC_GROUP", c("EC_KEY_get1_group", k))));
            says("private number", () -> c("EC_KEY_get_private_key", k));
            says("point", () -> c("EC_KEY_get_public_key", k));
        }
        says("marshal", () -> c("EVP_marshal_public_key", r));
        says("print", () -> c("EVP_PKEY_print_public", r));
        says("cmp", () -> c("EVP_PKEY_cmp", r, e));
        says("cmp to itself", () -> c("EVP_PKEY_cmp", r, r));
        byte[] to = new byte[256], sent = new byte[256], sent2 = new byte[256];
        int size = (n.bitLength() + 7) / 8;
        says("enciphers", () -> c("RSA_public_encrypt", 5, new byte[] {1, 2, 3, 4, 5}, sent, r, 1));
        for (int m = 0; m < 6; m++) {
            mode = m;
            System.out.println("== " + m);
            for (int p : new int[] {1, 3, 4, 6, 9}) {
                says("signs raw " + p, () -> { Arrays.fill(to, (byte) 7); Object o = c("RSA_private_encrypt", 5, new byte[] {1, 2, 3, 4, 5}, to, r, p); return o + " " + show(to); });
                says("deciphers raw " + p, () -> { Arrays.fill(to, (byte) 7); byte[] in = new byte[size]; in[size - 1] = 3; Object o = c("RSA_private_decrypt", size, in, to, r, p); return o + " " + show(to); });
            }
            says("ecdsa", () -> { Arrays.fill(to, (byte) 7); Object o = c("ECDSA_sign", new byte[] {1, 2, 3}, 2, to, e); return o + " " + show(to); });
            for (Object k : new Object[] {r, e}) for (String md : new String[] {"sha256", "sha1", "sha512"}) for (boolean pss : new boolean[] {false, true}) for (boolean once : new boolean[] {false, true}) {
                if (k == e && pss || m > 0 && !md.equals("sha256")) continue;
                says("digest " + md + " " + pss + " " + once, () -> {
                    Object ctx = ref("EVP_MD_CTX", c("EVP_MD_CTX_create"));
                    Object p = c("EVP_DigestSignInit", ctx, c("EVP_get_digestbyname", md), k);
                    if (pss) { c("EVP_PKEY_CTX_set_rsa_padding", p, 6); c("EVP_PKEY_CTX_set_rsa_pss_saltlen", p, 0); }
                    if (once) return c("EVP_DigestSign", ctx, new byte[] {1, 2, 3}, 0, 3);
                    c("EVP_DigestSignUpdate", ctx, new byte[] {1, 2, 3}, 0, 3);
                    return c("EVP_DigestSignFinal", ctx);
                });
            }
            for (int p : new int[] {1, 3, 4}) says("ctx deciphers " + p, () -> {
                Object q = ref("EVP_PKEY_CTX", c("EVP_PKEY_encrypt_init", real));
                c("EVP_PKEY_CTX_set_rsa_padding", ((Field) field()).get(q), p);
                byte[] text = new byte[p == 3 ? size : 5]; text[text.length - 1] = 9;
                c("EVP_PKEY_encrypt", q, sent2, 0, text, 0, text.length);
                Object x = ref("EVP_PKEY_CTX", c("EVP_PKEY_decrypt_init", r));
                c("EVP_PKEY_CTX_set_rsa_padding", ((Field) field()).get(x), p);
                byte[] out = new byte[300];
                // By chance, so told only by what comes out of it.
                PrintStream was = System.out;
                System.setOut(new PrintStream(new ByteArrayOutputStream()));
                try { return c("EVP_PKEY_decrypt", x, out, 3, sent2, 0, size) + " " + (p == 1 ? out[3] : show(out)); } finally { System.setOut(was); }
            });
            says("short room", () -> { Object x = ref("EVP_PKEY_CTX", c("EVP_PKEY_decrypt_init", r)); return c("EVP_PKEY_decrypt", x, new byte[20], 0, new byte[size], 0, size); });
        }
        mode = 0;
        says("another's algorithm", () -> { Object k = ref("EVP_PKEY", c("getRSAPrivateKeyWrapper", new Held("EC", rsa), n.toByteArray())); return c("RSA_private_encrypt", 5, new byte[5], to, k, 1); });
        says("raw encrypt with ctx", () -> { Object q = ref("EVP_PKEY_CTX", c("EVP_PKEY_encrypt_init", r)); return c("EVP_PKEY_encrypt", q, to, 0, new byte[5], 0, 5); });
        says("encrypt with ec", () -> c("EVP_PKEY_decrypt_init", e));
    }
    static Field field() throws Exception { Field f = Class.forName(P + "NativeRef").getDeclaredField("address"); f.setAccessible(true); return f; }
}
