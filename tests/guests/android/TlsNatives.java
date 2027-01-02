import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;

/** What a connection of TLS is told to be like, and what it tells of itself. */
/** The methods of the library below the engines, with every call to Java that they make. */
public class TlsNatives {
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

    static void run(String what, Sets sets) throws Throwable {
        System.out.println(what);
        Side c = new Side(false, cc), s = new Side(true, sc);
        for (Side x : new Side[] {c, s}) { x.set("SSL_set_protocol_versions", 0x301, 0x304).set("SSL_set_cipher_lists", (Object) new String[] {"ALL"}); }
        s.set("setLocalCertsAndPrivateKey", chain(rc), rk);
        try { sets.does(c, s); } catch (Throwable t) { say("not set " + t); return; }
        if (shakes(c, s, null)) talks(c, s);
        c.about(); s.about();
        c.ends(); s.ends();
    }
    static void talks(Side c, Side s) {
        says("  puts", () -> c.puts("hello".getBytes()) + " " + s.takes(c.gives()) + " " + s.reads(3) + " " + s.reads(10) + " " + s.reads(10));
        says("  answers", () -> s.puts("yes".getBytes()) + " " + (c.takes(s.gives()) > 0) + " " + c.reads(0) + " " + c.reads(10) + " " + c.reads(10));
        says("  exports", () -> Arrays.equals((byte[]) c.l("SSL_export_keying_material", "EXPORTER a".getBytes(), null, 20), (byte[]) s.l("SSL_export_keying_material", "EXPORTER a".getBytes(), null, 20)) + " " + Arrays.equals((byte[]) c.l("SSL_export_keying_material", "EXPORTER a".getBytes(), new byte[0], 20), (byte[]) s.l("SSL_export_keying_material", "EXPORTER a".getBytes(), null, 20)));
        byte[] big = new byte[20000]; Arrays.fill(big, (byte) 7);
        says("  big", () -> { String t = ""; int at = 0; while (at < big.length) { int n = c.puts(Arrays.copyOfRange(big, at, big.length)); t += n + " "; if (n <= 0) return t + c.l("SSL_get_error", n); at += n; s.takes(c.gives()); } for (int i = 0; i < 3; i++) t += s.reads(16384) + " "; return t; });
        says("  none", () -> c.puts(new byte[0]) + " " + c.gives().length + " " + s.l("ENGINE_SSL_force_read", s.hears));
        says("  shuts", () -> c.shuts() + " " + c.l("SSL_get_shutdown") + " " + s.takes(c.gives()) + " " + s.reads(5) + " " + s.l("SSL_get_shutdown") + " " + s.shuts() + " " + s.l("SSL_get_shutdown") + " " + (c.takes(s.gives()) > 0) + " " + c.reads(5) + " " + c.l("SSL_get_shutdown") + " " + c.shuts());
        says("  puts after", () -> { int n = c.puts("x".getBytes()); return n + " " + c.l("SSL_get_error", n); });
    }
    static long kept;
    public static void main(String[] args) throws Throwable {
        begins();
        quiet = false;
        run("1.3", (c, s) -> {});
        quiet = true;
        for (int v = 0x301; v < 0x304; v++) { int w = v; run("version " + v, (c, s) -> c.set("SSL_set_protocol_versions", w, w)); }
        run("version of server", (c, s) -> s.set("SSL_set_protocol_versions", 0x302, 0x302));
        run("no versions", (c, s) -> { s.set("SSL_set_protocol_versions", 0x302, 0x302); c.set("SSL_set_protocol_versions", 0x303, 0x304); });
        for (String x : new String[] {"AES128-SHA", "DES-CBC3-SHA", "AES256-GCM-SHA384", "ECDHE-RSA-AES256-SHA", "ECDHE-RSA-CHACHA20-POLY1305", "ECDHE-RSA-AES128-SHA256"}) for (int v : new int[] {0x301, 0x303}) run(x + " " + v, (c, s) -> c.set("SSL_set_cipher_lists", (Object) new String[] {x}).set("SSL_set_protocol_versions", v, v));
        run("ec", (c, s) -> s.set("setLocalCertsAndPrivateKey", chain(ec), ek));
        run("ec 1.2", (c, s) -> { s.set("setLocalCertsAndPrivateKey", chain(ec, rc), ek); c.set("SSL_set_protocol_versions", 0x303, 0x303); });
        for (int v : new int[] {0x303, 0x304}) {
            run("staples " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v).set("SSL_enable_signed_cert_timestamps").set("SSL_enable_ocsp_stapling"); s.set("SSL_set_signed_cert_timestamp_list", un("0003000161")).set("SSL_set_ocsp_response", new byte[] {1, 2}); });
            run("staples unasked " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v); s.set("SSL_set_signed_cert_timestamp_list", un("0003000161")).set("SSL_set_ocsp_response", new byte[] {1, 2}); });
            run("name " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v).set("SSL_set_tlsext_host_name", "a.host"); });
            for (Object o : new Object[] {0, 3, -1}) run("selects " + o + " " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v).set("setApplicationProtocols", true, un("02683208687474702f312e31")); s.set("setHasApplicationProtocolSelector", true).on("selectApplicationProtocol", o); });
            run("selects " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v).set("setApplicationProtocols", true, un("02683208687474702f312e31")); s.set("setApplicationProtocols", false, un("08687474702f312e31")); });
            run("asks the client " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v).on("clientCertificateRequested", (Hears) a -> c.l("setLocalCertsAndPrivateKey", chain(rc), rk)); s.set("SSL_set_verify", 1).set("SSL_set_client_CA_list", (Object) chain(un("3000"), un("300b3109300706035504030c0161"))); });
            run("asks the client, none " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v); s.set("SSL_set_verify", 1); });
            run("needs the client " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v); s.set("SSL_set_verify", 3); });
            for (String n : new String[] {"onSSLStateChange", "verifyCertificateChain", "clientCertificateRequested", "serverCertificateRequested", "onNewSessionEstablished", "serverSessionRequested", "selectApplicationProtocol"}) for (boolean of : new boolean[] {false, true})
                run("throws " + n + " " + of + " " + v, (c, s) -> {
                    c.set("SSL_set_protocol_versions", v, v).set("setApplicationProtocols", true, un("026832")).on("clientCertificateRequested", (Hears) a -> c.l("setLocalCertsAndPrivateKey", chain(rc), rk));
                    s.set("SSL_set_verify", 1).set("setHasApplicationProtocolSelector", true);
                    (of ? s : c).on(n, new IllegalStateException("of " + n));
                });
            run("session " + v, (c, s) -> { c.set("SSL_set_protocol_versions", v, v).on("onNewSessionEstablished", (Hears) a -> { c("SSL_SESSION_up_ref", a[0]); kept = (Long) a[0]; return null; }); c.set("SSL_clear_options", 0x4000L); s.set("SSL_clear_options", 0x4000L); });
            if (kept != 0) {
                says("session", () -> c("SSL_SESSION_get_version", kept) + " " + c("SSL_SESSION_cipher", kept) + " " + len(c("SSL_SESSION_session_id", kept)) + " " + c("SSL_SESSION_should_be_single_use", kept) + " " + c("SSL_SESSION_get_timeout", kept));
                byte[] b = (byte[]) c("i2d_SSL_SESSION", kept); long again = (Long) c("d2i_SSL_SESSION", b);
                says("same", () -> Arrays.equals(b, (byte[]) c("i2d_SSL_SESSION", again)) + " " + b.length);
                for (int i = 0; i < 2; i++) run("session again " + v + " " + i, (c, s) -> { c.set("SSL_set_session", again); c.set("SSL_set_protocol_versions", v, v); c.set("SSL_clear_options", 0x4000L); s.set("SSL_clear_options", 0x4000L); });
                run("session of another " + v, (c, s) -> { c.set("SSL_set_session", again); c.set("SSL_set_protocol_versions", v ^ 7, v ^ 7); c.set("SSL_clear_options", 0x4000L); s.set("SSL_clear_options", 0x4000L); });
                c("SSL_SESSION_free", again); c("SSL_SESSION_free", kept); kept = 0;
            }
        }
        long[] held = new long[1];
        run("held session", (c, s) -> { c.set("SSL_set_protocol_versions", 0x303, 0x303).on("onNewSessionEstablished", (Hears) a -> { c("SSL_SESSION_up_ref", a[0]); kept = (Long) a[0]; return null; }); s.on("onNewSessionEstablished", (Hears) a -> { c("SSL_SESSION_up_ref", a[0]); held[0] = (Long) a[0]; return null; }); });
        run("held again", (c, s) -> { c.set("SSL_set_protocol_versions", 0x303, 0x303).set("SSL_set_session", kept); s.on("serverSessionRequested", (Hears) a -> { c("SSL_SESSION_up_ref", held[0]); return held[0]; }); });
        run("held not", (c, s) -> { c.set("SSL_set_protocol_versions", 0x303, 0x303).set("SSL_set_session", kept); });
        for (Object o : new Object[] {0, 16, 257, -1, 256}) for (Object p : new Object[] {16, 0, 300}) {
            Hears client = a -> { byte[] i = (byte[]) a[1], k = (byte[]) a[2]; say("room " + i.length + " " + k.length); i[0] = 'm'; i[1] = 'e'; k[0] = 5; return o; };
            Hears server = a -> { byte[] k = (byte[]) a[2]; say("room " + k.length); k[0] = 5; return p; };
            run("psk " + o + " " + p, (c, s) -> { c.set("SSL_set_protocol_versions", 0x303, 0x303).set("SSL_set_cipher_lists", (Object) new String[] {"PSK"}).set("set_SSL_psk_client_callback_enabled", true).on("clientPSKKeyRequested", client); s.set("set_SSL_psk_server_callback_enabled", true).set("SSL_use_psk_identity_hint", "a hint").on("serverPSKKeyRequested", server); });
        }
        for (boolean of : new boolean[] {false, true}) run("psk throws " + of, (c, s) -> { c.set("SSL_set_protocol_versions", 0x303, 0x303).set("SSL_set_cipher_lists", (Object) new String[] {"PSK"}).set("set_SSL_psk_client_callback_enabled", true).on("clientPSKKeyRequested", of ? (Hears) a -> { ((byte[]) a[2])[0] = 1; return 1; } : new Error("no")); s.set("set_SSL_psk_server_callback_enabled", true).on("serverPSKKeyRequested", new Error("none")); });
        for (int g : new int[] {415, 715, 716, 948, 965, 966}) run("group " + g, (c, s) -> { c.set("SSL_set1_groups", new int[] {g}); s.set("SSL_set1_groups", new int[] {966, 965, 948, 716, 715, 415}); });
        run("group again", (c, s) -> { c.set("SSL_set1_groups", new int[] {948, 715}); s.set("SSL_set1_groups", new int[] {715}); });
        run("splits", (c, s) -> { c.set("SSL_set_protocol_versions", 0x301, 0x301).set("SSL_set_cipher_lists", (Object) new String[] {"AES128-SHA"}).set("SSL_set_mode", 0x100L); });
        run("no creation", (c, s) -> { c.set("SSL_set_session_creation_enabled", false); });
        run("no creation 1.2", (c, s) -> { c.set("SSL_set_session_creation_enabled", false).set("SSL_set_protocol_versions", 0x303, 0x303); });
        run("no creation at server", (c, s) -> { s.set("SSL_set_session_creation_enabled", false); });
        // Out of order.
        Side x = new Side(false, cc), y = new Side(true, sc);
        says("read before", () -> x.reads(5));
        says("gave", () -> x.gives().length > 0);
        says("write before", () -> { int n = x.puts(new byte[3]); return n + " " + x.l("SSL_get_error", n); });
        says("shut before", () -> x.shuts());
        says("force before", () -> y.l("ENGINE_SSL_force_read", y.hears));
        says("export before", () -> x.l("SSL_export_keying_material", "a".getBytes(), null, 3));
        says("no callbacks", () -> x.l("ENGINE_SSL_do_handshake", (Object) null));
        says("no callbacks", () -> c("ENGINE_SSL_read_BIO_direct", x.s, null, x.bio, 1L, 5, null));
        says("no bio", () -> c("ENGINE_SSL_read_BIO_direct", x.s, null, 0L, 1L, 5, x.hears));
        says("no place", () -> c("ENGINE_SSL_read_BIO_direct", x.s, null, x.bio, 0L, 5, x.hears));
        says("no bio", () -> c("ENGINE_SSL_write_BIO_direct", x.s, null, 0L, 1L, 5, x.hears));
        says("nothing", () -> c("ENGINE_SSL_write_BIO_direct", x.s, null, x.bio, 1L, 0, x.hears) + " " + c("ENGINE_SSL_write_BIO_direct", x.s, null, x.bio, 1L, -1, x.hears));
        says("much", () -> y.takes(new byte[17 * 1024 + 1]) + " " + y.takes(new byte[17 * 1024]) + " " + y.takes(new byte[1]));
        says("zeros", () -> y.shakes());
        says("of 0", () -> c("ENGINE_SSL_shutdown", 0L, null, null));
        says("of 0", () -> c("ENGINE_SSL_do_handshake", 0L, null, null));
        says("no state", () -> { long n = (Long) c("SSL_new", cc, null); return c("ENGINE_SSL_do_handshake", n, null, x.hears); });
        for (String text : new String[] {"GET / HTTP/1.0\r\n\r\n", "CONNECT a:1 HTTP/1.0\r\n", "POST / HTTP", "hello there", "\u0016", "HEAD /"}) for (boolean of : new boolean[] {true, false}) { Side z = new Side(of, of ? sc : cc); says("text " + text.trim(), () -> { if (!of) z.shakes(); return z.takes(text.getBytes()) + " " + z.shakes(); }); }
    }
}
