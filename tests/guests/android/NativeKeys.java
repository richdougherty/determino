import java.lang.reflect.*;
import java.util.Arrays;
import java.nio.*;
/** Each of the library's own calls about keys, with what is right and what is wrong. The keys are made up. */
public class NativeKeys {
    static final String RSA1 = "30820278020100300d06092a864886f70d0101010500048202623082025e02010002818100b4eddb970d435ec6cb28a37293bb0fa72e863bb3012b782692a92e4f8586ed12640d39fffeaca7025b3c2f9b7d6b622b5d079eddc5f94cf4e4ec4e595343bc895bd450000d4f86e13d259da7e2c0920e900a27dbac3c79ae89a188eb9d1c2f070b8bba25f8de90bc0ae4d88da21dbcf1181908946838a785f5575dbeac5b969f0203010001028181008e9803ffd979264220ad879beea8781eb7c11d5de7e71d8bb0fcdb3ddb2bcabe3ad25dcacf29bd7a52f36d45eba3ed3be5d6f2b330ab59a68ca15ce273882816fa561d5cc415a2dbcab2ffa3668bd4d3c74f54775aee0bacfa7e00237686b8617d67fb8d00f5675766c305ba9dd77cf732ad8521d9c03fd09018f4554a250459024100db819090962af79dce52ad71eaa14b966a9ec8e17bc37533f12e7757ca44b26e244fae1ced821f2930b818eaac49435815484bb010d46e22af390bf27cf07745024100d30269755621af6b04358b066e9a349f9b9e228d17e5aeaa27ddc546f79f316b1f61f2c867fcf7d8cbae2bccf3d8d01008cb4bf6ff6423199cf9cb4a8b77529302410080b8da2defe20293680ad3eb99cc3ca7589f04ee35c5c9554c7a1342483b40e79623a3d712f0db952c1cc97fd4c8a1d565a59fbd002192f4840cd014c36fc081024056473d31b21731efd317c591cab598e0ce3399b3115b63d0c55e43a4e1e920bec965366d453fc563cadc9ba240ee9d1c814c06f2a6b89e3581df0d859c831cab024100ab88c5be37b524de24291b7ec9839a048fb3886cd31748c40796b123d462429f307ed78587c1df4667ded1ebaf77a22965c7346945639f0643ec2096b1b3c668";
    static final String RSA1P = "30819f300d06092a864886f70d010101050003818d0030818902818100b4eddb970d435ec6cb28a37293bb0fa72e863bb3012b782692a92e4f8586ed12640d39fffeaca7025b3c2f9b7d6b622b5d079eddc5f94cf4e4ec4e595343bc895bd450000d4f86e13d259da7e2c0920e900a27dbac3c79ae89a188eb9d1c2f070b8bba25f8de90bc0ae4d88da21dbcf1181908946838a785f5575dbeac5b969f0203010001";
    static final String RSA1T = "3082025e02010002818100b4eddb970d435ec6cb28a37293bb0fa72e863bb3012b782692a92e4f8586ed12640d39fffeaca7025b3c2f9b7d6b622b5d079eddc5f94cf4e4ec4e595343bc895bd450000d4f86e13d259da7e2c0920e900a27dbac3c79ae89a188eb9d1c2f070b8bba25f8de90bc0ae4d88da21dbcf1181908946838a785f5575dbeac5b969f0203010001028181008e9803ffd979264220ad879beea8781eb7c11d5de7e71d8bb0fcdb3ddb2bcabe3ad25dcacf29bd7a52f36d45eba3ed3be5d6f2b330ab59a68ca15ce273882816fa561d5cc415a2dbcab2ffa3668bd4d3c74f54775aee0bacfa7e00237686b8617d67fb8d00f5675766c305ba9dd77cf732ad8521d9c03fd09018f4554a250459024100db819090962af79dce52ad71eaa14b966a9ec8e17bc37533f12e7757ca44b26e244fae1ced821f2930b818eaac49435815484bb010d46e22af390bf27cf07745024100d30269755621af6b04358b066e9a349f9b9e228d17e5aeaa27ddc546f79f316b1f61f2c867fcf7d8cbae2bccf3d8d01008cb4bf6ff6423199cf9cb4a8b77529302410080b8da2defe20293680ad3eb99cc3ca7589f04ee35c5c9554c7a1342483b40e79623a3d712f0db952c1cc97fd4c8a1d565a59fbd002192f4840cd014c36fc081024056473d31b21731efd317c591cab598e0ce3399b3115b63d0c55e43a4e1e920bec965366d453fc563cadc9ba240ee9d1c814c06f2a6b89e3581df0d859c831cab024100ab88c5be37b524de24291b7ec9839a048fb3886cd31748c40796b123d462429f307ed78587c1df4667ded1ebaf77a22965c7346945639f0643ec2096b1b3c668";
    static final String RSA1R = "30818902818100b4eddb970d435ec6cb28a37293bb0fa72e863bb3012b782692a92e4f8586ed12640d39fffeaca7025b3c2f9b7d6b622b5d079eddc5f94cf4e4ec4e595343bc895bd450000d4f86e13d259da7e2c0920e900a27dbac3c79ae89a188eb9d1c2f070b8bba25f8de90bc0ae4d88da21dbcf1181908946838a785f5575dbeac5b969f0203010001";
    static final String RSA2 = "308204bd020100300d06092a864886f70d0101010500048204a7308204a3020100028201010092faf05960ea4a5b2a96b5fe2a45b2fe998e92b835b1db010a7154c29de825bc58b9623b04cfbfaab0e4a10146b5b6a0853aaa9c7d5de566aa62eafac26b240340a74160836ed787f4314be3fd77b267095937e76d61088b1137315accd814d54c1607bf214e64e7dd9177275a870adf2d77d3f8903dbf785eba7308fa7bf61db628fdd7ff479ad0aad00c59133803ca03eafffe63f675f08d3e5f3dead4e299aeeb9fd489f72b909135f76a9d6f8af7dd3463c7fa002d8e4b75f4d0d7d915d7cb9086a0109b851c60f047d152185b536b7eb61278ddeb7aac0190ee53cc611f9d1d1c4b5b666d635eecda11e1922f45d87a88617fd59de311b29fd9772e03030203010001028201000a6246944d5e99338214f990bad1f55896f91a4736aa34ff1ae61ef9837a90f9a50077e35d654cd970ce075ecca3dc02ac325e125860c7a200b2eda31af030b036fec32a290a64bde413fc5d842f40c028a5b4c2e2cf94cc6ef92553b54300d5380cacf749c873db43b690fdf9441cb672278addda5935ddd519baeb8889a2bd7e7bd8ed3e3bca8ca920078bd3c1b46810a6ea755ad1d600196029bca07214ea33d013df123c527014d6ad138139b45e6b1591354f0102a7e1f4b2e24b4ca954a388f0275f062240f031a5fa805954bf4855a2cbc71272c3df6fb0a518278e74de5722ca265d4ba0cd7d2c319ccf8c302a46f7f56d109a6c01755bc6809b8c3d02818100ca102b27095dc0f8b2674555c0faf4c3b2f6f74a709882b890bd5e845147e528016b63a8bac9d32dc3abac566885d30aefbec5f4854170c410d526a6f4ef1e265e544962433d92fdd03a1a3ab87af92a534d0e45eee6c5a1dfa74a7e8833dcec0d0ea52154df9dd76e7951d64ed2c048b3ac26dc645947cffa9e8eb7ccbbc30f02818100ba36b87264ec6b0d34a65da0fe5f60975a372baad0f62fee76e52ae85b97046722df209fc99a452e84a4154d7aa6900ad097307fd94302fdcc17f2298758d88d3f11377043d1b58e67cfbb8bfd656a7fcb32c0076c460e8424166fd46c74ae8fecdd9de93e6fbb30b603aa3b8a986c0bf2a36425ec4f2a18bc860d36abc030cd02818100ac3d4c0b6278805d7df579acb76b33e8fd4c774f04db7bd247cea41ab60e4acfe725db35a0c31938116aece45b0477f90293e3b9a33d3d1a641ecd6bd3ad604de46a8483363dee665c70aa9b1355ffbe8c734a8f622d6499af43b2c458e59c93ba2d99a4e7ec1567e5cb946ed191e44614a1d21e5b8b9f2331c6a671161b971102818008e85b3465ad8585713250224668cb9711e2b7bd0917edbd0b84f4e37e961fc8cb3b3f35459092a4a205b35b2c75d14823284852a552f64eabb7ad86dd099bfa4dbd0618e1b5a368b780916925eaf7083bf1268c745a79914aa4a41ed63d52a861dd4c137f401b053e7fb861f6c449cedc818265ea02f371917b1c20b46092350281805b1bbd5f6e023ab2d34f797e07a7ddf7e98e45ffe64b09339b6b5cd5a0c4c2c76d71168a8828965421bef7e3cf4e905c1ee2347886ead6122d76e78c93a9a1fa6a3b432588dcbb66b7216e1e3d9ae50365f86888fa1d0d1a9d4ab5abc02c224a663121924f30a9712389fe790c539dde145a9625d92d30575d2f9af373b2685a";
    static final String RSA2P = "30820122300d06092a864886f70d01010105000382010f003082010a028201010092faf05960ea4a5b2a96b5fe2a45b2fe998e92b835b1db010a7154c29de825bc58b9623b04cfbfaab0e4a10146b5b6a0853aaa9c7d5de566aa62eafac26b240340a74160836ed787f4314be3fd77b267095937e76d61088b1137315accd814d54c1607bf214e64e7dd9177275a870adf2d77d3f8903dbf785eba7308fa7bf61db628fdd7ff479ad0aad00c59133803ca03eafffe63f675f08d3e5f3dead4e299aeeb9fd489f72b909135f76a9d6f8af7dd3463c7fa002d8e4b75f4d0d7d915d7cb9086a0109b851c60f047d152185b536b7eb61278ddeb7aac0190ee53cc611f9d1d1c4b5b666d635eecda11e1922f45d87a88617fd59de311b29fd9772e03030203010001";
    static final String EC224 = "3078020100301006072a8648ce3d020106052b810400210461305f020101041cd0d2826a6eef50a13f0280101fb380812e7eabfc5c068e4402a6dbeaa13c033a00043315d663da302cd937d92048d4d3e7faef05f9b339960e7d4f2302d942b04d6880b0f5f747c2b0960a443c8cf76db7c2b004c6192670bfac";
    static final String EC224P = "304e301006072a8648ce3d020106052b81040021033a00043315d663da302cd937d92048d4d3e7faef05f9b339960e7d4f2302d942b04d6880b0f5f747c2b0960a443c8cf76db7c2b004c6192670bfac";
    static final String EC256 = "308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b02010104207abacd936b7301ce4582cf3a7d2231d8ec46e1df24dc28c8595837f1f6857f89a14403420004af214a3b7606f28c45ca228a6a76ec8041fccfbea4238f3d1b02b0fd3db35995efd9effdf0de72fcbb742fa5098a21bb4d2f02d22538d16b1b143b612618c721";
    static final String EC256P = "3059301306072a8648ce3d020106082a8648ce3d03010703420004af214a3b7606f28c45ca228a6a76ec8041fccfbea4238f3d1b02b0fd3db35995efd9effdf0de72fcbb742fa5098a21bb4d2f02d22538d16b1b143b612618c721";
    static final String EC256T = "307702010104207abacd936b7301ce4582cf3a7d2231d8ec46e1df24dc28c8595837f1f6857f89a00a06082a8648ce3d030107a14403420004af214a3b7606f28c45ca228a6a76ec8041fccfbea4238f3d1b02b0fd3db35995efd9effdf0de72fcbb742fa5098a21bb4d2f02d22538d16b1b143b612618c721";
    static final String EC256U = "04af214a3b7606f28c45ca228a6a76ec8041fccfbea4238f3d1b02b0fd3db35995efd9effdf0de72fcbb742fa5098a21bb4d2f02d22538d16b1b143b612618c721";
    static final String EC256C = "03af214a3b7606f28c45ca228a6a76ec8041fccfbea4238f3d1b02b0fd3db35995";
    static final String EC384 = "3081b6020100301006072a8648ce3d020106052b8104002204819e30819b020101043042a74953a75413e557da5aa9e98fe55b85553ad6cb40f59d467777cf17033712ca3260dffe17eff65c04ee8539c736a1a16403620004a81326b8a8d782d44dae8897e9b08484c8c65954be64633dd52ca03b582c4fa8ebcee7ac173ea074c532cff3b0552d5fa4f02f4d73afc8b58969596f2a54fd1cde00d661b6ce14ded3fb35f531d609e42396f60407745f524b92c0ff8e9a2f9a";
    static final String EC384P = "3076301006072a8648ce3d020106052b8104002203620004a81326b8a8d782d44dae8897e9b08484c8c65954be64633dd52ca03b582c4fa8ebcee7ac173ea074c532cff3b0552d5fa4f02f4d73afc8b58969596f2a54fd1cde00d661b6ce14ded3fb35f531d609e42396f60407745f524b92c0ff8e9a2f9a";
    static final String EC521 = "3081ee020100301006072a8648ce3d020106052b810400230481d63081d3020101044201668bd0fb8f24c83143a65e88305d9b4245df503519d7bced69e778c57abede449d4fd4b0c478f58c074f7d2e21da3c185820fbb570ddbf0d73333c40ad85da7222a18189038186000401384a55dfac595fb088cd296f509edd2a85a94c630e5731aa195e16783cd8604bf9f281beba9b9f80d77617b3faf06e68a29f4025f546731ec7c5086f931c5e89f8009dd4c81401500c45d35ef1465b8419b8048ede7f624de835cf860da862d88f4c5fff314e5df8e9a2af210aef2878c966e929ae1f96a77d729e4d3c7408957ede53";
    static final String EC521P = "30819b301006072a8648ce3d020106052b81040023038186000401384a55dfac595fb088cd296f509edd2a85a94c630e5731aa195e16783cd8604bf9f281beba9b9f80d77617b3faf06e68a29f4025f546731ec7c5086f931c5e89f8009dd4c81401500c45d35ef1465b8419b8048ede7f624de835cf860da862d88f4c5fff314e5df8e9a2af210aef2878c966e929ae1f96a77d729e4d3c7408957ede53";
    static final String K1 = "308184020100301006072a8648ce3d020106052b8104000a046d306b02010104209a07d2fae8724bed4430a507a7613a47b323be3fd133d0fee341c784a2a14ac3a14403420004cb30567e9074c633c4fd4aadf1f72023a2c5d25ab49454cf4b4df4a8b1757fdd09b852569e255ad96002e79ca4f8fcb6068189b7dbe6f9593d9a554cb820efbb";
    static final String K1P = "3056301006072a8648ce3d020106052b8104000a03420004cb30567e9074c633c4fd4aadf1f72023a2c5d25ab49454cf4b4df4a8b1757fdd09b852569e255ad96002e79ca4f8fcb6068189b7dbe6f9593d9a554cb820efbb";
    static final String ED = "302e020100300506032b6570042204204d75dd18deefa90f9ce7e41c51e7df8ccc12813dc4a1575aad8558e8eb219ef4";
    static final String EDP = "302a300506032b6570032100d55f2d083b02a87f6edeb377fd8d7e1cf95292152092037490dd4cb0215bc6e2";
    static final String X = "302e020100300506032b656e042204200027f717923e8ffdc4d6e9fba123f629c594543d63b39e0678d8d2857c159548";
    static final String XP = "302a300506032b656e032100ef2f441033b511855a1b8c8cb4d07cc5b40e8efe9c58e4abaab90ac930151060";

