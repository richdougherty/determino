import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;

/** What is read of an answer about a certificate. */
public class AnswersAboutCertificates {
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

    static void begins() throws Throwable { for (Method m : Class.forName(P + "NativeCrypto").getDeclaredMethods()) { m.setAccessible(true); all.put(m.getName() + m.getParameterCount(), m); } }
    static byte[] fill(int n) { byte[] b = new byte[32]; Arrays.fill(b, (byte) n); return b; }
    static byte[] all(Object... a) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (Object x : a) { if (x instanceof Integer) o.write((Integer) x); else { byte[] b = x instanceof String ? un((String) x) : (byte[]) x; o.write(b, 0, b.length); } } return o.toByteArray(); }
    static byte[] with(int size, Object... a) { byte[] b = all(a); byte[] n = new byte[size]; for (int i = 0; i < size; i++) n[i] = (byte) (b.length >> 8 * (size - 1 - i)); return all(n, b); }

    static byte[] tag(int t, Object... a) { byte[] b = all(a); int n = b.length; return n < 128 ? all(t, n, b) : n < 256 ? all(t, 0x81, n, b) : all(t, 0x82, n >> 8, n & 255, b); }
    static byte[] hash(String kind, byte[] b) throws Exception { return MessageDigest.getInstance(kind).digest(b); }
    static byte[] ec = un(EC), rc = un(RC);
    static long one, other; static byte[] subject, subjectRsa, keyBits, serial;
    static final String SHA1 = "06052b0e03021a", SHA256 = "0609608648016503040201", SHA384 = "0609608648016503040202", SHA512 = "0609608648016503040203", SHA224 = "0609608648016503040204", MD5 = "06082a864886f70d0205", MD4 = "06082a864886f70d0204", SCTS = "060a2b06010401d679020405", LIST = "1.3.6.1.4.1.11129.2.4.5";
    static byte[] id(String oid, String kind, byte[] serial, Object... more) throws Exception { return tag(0x30, tag(0x30, oid, "0500"), tag(4, hash(kind, subject)), tag(4, hash(kind, keyBits)), tag(2, serial), more.length == 0 ? "" : more[0]); }
    static byte[] id() throws Exception { return id(SHA1, "SHA-1", serial); }
    static final String TIME = "180f32303237303130313132303030305a";
    static byte[] ext(String oid, String value) { return tag(0x30, oid, tag(4, value)); }
    static byte[] single(byte[] id, Object... exts) { return tag(0x30, id, "8000", TIME, exts.length == 0 ? "" : tag(0xa1, tag(0x30, exts))); }
    static byte[] data(Object... singles) { return tag(0x30, "a203", "040101", TIME, tag(0x30, singles)); }
    static byte[] basic(byte[] data) { return tag(0x30, data, "300a06082a8648ce3d040302", "030100"); }
    static byte[] answer(byte[] basic) { return tag(0x30, "0a0100", tag(0xa0, tag(0x30, "06092b0601050507300101", tag(4, basic)))); }
    static byte[] good(byte[] single) { return answer(basic(data(single))); }
    static String got(byte[] a, String oid) { try { return show(c("get_ocsp_single_extension", a, oid, one, null, other, null)); } catch (Throwable t) { return clean(t.toString()); } }
    static void tells(String what, byte[] a) { System.out.println(what + ": " + got(a, LIST)); }
    public static void main(String[] args) throws Throwable {
        begins();
        java.security.cert.X509Certificate x = (java.security.cert.X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(ec));
        subject = x.getSubjectX500Principal().getEncoded(); byte[] spki = x.getPublicKey().getEncoded(); keyBits = Arrays.copyOfRange(spki, spki.length - 65, spki.length); serial = x.getSerialNumber().toByteArray();
        one = (Long) c("d2i_X509", (Object) ec); other = one;
        byte[] own = ext(SCTS, "0403aabbcc"), more = ext("06032a0304", "0500"), g = good(single(id(), own));
        System.out.println(g.length);
        tells("good", g); tells("rest", all(g, 0));
        for (String o : new String[] {"1.2.3.4", "1.2.3", "", "x", "scts", "1.3.6.1.4.1.11129.2.4", "CN", null}) System.out.println(o + ": " + got(good(single(id(), own, more)), o));
        says("null", () -> c("get_ocsp_single_extension", null, LIST, one, null, other, null)); says("empty", () -> c("get_ocsp_single_extension", new byte[0], LIST, one, null, other, null));
        says("no certificate and no answer", () -> c("get_ocsp_single_extension", new byte[0], LIST, 0L, null, 0L, null)); says("null and no name", () -> c("get_ocsp_single_extension", null, null, one, null, other, null)); says("no extensions, no name", () -> c("get_ocsp_single_extension", good(single(id())), null, one, null, other, null));
        for (String[] k : new String[][] {{SHA1, "SHA-1"}, {SHA224, "SHA-224"}, {SHA256, "SHA-256"}, {SHA384, "SHA-384"}, {SHA512, "SHA-512"}, {MD5, "MD5"}, {MD4, "MD5"}, {SHA1, "SHA-256"}}) tells(k[1] + " as " + k[0], good(single(id(k[0], k[1], serial), own)));
        tells("serial with zeros", good(single(id(SHA1, "SHA-1", all("0000", serial)), own))); tells("another serial", good(single(id(SHA1, "SHA-1", new byte[] {5}), own))); tells("no serial", good(single(id(SHA1, "SHA-1", new byte[0]), own)));
        byte[] minus = serial.clone(); minus[0] |= 0x80; tells("negative serial", good(single(id(SHA1, "SHA-1", minus), own))); tells("more in the id", good(single(id(SHA1, "SHA-1", serial, "0500"), own)));
        byte[] not = id(SHA1, "SHA-1", new byte[] {5}), odd = id(MD4, "MD5", serial);
        tells("second", answer(basic(data(single(not, more), single(id(), own))))); tells("second after an odd one", answer(basic(data(single(odd), single(id(), own))))); tells("after no answer", answer(basic(data("0500", single(id(), own))))); tells("after an empty one", answer(basic(data("3000", single(id(), own)))));
        tells("two", answer(basic(data(single(id(), ext(SCTS, "0401aa")), single(id(), own))))); tells("first without", answer(basic(data(single(id()), single(id(), own)))));
        tells("with next", good(tag(0x30, id(), "8000", TIME, tag(0xa0, TIME), tag(0xa1, tag(0x30, own))))); tells("revoked", good(tag(0x30, id(), tag(0xa1, TIME), TIME, tag(0xa1, tag(0x30, own))))); tells("rest in it", good(tag(0x30, id(), "8000", TIME, tag(0xa1, tag(0x30, own)), "0500"))); tells("rest in extensions", good(tag(0x30, id(), "8000", TIME, tag(0xa1, tag(0x30, own), "0500")))); tells("bad extension after", good(single(id(), own, "0500"))); tells("empty extensions", good(single(id(), "")));
        tells("twice", good(single(id(), ext(SCTS, "0401aa"), own))); tells("critical", good(single(id(), tag(0x30, SCTS, "0101ff", tag(4, "0403aabbcc"))))); tells("not critical", good(single(id(), tag(0x30, SCTS, "010100", tag(4, "0403aabbcc"))))); tells("no value", good(single(id(), tag(0x30, SCTS)))); tells("value not DER", good(single(id(), ext(SCTS, "ff"))));
        tells("version", answer(basic(tag(0x30, "a003020100", "a203040101", TIME, tag(0x30, single(id(), own)))))); tells("version is odd", answer(basic(tag(0x30, "a000", "a203040101", TIME, tag(0x30, single(id(), own)))))); tells("more data", answer(basic(tag(0x30, "a203040101", TIME, tag(0x30, single(id(), own)), "a103020100")))); tells("none", answer(basic(data())));
        tells("not well", tag(0x30, "0a0106")); tells("not well, but", tag(0x30, "0a0106", tag(0xa0, tag(0x30, "06092b0601050507300101", tag(4, basic(data(single(id(), own)))))))); tells("another kind", tag(0x30, "0a0100", tag(0xa0, tag(0x30, "06092b0601050507300102", tag(4, basic(data(single(id(), own))))))));
        for (int by : new int[] {1, 0x20, 0x80, 0xff}) { StringBuilder t = new StringBuilder(); for (int i = 0; i < g.length; i++) { byte[] b = g.clone(); b[i] ^= by; String r = got(b, LIST); t.append(r.equals("null") ? "." : r.equals("04050403aabbcc") ? "=" : "[" + r + "]"); } System.out.println(by + " " + t); }
        StringBuilder t = new StringBuilder(); for (int i = 0; i < g.length; i++) { String r = got(Arrays.copyOf(g, i), LIST); t.append(r.equals("null") ? "." : "[" + r + "]"); } System.out.println("cut " + t);
        other = (Long) c("d2i_X509", (Object) rc); tells("another issuer", g); one = other; tells("another certificate", g);
        System.exit(0);
    }
}
