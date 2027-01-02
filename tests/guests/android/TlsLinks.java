import java.io.*;
import java.lang.reflect.*;
import java.util.*;

/** What a connection of TLS is told to be like, and what it tells of itself. */
/** What can be asked of and set on contexts and connections of TLS, and what each refuses. */
public class TlsLinks {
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
    static long ctx, s;
    static Object l(String name, Object... a) throws Throwable {
        Object[] b = new Object[a.length + 2]; b[0] = s; System.arraycopy(a, 0, b, 2, a.length); return c(name, b);
    }
    static String names(Object[] a) { return a.length + " " + Arrays.asList(a); }
    static String suites() throws Throwable { String t = ""; for (long x : (long[]) l("SSL_get_ciphers")) t += c("SSL_CIPHER_get_kx_name", x) + " "; return t; }
    public static void main(String[] args) throws Throwable {
        for (Method m : Class.forName(P + "NativeCrypto").getDeclaredMethods()) { m.setAccessible(true); all.put(m.getName() + m.getParameterCount(), m); }
        ctx = (Long) c("SSL_CTX_new"); s = (Long) c("SSL_new", ctx, null);
        for (String n : new String[] {"", "ALL", "DEFAULT", "HIGH:!aRSA", "nonsense", "ALL:nonsense", "!ALL", "kRSA", "ECDHE+AES", "@STRENGTH", "ALL:@STRENGTH", "TLS_RSA_WITH_AES_128_CBC_SHA", "[AES128-SHA|AES256-SHA]:PSK", "+", ":", "AES128-SHA:-AES128-SHA", "TLS_AES_128_GCM_SHA256", "3DES"}) says("names " + n, () -> names((Object[]) c("get_cipher_names", n)));
        for (String n : new String[] {"SSL_CTX_free", "SSL_new"}) says(n, () -> c(n, 0L, null));
        says("ctx timeout", () -> c("SSL_CTX_set_timeout", 0L, null, 1L));
        for (long n : new long[] {5, 0, -1, 1L << 32, 7}) says("ctx timeout " + n, () -> c("SSL_CTX_set_timeout", ctx, null, n));
        for (int n : new int[] {-1, 0, 32, 33}) says("ctx id " + n, () -> c("SSL_CTX_set_session_id_context", ctx, null, n < 0 ? null : new byte[n]));
        says("new of 0", () -> c("SSL_CTX_set_session_id_context", 0L, null, null));
        String[] plain = {"SSL_get_mode", "SSL_get_options", "SSL_get_signed_cert_timestamp_list", "SSL_get_ocsp_response", "SSL_get_tls_unique", "SSL_get_ciphers", "SSL_session_reused", "SSL_get_servername", "SSL_get_current_cipher", "SSL_get_version", "SSL_get_curve_name", "SSL_get0_peer_certificates", "SSL_get_shutdown", "SSL_get_time", "SSL_get_timeout", "SSL_session_id", "SSL_pending_readable_bytes", "SSL_max_seal_overhead", "getApplicationProtocol", "SSL_get0_ech_name_override", "SSL_get0_ech_retry_configs", "SSL_ech_accepted", "SSL_get1_session", "SSL_enable_signed_cert_timestamps", "SSL_enable_ocsp_stapling", "SSL_accept_renegotiations", "SSL_interrupt", "SSL_set_connect_state", "SSL_set_accept_state"};
        for (String n : plain) { says(n, () -> l(n)); says(n + " of 0", () -> c(n, 0L, null)); }
        says("free 0", () -> c("SSL_free", 0L, null));
        says("seal now", () -> l("SSL_max_seal_overhead"));
        says("suites", () -> suites());
        for (long m : new long[] {0, 0x100, -1, 1L << 33}) says("mode " + m, () -> l("SSL_set_mode", m) + " " + l("SSL_clear_mode", m) + " " + l("SSL_get_mode"));
        for (long m : new long[] {0, 0x4000, 0x400000, -1, 1L << 33}) says("options " + m, () -> l("SSL_set_options", m) + " " + l("SSL_clear_options", m) + " " + l("SSL_get_options"));
        says("mode of 0", () -> c("SSL_set_mode", 0L, null, 1L));
        for (int[] v : new int[][] {{0, 0}, {0x301, 0x304}, {0x300, 0x303}, {0x303, 0x301}, {0x305, 0}, {0x10303, 0x303}, {-1, -1}}) { says("versions " + v[0] + " " + v[1], () -> l("SSL_set_protocol_versions", v[0], v[1])); says(" seal", () -> l("SSL_max_seal_overhead")); }
        for (String[] n : new String[][] {null, {}, {"AES128-SHA"}, {"nonsense"}, {null}, {"AES128-SHA", "nonsense"}, {"ECDHE-RSA-AES128-GCM-SHA256", "TLS_RSA_WITH_AES_128_CBC_SHA", "PSK-AES128-CBC-SHA"}, {"TLS_AES_128_GCM_SHA256"}, {""}, {"ALL"}, {"AES128-SHA", null}}) { says("lists " + Arrays.toString(n), () -> l("SSL_set_cipher_lists", (Object) n)); says(" suites", () -> suites()); }
        says("kx of 0", () -> c("SSL_CIPHER_get_kx_name", 0L));
        for (int[] g : new int[][] {null, {}, {29}, {948}, {415, 715, 716, 948, 965}, {415, 415}, {0}, {-1}, {966}}) says("groups " + Arrays.toString(g), () -> l("SSL_set1_groups", g));
        says("groups of 0", () -> c("SSL_set1_groups", 0L, null, null));
        String longOne = ""; for (int i = 0; i < 256; i++) longOne += "a";
        for (String n : new String[] {null, "", "a.b", "a\0b", "\u00e9", longOne, longOne.substring(1)}) { says("name " + n, () -> l("SSL_set_tlsext_host_name", n)); says(" name", () -> l("SSL_get_servername")); }
        for (String n : new String[] {null, "", "hint", longOne.substring(128), longOne.substring(127)}) says("hint " + n, () -> l("SSL_use_psk_identity_hint", n));
        for (String n : new String[] {null, "", "00", "0161", "026832", "02683208687474702f312e31", "0261"}) { says("alpn " + n, () -> l("setApplicationProtocols", true, n == null ? null : un(n))); says("alpn server " + n, () -> l("setApplicationProtocols", false, n == null ? null : un(n))); }
        says("selector", () -> l("setHasApplicationProtocolSelector", true));
        for (String n : new String[] {null, "", "00", "0000", "0003000161", "000300016162", "00020000"}) says("scts " + n, () -> l("SSL_set_signed_cert_timestamp_list", n == null ? null : un(n)));
        for (String n : new String[] {null, "", "00"}) says("ocsp " + n, () -> l("SSL_set_ocsp_response", n == null ? null : un(n)));
        for (long t : new long[] {5000, 0, -1}) says("timeout " + t, () -> l("SSL_set_timeout", t) + " " + l("SSL_get_timeout"));
        says("psk", () -> l("set_SSL_psk_client_callback_enabled", true) + " " + l("set_SSL_psk_server_callback_enabled", true));
        says("verify", () -> l("SSL_set_verify", 3));
        says("creation", () -> l("SSL_set_session_creation_enabled", false) + " " + l("SSL_get_mode") + " " + l("SSL_set_session_creation_enabled", true) + " " + l("SSL_get_mode"));
        says("grease", () -> l("SSL_set_enable_ech_grease", true));
        says("ech", () -> l("SSL_set1_ech_config_list", (Object) null));
        says("ech server", () -> c("SSL_CTX_ech_enable_server", ctx, null, null, null));
        says("ech server", () -> c("SSL_CTX_ech_enable_server", ctx, null, new byte[1], null));
        says("fips", () -> c("usesBoringSsl_FIPS_mode"));
        Object ek = ref("EVP_PKEY", c("EVP_parse_private_key", un(EK))), rk = ref("EVP_PKEY", c("EVP_parse_private_key", un(RK)));
        byte[] ec = un(EC), rc = un(RC);
        says("certs null", () -> l("setLocalCertsAndPrivateKey", null, null));
        says("certs none", () -> l("setLocalCertsAndPrivateKey", new byte[0][], null));
        says("certs no key", () -> l("setLocalCertsAndPrivateKey", new byte[][] {ec}, null));
        says("certs null one", () -> l("setLocalCertsAndPrivateKey", new byte[][] {null}, ek));
        says("certs bad", () -> l("setLocalCertsAndPrivateKey", new byte[][] {new byte[3]}, ek));
        says("certs other", () -> l("setLocalCertsAndPrivateKey", new byte[][] {ec}, rk));
        says("certs other", () -> l("setLocalCertsAndPrivateKey", new byte[][] {rc}, ek));
        says("certs ec", () -> l("setLocalCertsAndPrivateKey", new byte[][] {ec}, ek));
        says("certs rsa", () -> l("setLocalCertsAndPrivateKey", new byte[][] {rc, ec}, rk));
        for (byte[][] n : new byte[][][] {null, {}, {null}, {{1, 2}}, {{0x30, 0}}}) says("cas " + show(n), () -> l("SSL_set_client_CA_list", (Object) n));
        for (int n : new int[] {0x401, 0x403, 0x503, 0x804, 0x807, 0x201, 0x203, 0x904, 0, -1, 0x809, 0x420}) says("key type " + n, () -> c("SSL_get_signature_algorithm_key_type", n));
        says("keying", () -> l("SSL_export_keying_material", null, null, 3));
        says("keying", () -> l("SSL_export_keying_material", new byte[3], null, 3));
        for (String n : new String[] {"SSL_SESSION_session_id", "SSL_SESSION_get_time", "SSL_SESSION_get_timeout", "SSL_SESSION_get_version", "SSL_SESSION_cipher", "SSL_SESSION_should_be_single_use", "SSL_SESSION_up_ref", "SSL_SESSION_free", "i2d_SSL_SESSION"}) says(n, () -> c(n, 0L));
        for (String n : new String[] {null, "", "3000", "3003020101", "300602010102020304"}) says("session " + n, () -> c("d2i_SSL_SESSION", n == null ? null : un(n)));
        says("set session", () -> l("SSL_set_session", 0L));
        for (int n : new int[] {1, 0, -1}) says("error " + n, () -> l("SSL_get_error", n));
        says("clear", () -> c("SSL_clear_error"));
        says("bio of 0", () -> c("SSL_BIO_new", 0L, null));
        says("pending of 0", () -> c("SSL_pending_written_bytes_in_BIO", 0L));
        long bio = (Long) l("SSL_BIO_new");
        says("pending", () -> c("SSL_pending_written_bytes_in_BIO", bio));
        says("error", () -> l("SSL_get_error", -1));
        says("bio again", () -> (Long) l("SSL_BIO_new") != 0);
        says("free", () -> l("SSL_free") + " " + c("SSL_CTX_free", ctx, null));
    }
}
