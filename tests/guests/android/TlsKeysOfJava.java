import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;
import java.math.BigInteger;
import java.security.spec.*;
import javax.crypto.*;

/** What a connection of TLS is told to be like, and what it tells of itself. */
/** TLS with private keys that only Java can use. */
public class TlsKeysOfJava {
    static String clean(String s) { return s.replaceAll("ssl=0x[0-9a-f]+", "ssl=X").replaceAll(" 0x[0-9a-f]+:", " P:"); }
    static final String P = "com.android.org.conscrypt.";
    static final Map<String, Method> all = new HashMap<>();
    static final List<Object> keep = new ArrayList<>();

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16)); return s.toString(); }
    static String show(Object o) {
        if (o instanceof byte[]) { byte[] b = (byte[]) o; return b.length > 80 ? b.length + " bytes " + Arrays.hashCode(b) : hex(b); }
        if (o instanceof Object[]) { String s = "["; for (Object b : (Object[]) o) s += show(b) + ", "; return s + "]"; }
        if (o instanceof long[]) return ((long[]) o).length + " longs";
        return clean(String.valueOf(o));
    }
    interface Act { Object does() throws Throwable; }
    static void says(String what, Act act) {
        String said;
        try { said = show(act.does()); } catch (Throwable t) { said = clean(t.toString()); for (t = t.getCause(); t != null; t = t.getCause()) said += " by " + t; }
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



    static byte[] un(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }
    static final String EC = "3082017e30820123a00302010202142d9b844f826a76b55b660a87f498ce417349f312300a06082a8648ce3d04030230143112301006035504030c096c6f63616c686f7374301e170d3237303130313232313532325a170d3237303133313232313532325a30143112301006035504030c096c6f63616c686f73743059301306072a8648ce3d020106082a8648ce3d0301070342000475727c5fe50faf204d534bc7b1d6b58d91f338a87c7ac545450e3382211036d92770c425185efc8197773998b20124e5920cead5a40cc368d535a25ea78f78eca3533051301d0603551d0e04160414cacd63ac7175e286a7a47bd39825fee26c3cc973301f0603551d23041830168014cacd63ac7175e286a7a47bd39825fee26c3cc973300f0603551d130101ff040530030101ff300a06082a8648ce3d04030203490030460221008a7ee42f89dfd848f584dfae2d5a22e09fa5067f15d168c54ac62ffd529039ec022100c88a75fb77427d9da456f3606bdb790b08434fdb0b700fc6759569a8480d7225", EK = "308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b02010104204600558071dd6b6a968254835b37289a2e01bbe3df8c0a8f6fca7ba9be192cfda1440342000475727c5fe50faf204d534bc7b1d6b58d91f338a87c7ac545450e3382211036d92770c425185efc8197773998b20124e5920cead5a40cc368d535a25ea78f78ec", RC = "30820309308201f1a0030201020214368bcac28f60aa4748c8db923ff6c7589d225822300d06092a864886f70d01010b050030143112301006035504030c096c6f63616c686f7374301e170d3237303130313232313532325a170d3237303133313232313532325a30143112301006035504030c096c6f63616c686f737430820122300d06092a864886f70d01010105000382010f003082010a0282010100a5950c68fa4cbfb6128b64fbd8178c7a35c8b7b8fb16e337a5552f14d9b48164aae808d395984eefb76aba91e21b1639e9a182930b3ce811bb5e0784cc1a6199c1c3647e8a933cc8d23ca6d738db1dc7637bd273ad6eb59ef8687e05a3d2c6a96aebe5b06cb6dd04d86547f1a073b079f0a763b0d860438d72601384b289ec67724037dc629e772ccf957d0b3aaaa9399551353df54c7cf9665449681c0bdbaaf07ced9ec5c28ac4454e5e07bdad474fa6aa3e9166934f84b68affe1d235d400449b549568592e9632cbcfcc357cbf6a5b6807d0462c6508107251eff3c20ced7c0833c0ffa20fb3a82ca700cea1a6526cf3ac035f6060782b7b5ce3f9209a710203010001a3533051301d0603551d0e04160414503f3ba80f7b79dd3f1641b758a7a2b1bec35b2f301f0603551d23041830168014503f3ba80f7b79dd3f1641b758a7a2b1bec35b2f300f0603551d130101ff040530030101ff300d06092a864886f70d01010b050003820101001cb125f3699ab232053b62998e92b84705fb2a3840c392dc2dffdfea8b962964213b8f37563d9ae686ddc05bf7ba2850ce7dd158b45d61e6c167475fab94d0f3b984e0761259661e0490bcef0e8621e0d0d4bf9a4e388ceac8eecff3537f1193d0f90c4cc4d752d21ea49e15a404b8de4a4568c9c90acb1b51e6eea9654649da68d0eea05d4511ac75617d0bb348de9c1ded4774b46d32cb1ab4cdf6fddb9d143142e515f06d377464b083e55210ac4bc5dbd22a12e5b400820b010415376c319981d004bc23d16fc80bd9fa773812d85bc23442a0d83eae19580082d8de51f0632629bf1772e8eeac34b62f5310145000eada289865f22bb0562f5fba36cd98", RK = "308204be020100300d06092a864886f70d0101010500048204a8308204a40201000282010100a5950c68fa4cbfb6128b64fbd8178c7a35c8b7b8fb16e337a5552f14d9b48164aae808d395984eefb76aba91e21b1639e9a182930b3ce811bb5e0784cc1a6199c1c3647e8a933cc8d23ca6d738db1dc7637bd273ad6eb59ef8687e05a3d2c6a96aebe5b06cb6dd04d86547f1a073b079f0a763b0d860438d72601384b289ec67724037dc629e772ccf957d0b3aaaa9399551353df54c7cf9665449681c0bdbaaf07ced9ec5c28ac4454e5e07bdad474fa6aa3e9166934f84b68affe1d235d400449b549568592e9632cbcfcc357cbf6a5b6807d0462c6508107251eff3c20ced7c0833c0ffa20fb3a82ca700cea1a6526cf3ac035f6060782b7b5ce3f9209a7102030100010282010000f53e4cf8846b7d87039b1ccbe6185022b1dbc241b84dade63d25186bf4069049b42da23a6a2c56bdb5c13393de7a95463142db4d442d1c367c779dab3d4c804265e4d5c896767d10f3a736ca8e40a6052b7e64609b5488ac16400312021257d6405c2400ffae82ac7fd5828e88ecd09fcafacc2ca1a347bfb82794c120597cf354331c69c46076c588638cd740933bef361a3fa4227982ad3a38047d9596afed66e0c9f0fa631380a7a436dbdf8798334abc5f6e49cffdec7257af006b268474d940f4f1d2c92f66ce18e76c140613ff21b1d38185f578d888739ea81d738a817a53311d60a7c9a35194dab6e2f0c2c26fb5ba4c34dea3316bbb398390a5b902818100e7feb7a9cadc85aaa18f35d6e56a569f8d89c34b75754d460fe7430f9c2e7796633f0d5c5acb62a8c8a3f9a38d1ef37ae776057cdade0ffb0a0e69c75157e6c3b83ee0a032236fd9b2c96571fecbb6eb2432245b5936c0ba423a0bbcb6c77897b91910f4e11b9989e270ff05e908122adb143fe0a8582e759019ddfa090252b502818100b6b721ef9bd67e1151232447422da6fda76e3ce5132c625927af5cf688236cbbeeb596c9d54eaa99eca54de2b95a22f38b259880e9d77e0e6299fb088ae4457f97b271592c0a1421719b4fc863da000b2bb752d606a3b99748561a776243d78af966301dc46ef1beccac92bcd81ac5fb5370cf4467b31e0ceb8d2bb3f449124d02818100a525b91ec08f5d03cb8083e617682c83e620c48a69f1f7f1410ef2b921081f0f4a552f30a85d923cee9f73ed4e5f531a11bcfd491510f13556c24de09a72458edc10be9cab3478c1f338d4e3626b282a9998ac32eefe40121764f4c801215c223d9caf6a72f8cfc2cd147d267aedc8e9030d962f5a077403327287871f74ace5028180012e9e2196b8848848261a0dfbf79fa4f4785a1c814b4037a37216ffe151995a7de8ded8df706ada2415cdb331cfcb7a17e45e60372315c5b20d9cfa292be0e73a6c051fb6913a201d440bf817ed4922c95d9e4394376af3f79bd6fffebac1a23c8ad4b4dc987b27e8db14f7f3cdf889efb8431f062cba7d0ae916e74b254de102818100873d0b5c8ff92f916d39230d13f35a651dd7d2fbba9354dea6102d7017cd97c004256f1dd22a9097f6bb2d4ae2a2cd27d629b7813c96fafd0a2108082ee79d532c58979c6217b7630d862b8deec1e4711afbd7ec601309696cf01f4e26366a0f09015f7f00d43b84b0df72c9636e7ec14cd8689efc62f3d18bbe6ec4b3312658";

    static class Side {
        final String who; final boolean server; long s, bio; Object hears; final StringBuilder log = new StringBuilder();
        Map<String, Object> does = new HashMap<>();
        boolean done;
        Side(boolean server, long ctx) throws Throwable {
            this.server = server; who = server ? "S" : "C";
            s = (Long) c("SSL_new", ctx, null);
            l(server ? "SSL_set_accept_state" : "SSL_set_connect_state");
            bio = (Long) l("SSL_BIO_new");
            Class<?> i = Class.forName(P + "NativeCrypto$SSLHandshakeCallbacks");
            hears = Proxy.newProxyInstance(null, new Class<?>[] {i}, (p, m, a) -> {
                String n = m.getName();
                if (!n.equals("onSSLStateChange") || !quiet) {
                    String t = who + " " + n;
                    for (Object o : a) t += " " + (n.equals("onNewSessionEstablished") ? "one" : n.equals("serverSessionRequested") ? "id" : o instanceof int[] ? Arrays.toString((int[]) o) : show(o));
                    say(t);
                }
                Object d = does.get(n);
                if (d instanceof Throwable) throw (Throwable) d;
                if (d instanceof Hears) return ((Hears) d).does(a);
                if (d == null && m.getReturnType() == int.class) return 0;
                if (d == null && m.getReturnType() == long.class) return 0L;
                return d;
            });
        }
        Object l(String name, Object... a) throws Throwable {
            Object[] b = new Object[a.length + 2]; b[0] = s; System.arraycopy(a, 0, b, 2, a.length); return c(name, b);
        }
        Side on(String n, Object d) { does.put(n, d); return this; }
        Side set(String name, Object... a) throws Throwable { l(name, a); return this; }
        /** One step of the handshake: whether it is done. */
        boolean shakes() throws Throwable { if (done) return true; int r = (Integer) l("ENGINE_SSL_do_handshake", hears); if (r == 0) done = true; return done; }
        byte[] gives() throws Throwable {
            ByteBuffer b = ByteBuffer.allocateDirect(40000);
            int n = (Integer) c("ENGINE_SSL_read_BIO_direct", s, null, bio, address(b), 40000, hears);
            byte[] all = new byte[Math.max(n, 0)]; b.get(all); return all;
        }
        int takes(byte[] all) throws Throwable {
            ByteBuffer b = ByteBuffer.allocateDirect(all.length + 1); b.put(all);
            return (Integer) c("ENGINE_SSL_write_BIO_direct", s, null, bio, address(b), all.length, hears);
        }
        String reads(int size) throws Throwable {
            ByteBuffer b = ByteBuffer.allocateDirect(Math.max(size, 1));
            int n = (Integer) c("ENGINE_SSL_read_direct", s, null, address(b), size, hears);
            byte[] all = new byte[Math.max(n, 0)]; b.get(all); return n + " " + (n > 40 ? "" + Arrays.hashCode(all) : new String(all));
        }
        int puts(byte[] all) throws Throwable {
            ByteBuffer b = ByteBuffer.allocateDirect(all.length + 1); b.put(all);
            return (Integer) c("ENGINE_SSL_write_direct", s, null, address(b), all.length, hears);
        }
        Object shuts() throws Throwable { return l("ENGINE_SSL_shutdown", hears); }
        void about() {
            says(who + " about", () -> l("SSL_get_version") + " " + l("SSL_get_current_cipher") + " " + l("SSL_get_curve_name") + " reused " + l("SSL_session_reused") + " name " + l("SSL_get_servername") + " shut " + l("SSL_get_shutdown") + " seal " + l("SSL_max_seal_overhead") + " alpn " + show(l("getApplicationProtocol")) + " id " + len(l("SSL_session_id")) + " time " + ((Long) l("SSL_get_time") > 1700000000000L) + " " + l("SSL_get_timeout") + " peers " + len(l("SSL_get0_peer_certificates")) + " unique " + len(l("SSL_get_tls_unique")) + " scts " + show(l("SSL_get_signed_cert_timestamp_list")) + " ocsp " + show(l("SSL_get_ocsp_response")) + " unread " + l("SSL_pending_readable_bytes"));
        }
        void ends() throws Throwable { c("BIO_free_all", bio); l("SSL_free"); }
    }
    interface Hears { Object does(Object[] a) throws Throwable; }
    static boolean quiet = true;
    static String len(Object o) { return o == null ? "null" : "" + Array.getLength(o); }
    static long address(ByteBuffer b) throws Throwable { return (Long) c("getDirectBufferAddress", b); }
    static void say(String s) { System.out.println("  " + clean(s)); }
    static Object ek, rk; static byte[] ec = un(EC), rc = un(RC);
    interface Sets { void does(Side c, Side s) throws Throwable; }
    interface Changes { byte[] does(boolean server, int flight, byte[] all); }
    static long cc, sc;
    /** A handshake, flight by flight; what each end says of it when it ends. */
    static boolean shakes(Side c, Side s, Changes changes) {
        boolean[] over = new boolean[2];
        int[] flight = new int[2];
        for (int round = 0; round < 8 && !(over[0] && over[1]); round++) for (Side x : new Side[] {c, s}) {
            int i = x.server ? 1 : 0;
            if (!over[i]) try { if (x.shakes()) { over[i] = true; } } catch (Throwable t) { say(x.who + " ended by " + t); over[i] = true; }
            try { byte[] b = x.gives(); if (b.length > 0) { if (changes != null) b = changes.does(x.server, flight[i], b); flight[i]++; (x.server ? c : s).takes(b); } } catch (Throwable t) { say(x.who + " stuck by " + t); }
        }
        if (!over[0] || !over[1]) say("not done " + over[0] + " " + over[1]);
        return c.done && s.done;
    }
    static void begins(Object... a) throws Throwable {
        for (Method m : Class.forName(P + "NativeCrypto").getDeclaredMethods()) { m.setAccessible(true); all.put(m.getName() + m.getParameterCount(), m); }
        ek = ref("EVP_PKEY", c("EVP_parse_private_key", un(EK))); rk = ref("EVP_PKEY", c("EVP_parse_private_key", un(RK)));
        cc = (Long) c("SSL_CTX_new"); sc = (Long) c("SSL_CTX_new"); c("SSL_CTX_set_session_id_context", sc, null, new byte[] {1});
    }
    static byte[][] chain(byte[]... a) { return a; }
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
            System.out.println("  signs " + text.size());
            try { Signature s = Signature.getInstance("NONEwithECDSA", "AndroidOpenSSL"); s.initSign(key); s.update(text.toByteArray()); return bend(s.sign()); } catch (GeneralSecurityException e) { throw new Error(e); }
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
            if (TlsKeysOfJava.mode == 6) throw new IllegalStateException("not begun");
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
            System.out.println("  " + (ends ? "enciphers " : "deciphers ") + padding + " " + in.length);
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
            put("Signature.NONEwithECDSA", "TlsKeysOfJava$Signs");
            put("Cipher.RSA/ECB/PKCS1Padding", "TlsKeysOfJava$Pkcs1");
            put("Cipher.RSA/ECB/NoPadding", "TlsKeysOfJava$Plain");
        }
    }

    public static void main(String[] args) throws Throwable {
        java.util.logging.Logger.getLogger(P + "CryptoUpcalls").setLevel(java.util.logging.Level.OFF);
        begins();
        Security.addProvider(new Mine());
        PrivateKey r = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(un(RK))), e = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(un(EK)));
        Object hr = ref("EVP_PKEY", c("getRSAPrivateKeyWrapper", new Held("RSA", r), ((java.security.interfaces.RSAPrivateKey) r).getModulus().toByteArray()));
        Object group = ref("EC_GROUP", c("EC_GROUP_new_by_curve_name", "prime256v1"));
        Object he = ref("EVP_PKEY", c("getECPrivateKeyWrapper", new Held("EC", e), group));
        for (int m = 0; m < 7; m++) for (String how : new String[] {"1.3 rsa", "1.2 rsa", "1.1 rsa", "1.2 deciphers", "1.3 ec", "1.2 ec", "1.3 client", "1.2 client"}) {
            boolean ecs = how.endsWith("ec");
            if (ecs && (m == 2 || m == 6)) continue; // it ends the process
            System.out.println(how + " " + m);
            int v = how.startsWith("1.3") ? 0x304 : how.startsWith("1.2") ? 0x303 : 0x302;
            Side c = new Side(false, cc), s = new Side(true, sc);
            for (Side x : new Side[] {c, s}) { x.set("SSL_set_protocol_versions", v, v); x.set("SSL_set_cipher_lists", (Object) new String[] {how.endsWith("deciphers") ? "AES128-SHA" : "ALL"}); }
            mode = m;
            if (how.endsWith("client")) { s.set("setLocalCertsAndPrivateKey", chain(rc), rk).set("SSL_set_verify", 1); c.on("clientCertificateRequested", (Hears) a -> c.l("setLocalCertsAndPrivateKey", chain(rc), hr)); }
            else s.set("setLocalCertsAndPrivateKey", chain(ecs ? ec : rc), ecs ? he : hr);
            shakes(c, s, null);
            c.about(); s.about(); c.ends(); s.ends();
        }
    }
}
