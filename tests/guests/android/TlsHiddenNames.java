import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;

/** Hellos that hide another one. */
public class TlsHiddenNames {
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
        if (shakes(c, s, changes)) talks(c, s);
        c.about(); s.about(); hidden(c); hidden(s);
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

    static Changes changes;
    static void hidden(Side x) { says(x.who + " hidden", () -> x.l("SSL_ech_accepted") + " " + x.l("SSL_get0_ech_name_override") + " " + show(x.l("SSL_get0_ech_retry_configs"))); }

    static final byte[] KEY = fill(3), OTHER = fill(4), PUBLIC = un("5dfedd3b6bd47f6fa28ee15d969d5bb0ea53774d488bdaf9df1c6e0124b3ef22"), OTHERS = un("ac01b2209e86354fb853237b5de0f4fab13c7fcbf433a61c019369617fecf10b");
    static byte[] fill(int n) { byte[] b = new byte[32]; Arrays.fill(b, (byte) n); return b; }
    static byte[] all(Object... a) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (Object x : a) { if (x instanceof Integer) o.write((Integer) x); else { byte[] b = x instanceof String ? un((String) x) : (byte[]) x; o.write(b, 0, b.length); } } return o.toByteArray(); }
    static byte[] with(int size, Object... a) { byte[] b = all(a); byte[] n = new byte[size]; for (int i = 0; i < size; i++) n[i] = (byte) (b.length >> 8 * (size - 1 - i)); return all(n, b); }
    static byte[] config(int id, int kem, byte[] key, String suites, int longest, String name, String more) { return all("fe0d", with(2, id, kem >> 8, kem, with(2, key), with(2, suites), longest, with(1, name.getBytes()), with(2, more))); }
    static byte[] good(byte[] key) { return config(7, 0x20, key, "0001000100010003", 40, "front.example", ""); }
    static byte[] list(byte[]... a) { return with(2, (Object[]) a); }
    static final Sets READS = (c, s) -> { c.set("SSL_set1_ech_config_list", (Object) list(good(PUBLIC))).set("SSL_set_tlsext_host_name", "secret.example"); };
    static void server(byte[] key, byte[] config) { says("server", () -> c("SSL_CTX_ech_enable_server", sc, null, key, config)); }
    static void fresh() throws Throwable { sc = (Long) c("SSL_CTX_new"); c("SSL_CTX_set_session_id_context", sc, null, new byte[] {1}); }

    static int two(byte[] b, int at) { return (b[at] & 255) << 8 | b[at + 1] & 255; }
    static byte[] part(byte[] b, int from, int to) { return Arrays.copyOfRange(b, from, to); }
    /** The hello in one record: where an extension's body begins, or -1. */
    static int find(byte[] b, int kind) { int at = 5 + 4 + 34; at += 1 + b[at]; at += 2 + two(b, at); at += 1 + b[at]; at += 2; while (at < b.length) { if (two(b, at) == kind) return at + 4; at += 4 + two(b, at + 2); } return -1; }
    /** The same hello with another extension in the place of the one that hides. */
    static byte[] instead(byte[] b, byte[] held) {
        int at = find(b, 0xfe0d), size = two(b, at - 2), exts = 5 + 4 + 34; exts += 1 + b[exts]; exts += 2 + two(b, exts); exts += 1 + b[exts];
        byte[] e = all(part(b, exts + 2, at - 4), held == null ? "" : all("fe0d", with(2, held)), part(b, at + size, b.length));
        return all("160301", with(2, 1, with(3, part(b, 9, exts), with(2, e))));
    }
    /** What the client's first hello hides is this. */
    static Changes hides(byte[] inner) {
        return (server, flight, b) -> {
            if (server || flight != 0) return b;
            try {
                Object[] both = (Object[]) c("EVP_HPKE_CTX_setup_base_mode_sender_with_seed_for_testing", 0x20, 1, 1, PUBLIC, all("tls ech\0".getBytes(), good(PUBLIC)), fill(9));
                byte[] before = all(0, "0001000107", with(2, both[1]));
                byte[] zeros = instead(b, all(before, with(2, new byte[inner.length + 16])));
                byte[] sealed = (byte[]) c("EVP_HPKE_CTX_seal", both[0], inner, part(zeros, 9, zeros.length));
                return instead(b, all(before, with(2, sealed)));
            } catch (Throwable t) { throw new Error(t); }
        };
    }
    static byte[] hello(Object id, Object... exts) { return all("0303", fill(1), with(1, id), with(2, "1301"), "0100", with(2, exts), "0000000000"); }
    static byte[] ext(String kind, Object... held) { return all(kind, with(2, held)); }
    static void hiding(String what, byte[] inner) throws Throwable { changes = hides(inner); run("hides " + what, READS); changes = null; }
    static void replaced(String what, byte[] held) throws Throwable { changes = (server, flight, b) -> server || flight != 0 ? b : instead(b, held); run("held " + what, READS); changes = null; }

    static long kept;
    public static void main(String[] args) throws Throwable {
        begins();
        Side x = new Side(false, cc);
        byte[] g = good(PUBLIC), o = config(1, 0x10, PUBLIC, "00010001", 0, "a", ""), v = all("fe0a", with(2, 1, 2, 3));
        Object[][] lists = {{"none", new byte[0]}, {"empty", list()}, {"good", list(g)}, {"no list", g}, {"cut", part(list(g), 0, 20)}, {"rest", all(list(g), 0)}, {"two", list(g, o)}, {"other version", list(v)}, {"version and good", list(v, g)}, {"cut in", list(part(g, 0, 30))}, {"cut head", list(all("fe"))},
            {"no key", list(config(1, 0x20, new byte[0], "00010001", 0, "a", ""))}, {"no suites", list(config(1, 0x20, PUBLIC, "", 0, "a", ""))}, {"odd suites", list(config(1, 0x20, PUBLIC, "000100", 0, "a", ""))}, {"no name", list(config(1, 0x20, PUBLIC, "00010001", 0, "", ""))}, {"bad name", list(config(1, 0x20, PUBLIC, "00010001", 0, "-", ""))}, {"short ext", list(config(1, 0x20, PUBLIC, "00010001", 0, "a", "0000"))}, {"ext", list(config(1, 0x20, PUBLIC, "00010001", 0, "a", "00010000"))}, {"must ext", list(config(1, 0x20, PUBLIC, "00010001", 0, "a", "80010000"))}};
        for (Object[] l : lists) says("list " + l[0], () -> x.l("SSL_set1_ech_config_list", l[1]));
        says("list of 0", () -> c("SSL_set1_ech_config_list", 0L, null, null));
        says("server of 0", () -> c("SSL_CTX_ech_enable_server", 0L, null, null, null));
        server(null, null); server(KEY, null); server(new byte[31], g); server(KEY, new byte[0]); server(OTHER, g); server(KEY, all(g, 0)); server(KEY, v); server(KEY, config(7, 0x20, PUBLIC, "00010004", 0, "a", "")); server(KEY, config(7, 0x20, PUBLIC, "00020001", 0, "a", "")); server(KEY, config(7, 0x20, PUBLIC, "00010001", 0, "a", "00010000"));
        for (String n : new String[] {"1.2.3.4", "a.0x1F", "a.0x", "a.", ".a", "a..b", "a-.b", "a_b", "12a", "a.1", "1.a", "A-b.c"}) server(KEY, config(7, 0x20, PUBLIC, "00010001", 0, n, ""));
        says("keys", () -> { long k = (Long) c("SSL_ECH_KEYS_new"); c("SSL_ECH_KEYS_up_ref", k); c("SSL_ECH_KEYS_free", k); c("SSL_ECH_KEYS_free", k); return k != 0; });
        says("keys of 0", () -> c("SSL_ECH_KEYS_up_ref", 0L)); says("keys of 0", () -> c("SSL_ECH_KEYS_free", 0L));
        says("marshal", () -> c("SSL_marshal_ech_config", (short) 1, KEY, "a.b")); says("marshal retry", () -> c("SSL_ECH_KEYS_marshal_retry_configs", KEY));
        fresh();
        run("no keys at the server", READS);
        run("greases", (c, s) -> c.set("SSL_set_enable_ech_grease", true).set("SSL_set_tlsext_host_name", "a.host"));
        server(KEY, good(PUBLIC));
        for (int ver : new int[] {0x304, 0x303, 0x302}) run("read " + ver, (c, s) -> { READS.does(c, s); s.set("SSL_set_protocol_versions", 0x301, ver); });
        run("only new", (c, s) -> { READS.does(c, s); c.set("SSL_set_protocol_versions", 0x304, 0x304); });
        run("only old", (c, s) -> { READS.does(c, s); c.set("SSL_set_protocol_versions", 0x301, 0x303); });
        run("no name", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(good(PUBLIC))));
        run("alpn, ocsp", (c, s) -> { READS.does(c, s); c.set("setApplicationProtocols", true, un("02683208687474702f312e31")).set("SSL_enable_signed_cert_timestamps").set("SSL_enable_ocsp_stapling"); s.set("setApplicationProtocols", false, un("026832")).set("SSL_set_ocsp_response", new byte[] {1}); });
        run("again", (c, s) -> { READS.does(c, s); c.set("SSL_set1_groups", new int[] {948, 415}); s.set("SSL_set1_groups", new int[] {415}); });
        run("greases", (c, s) -> c.set("SSL_set_enable_ech_grease", true).set("SSL_set_tlsext_host_name", "a.host"));
        run("greases again", (c, s) -> { c.set("SSL_set_enable_ech_grease", true).set("SSL_set1_groups", new int[] {948, 415}); s.set("SSL_set1_groups", new int[] {415}); });
        run("greases 1.2", (c, s) -> { c.set("SSL_set_enable_ech_grease", true); s.set("SSL_set_protocol_versions", 0x303, 0x303); });
        run("none known", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(o)));
        run("none known, greases", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(o)).set("SSL_set_enable_ech_grease", true));
        run("bad key", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(good(new byte[32]))));
        run("short key", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(good(new byte[31]))));
        run("other key", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))));
        run("other id", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(config(8, 0x20, PUBLIC, "00010001", 0, "front.example", ""))));
        run("other suite", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(config(7, 0x20, PUBLIC, "00010002", 0, "front.example", ""))));
        run("other key again", (c, s) -> { c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))).set("SSL_set1_groups", new int[] {948, 415}); s.set("SSL_set1_groups", new int[] {415}); });
        run("refused, asks the client", (c, s) -> { c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))).set("setLocalCertsAndPrivateKey", chain(rc), rk); s.set("SSL_set_verify", 1); });
        run("refused, needs the client", (c, s) -> { c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))).set("setLocalCertsAndPrivateKey", chain(rc), rk); s.set("SSL_set_verify", 3); });
        run("refused 1.2, asks the client", (c, s) -> { c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))).set("setLocalCertsAndPrivateKey", chain(rc), rk); s.set("SSL_set_verify", 1).set("SSL_set_protocol_versions", 0x303, 0x303); });
        run("refused, wrong certificate", (c, s) -> c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))).on("verifyCertificateChain", new java.security.cert.CertificateException("no")));
        for (int i = 0; i < 3; i++) { int n = i; run("session " + i, (c, s) -> { READS.does(c, s); for (Side y : new Side[] {c, s}) y.set("SSL_clear_options", 0x4000L).set("SSL_set1_groups", n == 2 && y == s ? new int[] {415} : new int[] {948, 415}); if (kept != 0) c.set("SSL_set_session", kept); c.on("onNewSessionEstablished", (Hears) a -> { c("SSL_SESSION_up_ref", a[0]); kept = (Long) a[0]; return null; }); }); }
        run("session refused", (c, s) -> { READS.does(c, s); c.set("SSL_set1_ech_config_list", (Object) list(good(OTHERS))).set("SSL_set_session", kept).set("SSL_clear_options", 0x4000L); s.set("SSL_clear_options", 0x4000L); });
        replaced("nothing", new byte[0]); replaced("not there", null); replaced("inner", un("01")); replaced("inner rest", un("0100")); replaced("other", un("02")); replaced("short", un("00000100")); replaced("no sizes", un("000001000107")); replaced("nothing in it", un("000001000107" + "00000000"));
        byte[] in = ext("fe0d", 1), ver = ext("002b", "020304"), of = ext("fd00", with(1, "000a000d0033002d"));
        hiding("well", hello("", in, ver, of));
        hiding("whole", hello("", in, ver, ext("000a", "0002001d"), ext("000d", "00020804"), ext("0033", with(2, "001d", with(2, PUBLIC))), ext("002d", "0101")));
        hiding("name", hello("", in, ext("0000", with(2, 0, with(2, "b.host".getBytes()))), ver, of));
        hiding("no hello", new byte[20]); hiding("nothing", new byte[0]); hiding("more behind", all(hello("", in, ver, of), 1)); hiding("no extensions", hello("")); hiding("none at all", all("0303", fill(1), 0, with(2, "1301"), "0100"));
        hiding("an id", hello("05", in, ver, of)); hiding("twice", hello("", in, in, ver, of));
        for (String l : new String[] {"", "0", "000a0", "fe0d", "000d000a", "000a1234", "000a000a", "002b", "0000"}) if (l.length() % 2 == 0) hiding("of outer " + l, hello("", in, ver, ext("fd00", with(1, l))));
        hiding("of outer, odd", hello("", in, ver, ext("fd00", with(1, "000a00")))); hiding("of outer, rest", hello("", in, ver, ext("fd00", with(1, "000a"), 0))); hiding("of outer, no size", hello("", in, ver, ext("fd00"))); hiding("of outer, not first", hello("", in, ver, ext("000a", "0002001d"), ext("fd00", with(1, "000a"))));
        hiding("not said", hello("", ver, of)); hiding("said as outer", hello("", ext("fe0d", 0), ver, of)); hiding("said with more", hello("", ext("fe0d", "0100"), ver, of)); hiding("no versions", hello("", in, of));
        for (String w : new String[] {"", "00", "0203", "0103", "03030403", "0403040303", "04030403", "0403040305", "020305", "0403047f1c", "02feff", "0203040500"}) hiding("versions " + w, hello("", in, ext("002b", w), of));
        System.exit(0);
    }
}