    static String hex(byte[] all) {
        if (all == null) return "null";
        StringBuilder s = new StringBuilder();
        for (byte b : all) s.append(String.format("%02x", b));
        return s.toString();
    }
    static byte[] un(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
    static byte[] text(int n) {
        byte[] all = new byte[n];
        for (int i = 0; i < n; i++) all[i] = (byte) (i * 7 + 3);
        return all;
    }
    interface Act { Object does() throws Throwable; }
    static String show(Object o) {
        if (o instanceof byte[]) return hex((byte[]) o);
        if (o instanceof byte[][]) { String s = "["; for (byte[] b : (byte[][]) o) s += hex(b) + ", "; return s + "]"; }
        if (o instanceof Long) return (Long) o == 0 ? "0L" : "an object";
        return String.valueOf(o);
    }
    static String wrong(Throwable t) {
        String s = t.toString();
        for (t = t.getCause(); t != null; t = t.getCause()) s += " by " + t;
        return s;
    }
    static void says(String what, Act act) {
        String said;
        try { said = show(act.does()); } catch (Throwable t) { said = wrong(t); }
        System.out.println(what + ": " + said);
    }

    static final String P = "com.android.org.conscrypt.";
    static Method[] all;
    static Object ref(String kind, long address) throws Throwable {
        Constructor<?> c = Class.forName(P + "NativeRef$" + kind).getDeclaredConstructor(long.class);
        c.setAccessible(true);
        Object o = c.newInstance(address);
        keep.add(o);
        return o;
    }
    static java.util.ArrayList<Object> keep = new java.util.ArrayList<>();
    static Object c(String name, Object... a) throws Throwable {
        for (Method m : all) if (m.getName().equals(name) && m.getParameterCount() == a.length) {
            m.setAccessible(true);
            try { return m.invoke(null, a); } catch (InvocationTargetException e) { throw e.getCause(); }
        }
        throw new Error("no " + name + " of " + a.length);
    }
    static void t(String name, Object... a) { says(name, () -> c(name, a)); }
    static Object priv(String h) throws Throwable { return ref("EVP_PKEY", (Long) c("EVP_parse_private_key", (Object) un(h))); }
    static Object pub(String h) throws Throwable { return ref("EVP_PKEY", (Long) c("EVP_parse_public_key", (Object) un(h))); }
    static Object sum() throws Throwable { return ref("EVP_MD_CTX", (Long) c("EVP_MD_CTX_create")); }
    static long md(String n) throws Throwable { return (Long) c("EVP_get_digestbyname", n); }
    static byte[] big(String n) { return new java.math.BigInteger(n, 16).toByteArray(); }

    public static void main(String[] args) throws Throwable {
        all = Class.forName(P + "NativeCrypto").getDeclaredMethods();
        String[] names = {"RSA1", "RSA2", "EC224", "EC256", "EC384", "EC521", "ED", "X"};
        String[] ks = {RSA1, RSA2, EC224, EC256, EC384, EC521, ED, X}, ps = {RSA1P, RSA2P, EC224P, EC256P, EC384P, EC521P, EDP, XP};
        Object[] k = new Object[8], p = new Object[8];
        for (int i = 0; i < 8; i++) {
            System.out.println("-- " + names[i]);
            Object a = k[i] = priv(ks[i]), b = p[i] = pub(ps[i]);
            for (String n : new String[] {"EVP_PKEY_type", "EVP_PKEY_print_public", "EVP_PKEY_print_params", "EVP_marshal_private_key", "EVP_marshal_public_key", "EVP_PKEY_get_raw_private_key", "EVP_PKEY_get_raw_public_key", "RSA_size", "get_RSA_public_params", "get_RSA_private_params", "ECDSA_size", "EC_KEY_get1_group", "EC_KEY_get_private_key", "EC_KEY_get_public_key", "EVP_PKEY_encrypt_init", "EVP_PKEY_decrypt_init"}) {
                t(n, a);
                t(n, b);
            }
            says("same private", () -> Arrays.equals((byte[]) c("EVP_marshal_private_key", a), un(ks[java.util.Arrays.asList(k).indexOf(a)])));
            t("EVP_PKEY_cmp", a, b);
            for (Object o : k) if (o != null) t("EVP_PKEY_cmp", a, o);
        }
        System.out.println("-- null");
        for (String n : new String[] {"EVP_PKEY_type", "EVP_PKEY_print_public", "EVP_marshal_private_key", "EVP_marshal_public_key", "RSA_size", "get_RSA_public_params", "EC_KEY_get1_group", "EVP_parse_private_key", "EVP_parse_public_key", "EVP_raw_X25519_private_key", "EC_GROUP_new_by_curve_name", "EC_GROUP_get_curve_name", "EC_KEY_marshal_curve_name", "EC_KEY_parse_curve_name", "EC_POINT_new", "EC_KEY_generate_key", "wrap_RSA_private_key_pkcs8", "wrap_RSA_public_key_x509", "unwrap_RSA_private_key_pkcs8", "wrap_EC_private_key_pkcs8", "unwrap_EC_public_key_x509", "ECDSA_size", "EVP_PKEY_encrypt_init", "EVP_DigestSignFinal"}) t(n, new Object[] {null});
        t("EVP_PKEY_cmp", k[0], null);
        t("EVP_PKEY_cmp", null, k[0]);
        System.out.println("-- parse");
        for (String h : new String[] {"", "00", "3000", RSA1 + "00", RSA1P + "00", RSA1.substring(0, 200), ED, EDP, X, EC256, K1, K1P, EC256T, RSA1T, RSA1R, EC256P.replace("2a8648ce3d030107", "2a8648ce3d030106")}) {
            System.out.println(h.length() > 40 ? h.substring(0, 40) + " " + h.length() : h);
            for (String n : new String[] {"EVP_parse_private_key", "EVP_parse_public_key", "EVP_raw_X25519_private_key", "wrap_RSA_private_key_pkcs8", "wrap_RSA_public_key_x509", "unwrap_RSA_private_key_pkcs8", "unwrap_RSA_public_key_x509", "wrap_EC_private_key_pkcs8", "unwrap_EC_private_key_pkcs8", "unwrap_EC_public_key_x509"}) t(n, (Object) un(h));
            for (int[] l : new int[][] {{949}, {948}, {949, 948}, {6}, {}}) {
                t("EVP_PKEY_from_private_key_info", un(h), l);
                t("EVP_PKEY_from_subject_public_key_info", un(h), l);
            }
        }
        for (String n : new String[] {"prime256v1", "secp256r1", "secp384r1", "x", null}) for (String h : new String[] {EC256U, EC256C, EC256U + "00", "", "00"}) t("wrap_EC_public_key_x509", un(h), n);
        t("wrap_EC_public_key_x509", null, null);
        t("EVP_PKEY_from_private_key_info", null, new int[] {949});
        for (int type : new int[] {948, 949, 6, 408, 0}) for (byte[] b : new byte[][] {text(32), text(31), text(0), null}) {
            t("EVP_PKEY_from_raw_private_key", type, b);
            t("EVP_PKEY_from_raw_public_key", type, b);
        }
        System.out.println("-- new RSA");
        byte[][] r = (byte[][]) c("get_RSA_private_params", k[0]);
        for (int skip = -1; skip < 256; skip += skip < 8 ? 1 : 37) {
            Object[] a = new Object[8];
            for (int i = 0; i < 8; i++) a[i] = skip < 8 ? (i == skip ? null : r[i]) : ((skip >> i & 1) != 0 ? null : r[i]);
            int s = skip;
            says("without " + skip, () -> { Object n = ref("EVP_PKEY", (Long) c("EVP_PKEY_new_RSA", a)); return show(c("get_RSA_private_params", n)).length() + " " + show(c("EVP_marshal_private_key", n)); });
            says("without " + skip + " public", () -> { Object n = ref("EVP_PKEY", (Long) c("EVP_PKEY_new_RSA", a)); return show(c("EVP_marshal_public_key", n)); });
        }
        for (int i = 0; i < 8; i++) for (byte[] other : new byte[][] {{}, {0}, {1}, {3}, {-1}, {2}, r[0], r[1], r[2], r[3], {0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1}}) {
            Object[] a = r.clone();
            a[i] = other;
            t("EVP_PKEY_new_RSA", a);
            for (int j = 3; j < 8; j++) a[j] = null;
            if (i < 3) t("EVP_PKEY_new_RSA", a);
            a[2] = null;
            if (i < 2) t("EVP_PKEY_new_RSA", a);
        }
        for (int size : new int[] {-1, 0, 100, 511, 512, 513, 1024, 1536, 17000}) says("RSA of " + size, () -> c("RSA_size", ref("EVP_PKEY", (Long) c("RSA_generate_key_ex", size, new byte[] {1, 0, 1}))));
        for (byte[] e : new byte[][] {{}, {1}, {2}, {3}, {4}, {5}, {-3}, null, {1, 0, 0}, {1, 0, 0, 0, 1}, {1, 0, 0, 0, 0, 1}}) says("RSA with " + hex(e), () -> show(((byte[][]) c("get_RSA_public_params", ref("EVP_PKEY", (Long) c("RSA_generate_key_ex", 768, e))))[1]));
        System.out.println("-- RSA");
        String[] ways = {"RSA_private_encrypt", "RSA_public_decrypt", "RSA_public_encrypt", "RSA_private_decrypt"};
        for (int pad : new int[] {1, 3, 4, 2, 6}) for (int w = 0; w < 4; w++) for (int n : new int[] {0, 10, 53, 64, 116, 117, 118, 127, 128, 129}) {
            int way = w;
            says(ways[w] + " " + pad + " of " + n, () -> {
                byte[] to = new byte[256];
                int size = (Integer) c(ways[way], n, text(Math.max(n, 128)), to, way == 1 || way == 2 ? p[0] : k[0], pad);
                return size + " " + (way == 2 ? "" : hex(Arrays.copyOf(to, Math.max(0, size))));
            });
            if (w == 0 || w == 2) says(ways[w] + " " + pad + " of " + n + " and back", () -> {
                byte[] to = new byte[128], back = new byte[128];
                int size = (Integer) c(ways[way], n, text(n), to, way == 2 ? p[0] : k[0], pad);
                size = (Integer) c(ways[way + 1], size, to, back, way == 2 ? k[0] : p[0], pad);
                return size + " " + Arrays.equals(Arrays.copyOf(back, size), text(n));
            });
        }
        for (String w : ways) {
            t(w, 128, text(128), new byte[128], p[0], 3);
            t(w, 128, text(128), new byte[128], null, 3);
            t(w, 128, null, new byte[128], k[0], 3);
            t(w, 128, text(128), null, k[0], 3);
            byte[] high = new byte[128];
            Arrays.fill(high, (byte) -1);
            t(w, 128, high, new byte[128], k[0], 3);
            t(w, 128, high, new byte[128], k[0], 1);
        }
        System.out.println("-- curves");
        for (String n : new String[] {"secp224r1", "prime256v1", "secp384r1", "secp521r1", "secp256r1", "P-256", "secp256k1", ""}) {
            t("EC_GROUP_new_by_curve_name", n);
            long a = (Long) c("EC_GROUP_new_by_curve_name", n);
            if (a == 0) continue;
            Object g = ref("EC_GROUP", a);
            for (String m : new String[] {"EC_GROUP_get_curve_name", "EC_GROUP_get_curve", "EC_GROUP_get_order", "EC_GROUP_get_degree", "EC_GROUP_get_cofactor", "EC_KEY_marshal_curve_name"}) t(m, g);
            says("same", () -> show(c("EC_KEY_marshal_curve_name", ref("EC_GROUP", (Long) c("EC_KEY_parse_curve_name", c("EC_KEY_marshal_curve_name", g))))));
            Object base = ref("EC_POINT", (Long) c("EC_GROUP_get_generator", g)), none = ref("EC_POINT", (Long) c("EC_POINT_new", g));
            t("EC_POINT_get_affine_coordinates", g, base);
            t("EC_POINT_get_affine_coordinates", g, none);
            t("EC_POINT_get_affine_coordinates", null, none);
            t("EC_POINT_get_affine_coordinates", g, null);
            byte[][] xy = (byte[][]) c("EC_POINT_get_affine_coordinates", g, base);
            byte[][] gc = (byte[][]) c("EC_GROUP_get_curve", g);
            t("EC_POINT_set_affine_coordinates", g, none, xy[0], xy[1]);
            t("EC_POINT_get_affine_coordinates", g, none);
            for (byte[][] o : new byte[][][] {{xy[1], xy[0]}, {{}, {}}, {{-1}, xy[1]}, {text(100), xy[1]}, {gc[0], xy[1]}, {xy[0], null}, {null, xy[1]}}) {
                t("EC_POINT_set_affine_coordinates", g, none, o[0], o[1]);
                t("EC_POINT_get_affine_coordinates", g, none);
            }
            byte[] order = (byte[]) c("EC_GROUP_get_order", g);
            for (byte[] s : new byte[][] {{1}, {2}, {0}, {}, {-1}, order, null}) for (Object pt : new Object[] {base, none, null, ref("EC_POINT", (Long) c("EC_POINT_new", ref("EC_GROUP", (Long) c("EC_GROUP_new_by_curve_name", "secp224r1"))))})
                says("EC key", () -> { Object key = ref("EVP_PKEY", (Long) c("EVP_PKEY_new_EC_KEY", g, pt, s)); return show(c("EVP_marshal_public_key", key)) + " " + (s == null ? "" : show(c("EVP_marshal_private_key", key))); });
            Object made = ref("EVP_PKEY", (Long) c("EC_KEY_generate_key", g));
            t("EVP_PKEY_type", made);
            Object again = ref("EC_GROUP", (Long) c("EC_GROUP_new_arbitrary", gc[0], gc[1], gc[2], xy[0], xy[1], order, 1));
            t("EC_GROUP_get_curve_name", again);
            t("EC_KEY_marshal_curve_name", again);
            t("EC_GROUP_get_curve", again);
            Object custom = ref("EVP_PKEY", (Long) c("EC_KEY_generate_key", again));
            t("EVP_marshal_public_key", custom);
            t("EVP_marshal_private_key", custom);
            says("print", () -> ((String) c("EVP_PKEY_print_public", custom)).length() + " " + c("EVP_PKEY_print_params", custom));
            t("EVP_PKEY_cmp", custom, made);
            t("EC_POINT_get_affine_coordinates", again, base);
            byte[] sig = new byte[200];
            says("ECDSA custom", () -> { byte[] s = Arrays.copyOf(sig, (Integer) c("ECDSA_sign", text(20), 20, sig, custom)); return c("ECDSA_verify", text(20), 20, s, custom) + " " + c("ECDSA_verify", text(20), 19, s, custom) + " " + c("ECDSA_verify", text(20), 20, s, made); });
            for (Object[] o : new Object[][] {{gc[0], gc[1], gc[2], xy[0], xy[1], order, 0}, {gc[0], gc[1], gc[2], xy[0], xy[1], order, 2}, {gc[0], gc[1], gc[2], xy[1], xy[0], order, 1}, {gc[0], gc[1], gc[2], xy[0], xy[1], new byte[] {7}, 1}, {gc[0], gc[1], gc[2], gc[0], xy[1], order, 1}, {new byte[] {2}, gc[1], gc[2], xy[0], xy[1], order, 1}, {new byte[] {}, gc[1], gc[2], xy[0], xy[1], order, 1}, {text(70), gc[1], gc[2], xy[0], xy[1], order, 1}, {gc[0], gc[1], gc[2], xy[0], xy[1], text(80), 1}, {gc[0], null, gc[2], xy[0], xy[1], order, 1}, {gc[0], gc[1], gc[2], xy[0], xy[1], order, -1}}) t("EC_GROUP_new_arbitrary", o);
        }
        // Over 23, and the curve that isn't known.
        byte[] kp = big("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f"), ko = big("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141");
        Object k1 = ref("EC_GROUP", (Long) c("EC_GROUP_new_arbitrary", kp, new byte[] {0}, new byte[] {7}, big("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"), big("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8"), ko, 1));
        for (String m : new String[] {"EC_GROUP_get_curve_name", "EC_GROUP_get_curve", "EC_GROUP_get_order", "EC_GROUP_get_degree", "EC_KEY_marshal_curve_name"}) t(m, k1);
        Object k1key = ref("EVP_PKEY", (Long) c("EVP_PKEY_new_EC_KEY", k1, null, new byte[] {5}));
        t("EVP_PKEY_print_public", k1key);
        t("ECDSA_size", k1key);
        t("EC_GROUP_new_arbitrary", new byte[] {23}, new byte[] {1}, new byte[] {1}, new byte[] {3}, new byte[] {10}, new byte[] {28}, 1);
        t("EC_GROUP_new_arbitrary", new byte[] {23}, new byte[] {-22}, new byte[] {24}, new byte[] {3}, new byte[] {10}, new byte[] {13}, 1);
        says("small key", () -> c("EC_KEY_generate_key", ref("EC_GROUP", (Long) c("EC_GROUP_new_arbitrary", new byte[] {23}, new byte[] {-22}, new byte[] {24}, new byte[] {3}, new byte[] {10}, new byte[] {13}, 1))));
        t("EC_GROUP_clear_free", 0L);
        t("EC_POINT_clear_free", 0L);
        for (int[] o : new int[][] {{31, 32, 32}, {32, 31, 32}, {32, 32, 33}, {32, 32, 32}}) t("X25519", new byte[o[0]], text(o[1]), new byte[o[2]]);
        t("X25519", null, null, null);
        t("X25519", new byte[32], null, null);
        t("X25519", new byte[32], text(32), null);
        for (int[] o : new int[][] {{32, 32}, {31, 32}, {32, 31}, {32, 64}, {31, 64}}) {
            says("X25519_keypair", () -> { byte[] a = new byte[o[0]], b = new byte[o[1]]; c("X25519_keypair", a, b); return Arrays.equals(a, new byte[32]) + " " + (b[0] & 7) + " " + (b[31] & 0xc0); });
            says("ED25519_keypair", () -> { byte[] a = new byte[o[0]], b = new byte[o[1]]; c("ED25519_keypair", a, b); return Arrays.equals(a, Arrays.copyOfRange(b, 32, 64)); });
        }
        t("X25519_keypair", null, null);
        t("X25519_keypair", new byte[32], null);
        t("ED25519_keypair", null, null);
        System.out.println("-- ECDH and ECDSA");
        for (Object a : new Object[] {k[3], k[4], p[3], k[0], k[7], null}) for (Object b : new Object[] {k[3], k[4], p[3], k[0], null}) says("ECDH", () -> { byte[] out = new byte[40]; return c("ECDH_compute_key", out, 2, a, b) + " " + hex(out); });
        for (int[] o : new int[][] {{32, 0}, {10, 0}, {10, 10}, {10, 11}, {10, -1}, {0, 0}}) says("ECDH into", () -> { byte[] out = new byte[o[0]]; return c("ECDH_compute_key", out, o[1], k[3], k[3]) + " " + hex(out); });
        t("ECDH_compute_key", null, 0, k[3], k[3]);
        for (Object a : new Object[] {k[3], p[3], k[0], null}) {
            says("ECDSA_sign", () -> (Integer) c("ECDSA_sign", text(32), 32, new byte[100], a) > 60);
            t("ECDSA_verify", text(32), 32, new byte[72], a);
            t("ECDSA_verify", text(32), 33, new byte[72], a);
            t("ECDSA_verify", text(32), -1, new byte[72], a);
            t("ECDSA_verify", null, 0, new byte[72], a);
            t("ECDSA_verify", text(32), 32, null, a);
            t("ECDSA_verify", text(32), 32, un("3006020101020101"), a);
            t("ECDSA_verify", text(32), 32, un("3006020100020101"), a);
        }
        t("ECDSA_sign", text(32), 33, new byte[100], k[3]);
        System.out.println("-- X25519");
        says("X25519", () -> { byte[] out = new byte[32]; return c("X25519", out, text(32), (byte[]) c("EVP_PKEY_get_raw_public_key", k[7])) + " " + hex(out); });
        System.out.println("-- sign");
        for (int i = 0; i < 8; i++) for (String d : new String[] {null, "md5", "sha1", "sha224", "sha256", "sha384", "sha512"}) {
            Object a = k[i], b = p[i];
            String what = names[i] + " " + d + " ";
            long m = d == null ? 0 : md(d);
            Object s = sum(), v = sum();
            says(what + "sign init", () -> c("EVP_DigestSignInit", s, m, a));
            says(what + "verify init", () -> c("EVP_DigestVerifyInit", v, m, b));
            try { c("EVP_DigestSignInit", s, m, a); c("EVP_DigestVerifyInit", v, m, b); } catch (Throwable e) { continue; }
            says(what + "signs", () -> { c("EVP_DigestSignUpdate", s, text(50), 5, 40); byte[] o = (byte[]) c("EVP_DigestSignFinal", s); return a == k[0] || a == k[1] ? hex(o) : "fine"; });
            says(what + "again", () -> { byte[] o = (byte[]) c("EVP_DigestSign", s, text(50), 45, 5); c("EVP_DigestVerifyUpdate", v, text(50), 5, 40); boolean no = (Boolean) c("EVP_DigestVerifyFinal", v, o, 0, o.length); return c("EVP_DigestVerify", v, o, 0, o.length, text(50), 45, 5) + " " + no + " " + c("EVP_DigestVerify", v, o, 0, o.length, text(50), 45, 5); });
            if (i == 0) {
                says(what + "offset", () -> c("EVP_DigestSign", s, text(50), 45, 6));
                says(what + "offset", () -> c("EVP_DigestSignUpdate", s, text(50), 45, 6));
                says(what + "null", () -> c("EVP_DigestSignUpdate", s, null, 0, 0));
                says(what + "null", () -> c("EVP_DigestSign", s, null, 0, 0));
                says(what + "offset", () -> c("EVP_DigestVerifyFinal", v, text(10), 5, 6));
                says(what + "offset", () -> c("EVP_DigestVerify", v, text(10), 5, 5, text(10), 5, 6));
                says(what + "null", () -> c("EVP_DigestVerify", v, null, 5, 5, text(10), 5, 6));
                says(what + "null", () -> c("EVP_DigestVerify", v, text(10), 5, 5, null, 5, 6));
                says(what + "null pointer", () -> c("EVP_DigestSignUpdateDirect", s, 0L, 6));
            }
        }
        System.out.println("-- contexts");
        String[] sets = {"EVP_PKEY_CTX_set_rsa_padding", "EVP_PKEY_CTX_set_rsa_pss_saltlen", "EVP_PKEY_CTX_set_rsa_mgf1_md", "EVP_PKEY_CTX_set_rsa_oaep_md", "EVP_PKEY_CTX_set_rsa_oaep_label"};
        for (String n : sets) t(n, 0L, n.endsWith("label") ? (Object) text(3) : n.endsWith("md") ? (Object) 0L : (Object) 1);
        for (int i : new int[] {0, 3, 6}) for (int way = 0; way < 4; way++) {
            if (i != 0 && way > 1) continue;
            long ctx = way == 0 ? (Long) c("EVP_DigestSignInit", sum(), i == 6 ? 0L : md("sha256"), k[i]) : way == 1 ? (Long) c("EVP_DigestVerifyInit", sum(), i == 6 ? 0L : md("sha256"), p[i]) : way == 2 ? (Long) c("EVP_PKEY_encrypt_init", p[i]) : (Long) c("EVP_PKEY_decrypt_init", k[i]);
            System.out.println(names[i] + " " + way);
            for (int round = 0; round < 2; round++) for (int pad : new int[] {0, 1, 2, 3, 4, 5, 6, 7}) {
                t(sets[0], ctx, pad);
                for (int salt : new int[] {-3, -2, -1, 0, 20, 1000}) t(sets[1], ctx, salt);
                t(sets[2], ctx, md("sha1"));
                t(sets[2], ctx, 0L);
                t(sets[3], ctx, md("sha256"));
                t(sets[3], ctx, 0L);
                t(sets[4], ctx, text(4));
                t(sets[4], ctx, null);
            }
        }
        System.out.println("-- PSS");
        for (int i = 0; i < 2; i++) for (String d : new String[] {"sha1", "sha256", "sha512"}) for (String g : new String[] {null, "sha1", "sha512"}) for (int salt : new int[] {-2, -1, 0, 20, 94, 95, 222, 223}) {
            int x = i;
            says("PSS " + d + " " + g + " " + salt, () -> {
                Object s = sum(), v = sum();
                long a = (Long) c("EVP_DigestSignInit", s, md(d), k[x]), b = (Long) c("EVP_DigestVerifyInit", v, md(d), p[x]);
                for (long ctx : new long[] {a, b}) { c(sets[0], ctx, 6); c(sets[1], ctx, salt); if (g != null) c(sets[2], ctx, md(g)); }
                byte[] made = (byte[]) c("EVP_DigestSign", s, text(10), 0, 10);
                String r1 = made.length + (salt == 0 ? hex(made) : "") + " " + c("EVP_DigestVerify", v, made, 0, made.length, text(10), 0, 10);
                c(sets[1], b, 21);
                return r1 + " " + c("EVP_DigestVerifyFinal", v, made, 0, made.length);
            });
        }
        System.out.println("-- EVP_PKEY_encrypt");
        for (int pad : new int[] {1, 3, 4}) for (String d : pad == 4 ? new String[] {null, "sha1", "sha256", "sha512"} : new String[] {null}) for (int n : new int[] {0, 1, 62, 63, 86, 87, 117, 118, 128, 129}) says("encrypt " + pad + " " + d + " " + n, () -> {
            long a = (Long) c("EVP_PKEY_encrypt_init", p[0]), b = (Long) c("EVP_PKEY_decrypt_init", k[0]);
            Object ac = ref("EVP_PKEY_CTX", a), bc = ref("EVP_PKEY_CTX", b);
            for (long ctx : new long[] {a, b}) { c(sets[0], ctx, pad); if (d != null) { c(sets[3], ctx, md(d)); c(sets[2], ctx, md("sha1")); c(sets[4], ctx, text(5)); } }
            byte[] out = new byte[130], back = new byte[130];
            int size = (Integer) c("EVP_PKEY_encrypt", ac, out, 2, text(n), 0, n);
            int s2 = (Integer) c("EVP_PKEY_decrypt", bc, back, 1, out, 2, size);
            String said = size + " " + s2 + " " + Arrays.equals(Arrays.copyOfRange(back, 1, 1 + s2), text(n));
            out[9]++;
            return said + " " + c("EVP_PKEY_decrypt", bc, back, 1, out, 2, size);
        });
        for (String w : new String[] {"EVP_PKEY_encrypt", "EVP_PKEY_decrypt"}) {
            Object ctx = ref("EVP_PKEY_CTX", (Long) c(w + "_init", k[0]));
            t(w, ctx, new byte[127], 0, text(128), 0, 128);
            t(w, ctx, new byte[128], 1, text(128), 0, 128);
            t(w, ctx, new byte[128], 129, text(128), 0, 128);
            t(w, ctx, new byte[128], -1, text(128), 0, 128);
            t(w, ctx, new byte[128], 0, text(128), 1, 128);
            t(w, ctx, new byte[128], 0, text(128), 0, 127);
            t(w, ctx, null, 0, text(128), 0, 128);
            t(w, ctx, new byte[128], 0, null, 0, 128);
            t(w, null, new byte[128], 0, null, 0, 128);
        }
        System.out.println("end");
    }
}
