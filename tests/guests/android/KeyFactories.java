import java.math.BigInteger;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
/** Keys, signatures and ciphers with them through the public API: of all kinds, and with what is wrong. The keys are made up. */
public class KeyFactories {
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

    static String about(Key k) { return k == null ? "null" : k.getClass().getName() + " " + k.getAlgorithm() + " " + k.getFormat() + " " + hex(k.getEncoded()); }
    public static void main(String[] args) throws Throwable {
        String[] algs = {"RSA", "RSA", "EC", "EC", "EC", "EC", "Ed25519", "XDH", "X25519"};
        String[] ks = {RSA1, RSA2, EC224, EC256, EC384, EC521, ED, X, X}, ps = {RSA1P, RSA2P, EC224P, EC256P, EC384P, EC521P, EDP, XP, XP};
        PrivateKey[] k = new PrivateKey[9]; PublicKey[] p = new PublicKey[9];
        for (int i = 0; i < 9; i++) {
            int x = i;
            says(algs[i] + " factory", () -> KeyFactory.getInstance(algs[x]).getProvider());
            says("private", () -> about(k[x] = KeyFactory.getInstance(algs[x]).generatePrivate(new PKCS8EncodedKeySpec(un(ks[x])))));
            says("public", () -> about(p[x] = KeyFactory.getInstance(algs[x]).generatePublic(new X509EncodedKeySpec(un(ps[x])))));
            says("text", () -> p[x] + "");
            says("private text", () -> { String s = k[x] + ""; return s.length() > 300 ? s.substring(0, 300) : s; });
            says("hash", () -> p[x].hashCode() + " " + k[x].hashCode() + " " + p[x].equals(k[x]));
            says("wrong", () -> about(KeyFactory.getInstance(algs[x]).generatePrivate(new PKCS8EncodedKeySpec(un(ps[x])))));
            says("other", () -> about(KeyFactory.getInstance(algs[x]).generatePublic(new X509EncodedKeySpec(un(ps[(x + 4) % 9])))));
            says("translated", () -> about(KeyFactory.getInstance(algs[x]).translateKey(k[x])));
        }
        says("RSA specs", () -> {
            KeyFactory f = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKeySpec s = f.getKeySpec(k[0], RSAPrivateCrtKeySpec.class);
            RSAPublicKeySpec u = f.getKeySpec(p[0], RSAPublicKeySpec.class);
            return about(f.generatePrivate(s)) + " " + about(f.generatePublic(u)) + " " + about(f.generatePrivate(new RSAPrivateKeySpec(s.getModulus(), s.getPrivateExponent())));
        });
        says("RSA bad", () -> about(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(BigInteger.ONE, BigInteger.TEN))));
        says("EC specs", () -> {
            KeyFactory f = KeyFactory.getInstance("EC");
            ECPrivateKeySpec s = f.getKeySpec(k[3], ECPrivateKeySpec.class);
            ECPublicKeySpec u = f.getKeySpec(p[3], ECPublicKeySpec.class);
            return about(f.generatePrivate(s)) + " " + about(f.generatePublic(u)) + " " + s.getParams().getCurve().getField().getFieldSize() + " " + u.getW().getAffineX();
        });
        says("EC bad", () -> about(KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(BigInteger.ONE, BigInteger.ONE), ((ECKey) p[3]).getParams()))));
        for (String n : new String[] {"secp256r1", "prime256v1", "P-256", "secp224r1", "secp521r1", "secp256k1", "1.2.840.10045.3.1.7", "x"}) says("parameters " + n, () -> {
            AlgorithmParameters a = AlgorithmParameters.getInstance("EC");
            a.init(new ECGenParameterSpec(n));
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec(n));
            return a + " " + hex(a.getEncoded()) + " " + a.getParameterSpec(ECGenParameterSpec.class).getName() + " " + ((ECKey) g.generateKeyPair().getPublic()).getParams().getOrder();
        });
        for (Object[] o : new Object[][] {{"RSA", 512}, {"RSA", 1024}, {"RSA", 100}, {"RSA", 20000}, {"EC", 224}, {"EC", 256}, {"EC", 384}, {"EC", 521}, {"EC", 100}, {"Ed25519", 255}, {"XDH", 255}, {"X25519", 1}}) says("pair " + o[0] + " " + o[1], () -> {
            KeyPairGenerator g = KeyPairGenerator.getInstance((String) o[0]);
            g.initialize((Integer) o[1]);
            KeyPair a = g.generateKeyPair(), b = g.generateKeyPair();
            return g.getProvider() + " " + a.getPublic().getClass() + " " + a.getPublic().getEncoded().length + " " + a.getPublic().equals(b.getPublic());
        });
        for (String s : new String[] {"MD5withRSA", "SHA1withRSA", "SHA224withRSA", "SHA256withRSA", "SHA384withRSA", "SHA512withRSA", "NONEwithRSA", "SHA1withRSA/PSS", "SHA256withRSA/PSS", "SHA512withRSA/PSS", "SHA1withECDSA", "SHA224withECDSA", "SHA256withECDSA", "SHA384withECDSA", "SHA512withECDSA", "NONEwithECDSA", "Ed25519", "SHA256withDSA"}) for (int i : s.contains("RSA") ? new int[] {0, 1, 3} : s.contains("ECDSA") ? new int[] {2, 3, 4, 5, 0} : new int[] {6, 3}) says(s + " " + i, () -> {
            Signature a = Signature.getInstance(s), b = Signature.getInstance(s);
            a.initSign(k[i]);
            b.initVerify(p[i]);
            a.update(text(30), 3, 20);
            b.update(text(30), 3, 20);
            byte[] made = a.sign(), other = made.clone();
            boolean fine = b.verify(made);
            other[other.length - 1] ^= 1;
            b.update(text(30), 3, 20);
            String bad;
            try { bad = "" + b.verify(other); } catch (Throwable t) { bad = t.toString(); }
            String shorter;
            try { b.update(text(30), 3, 20); shorter = "" + b.verify(made, 0, made.length - 1); } catch (Throwable t) { shorter = t.toString(); }
            return a.getProvider() + " " + (s.endsWith("RSA") || s.startsWith("Ed") ? hex(made) : "") + " " + fine + " " + bad + " " + shorter + " " + a.getParameters();
        });
        says("PSS parameters", () -> {
            Signature a = Signature.getInstance("SHA256withRSA/PSS");
            a.initSign(k[1]);
            a.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, 7, 1));
            a.update((byte) 1);
            byte[] made = a.sign();
            a.initVerify(p[1]);
            a.update((byte) 1);
            return a.verify(made) + " " + hex(a.getParameters().getEncoded());
        });
        for (String c : new String[] {"RSA", "RSA/ECB/PKCS1Padding", "RSA/ECB/NoPadding", "RSA/ECB/OAEPPadding", "RSA/ECB/OAEPWithSHA-1AndMGF1Padding", "RSA/ECB/OAEPWithSHA-256AndMGF1Padding", "RSA/ECB/OAEPWithSHA-512AndMGF1Padding"}) for (int n : new int[] {0, 20, 62, 86, 117, 118, 128, 190, 200, 256, 300}) for (int i = 0; i < 2; i++) {
            int x = i;
            says(c + " " + n + " " + i, () -> {
                Cipher a = Cipher.getInstance(c);
                a.init(Cipher.ENCRYPT_MODE, p[x]);
                byte[] all = a.doFinal(text(n));
                a.init(Cipher.DECRYPT_MODE, k[x]);
                byte[] back = a.doFinal(all);
                return a.getProvider() + " " + a.getBlockSize() + " " + a.getOutputSize(1) + " " + hex(back) + " " + (a.getParameters() == null ? "" : hex(a.getParameters().getEncoded()));
            });
            if (c.contains("PKCS1")) says("the other way " + n, () -> {
                Cipher a = Cipher.getInstance(c);
                a.init(Cipher.ENCRYPT_MODE, k[x]);
                byte[] all = a.doFinal(text(n));
                a.init(Cipher.DECRYPT_MODE, p[x]);
                return hex(all) + Arrays.equals(a.doFinal(all), text(n));
            });
        }
        says("wrap", () -> { Cipher a = Cipher.getInstance("RSA/ECB/PKCS1Padding"); a.init(Cipher.WRAP_MODE, p[0]); byte[] w = a.wrap(new SecretKeySpec(text(16), "AES")); a.init(Cipher.UNWRAP_MODE, k[0]); return about(a.unwrap(w, "AES", Cipher.SECRET_KEY)); });
        says("bad", () -> { Cipher a = Cipher.getInstance("RSA/ECB/PKCS1Padding"); a.init(Cipher.DECRYPT_MODE, k[0]); return a.doFinal(text(128)); });
        says("bad OAEP", () -> { Cipher a = Cipher.getInstance("RSA/ECB/OAEPPadding"); a.init(Cipher.DECRYPT_MODE, k[0]); return a.doFinal(text(128)); });
        for (String a : new String[] {"ECDH", "XDH", "X25519"}) for (int i = 2; i < 9; i++) for (int j = 2; j < 9; j++) {
            int x = i, y = j;
            says(a + " " + i + " " + j, () -> { KeyAgreement g = KeyAgreement.getInstance(a); g.init(k[x]); g.doPhase(p[y], true); return hex(g.generateSecret()); });
        }
        System.out.println("end");
    }
}
