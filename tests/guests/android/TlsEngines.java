import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.cert.*;
import java.security.spec.*;
import java.util.*;
import java.util.function.*;
import javax.net.ssl.*;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;

/** Two engines of TLS that talk to each other. */
/** Two SSLEngines that talk to each other, with many settings. */
public class TlsEngines {
    static final String EC = "3082017e30820123a00302010202142d9b844f826a76b55b660a87f498ce417349f312300a06082a8648ce3d04030230143112301006035504030c096c6f63616c686f7374301e170d3237303130313232313532325a170d3237303133313232313532325a30143112301006035504030c096c6f63616c686f73743059301306072a8648ce3d020106082a8648ce3d0301070342000475727c5fe50faf204d534bc7b1d6b58d91f338a87c7ac545450e3382211036d92770c425185efc8197773998b20124e5920cead5a40cc368d535a25ea78f78eca3533051301d0603551d0e04160414cacd63ac7175e286a7a47bd39825fee26c3cc973301f0603551d23041830168014cacd63ac7175e286a7a47bd39825fee26c3cc973300f0603551d130101ff040530030101ff300a06082a8648ce3d04030203490030460221008a7ee42f89dfd848f584dfae2d5a22e09fa5067f15d168c54ac62ffd529039ec022100c88a75fb77427d9da456f3606bdb790b08434fdb0b700fc6759569a8480d7225", EK = "308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b02010104204600558071dd6b6a968254835b37289a2e01bbe3df8c0a8f6fca7ba9be192cfda1440342000475727c5fe50faf204d534bc7b1d6b58d91f338a87c7ac545450e3382211036d92770c425185efc8197773998b20124e5920cead5a40cc368d535a25ea78f78ec", RC = "30820309308201f1a0030201020214368bcac28f60aa4748c8db923ff6c7589d225822300d06092a864886f70d01010b050030143112301006035504030c096c6f63616c686f7374301e170d3237303130313232313532325a170d3237303133313232313532325a30143112301006035504030c096c6f63616c686f737430820122300d06092a864886f70d01010105000382010f003082010a0282010100a5950c68fa4cbfb6128b64fbd8178c7a35c8b7b8fb16e337a5552f14d9b48164aae808d395984eefb76aba91e21b1639e9a182930b3ce811bb5e0784cc1a6199c1c3647e8a933cc8d23ca6d738db1dc7637bd273ad6eb59ef8687e05a3d2c6a96aebe5b06cb6dd04d86547f1a073b079f0a763b0d860438d72601384b289ec67724037dc629e772ccf957d0b3aaaa9399551353df54c7cf9665449681c0bdbaaf07ced9ec5c28ac4454e5e07bdad474fa6aa3e9166934f84b68affe1d235d400449b549568592e9632cbcfcc357cbf6a5b6807d0462c6508107251eff3c20ced7c0833c0ffa20fb3a82ca700cea1a6526cf3ac035f6060782b7b5ce3f9209a710203010001a3533051301d0603551d0e04160414503f3ba80f7b79dd3f1641b758a7a2b1bec35b2f301f0603551d23041830168014503f3ba80f7b79dd3f1641b758a7a2b1bec35b2f300f0603551d130101ff040530030101ff300d06092a864886f70d01010b050003820101001cb125f3699ab232053b62998e92b84705fb2a3840c392dc2dffdfea8b962964213b8f37563d9ae686ddc05bf7ba2850ce7dd158b45d61e6c167475fab94d0f3b984e0761259661e0490bcef0e8621e0d0d4bf9a4e388ceac8eecff3537f1193d0f90c4cc4d752d21ea49e15a404b8de4a4568c9c90acb1b51e6eea9654649da68d0eea05d4511ac75617d0bb348de9c1ded4774b46d32cb1ab4cdf6fddb9d143142e515f06d377464b083e55210ac4bc5dbd22a12e5b400820b010415376c319981d004bc23d16fc80bd9fa773812d85bc23442a0d83eae19580082d8de51f0632629bf1772e8eeac34b62f5310145000eada289865f22bb0562f5fba36cd98", RK = "308204be020100300d06092a864886f70d0101010500048204a8308204a40201000282010100a5950c68fa4cbfb6128b64fbd8178c7a35c8b7b8fb16e337a5552f14d9b48164aae808d395984eefb76aba91e21b1639e9a182930b3ce811bb5e0784cc1a6199c1c3647e8a933cc8d23ca6d738db1dc7637bd273ad6eb59ef8687e05a3d2c6a96aebe5b06cb6dd04d86547f1a073b079f0a763b0d860438d72601384b289ec67724037dc629e772ccf957d0b3aaaa9399551353df54c7cf9665449681c0bdbaaf07ced9ec5c28ac4454e5e07bdad474fa6aa3e9166934f84b68affe1d235d400449b549568592e9632cbcfcc357cbf6a5b6807d0462c6508107251eff3c20ced7c0833c0ffa20fb3a82ca700cea1a6526cf3ac035f6060782b7b5ce3f9209a7102030100010282010000f53e4cf8846b7d87039b1ccbe6185022b1dbc241b84dade63d25186bf4069049b42da23a6a2c56bdb5c13393de7a95463142db4d442d1c367c779dab3d4c804265e4d5c896767d10f3a736ca8e40a6052b7e64609b5488ac16400312021257d6405c2400ffae82ac7fd5828e88ecd09fcafacc2ca1a347bfb82794c120597cf354331c69c46076c588638cd740933bef361a3fa4227982ad3a38047d9596afed66e0c9f0fa631380a7a436dbdf8798334abc5f6e49cffdec7257af006b268474d940f4f1d2c92f66ce18e76c140613ff21b1d38185f578d888739ea81d738a817a53311d60a7c9a35194dab6e2f0c2c26fb5ba4c34dea3316bbb398390a5b902818100e7feb7a9cadc85aaa18f35d6e56a569f8d89c34b75754d460fe7430f9c2e7796633f0d5c5acb62a8c8a3f9a38d1ef37ae776057cdade0ffb0a0e69c75157e6c3b83ee0a032236fd9b2c96571fecbb6eb2432245b5936c0ba423a0bbcb6c77897b91910f4e11b9989e270ff05e908122adb143fe0a8582e759019ddfa090252b502818100b6b721ef9bd67e1151232447422da6fda76e3ce5132c625927af5cf688236cbbeeb596c9d54eaa99eca54de2b95a22f38b259880e9d77e0e6299fb088ae4457f97b271592c0a1421719b4fc863da000b2bb752d606a3b99748561a776243d78af966301dc46ef1beccac92bcd81ac5fb5370cf4467b31e0ceb8d2bb3f449124d02818100a525b91ec08f5d03cb8083e617682c83e620c48a69f1f7f1410ef2b921081f0f4a552f30a85d923cee9f73ed4e5f531a11bcfd491510f13556c24de09a72458edc10be9cab3478c1f338d4e3626b282a9998ac32eefe40121764f4c801215c223d9caf6a72f8cfc2cd147d267aedc8e9030d962f5a077403327287871f74ace5028180012e9e2196b8848848261a0dfbf79fa4f4785a1c814b4037a37216ffe151995a7de8ded8df706ada2415cdb331cfcb7a17e45e60372315c5b20d9cfa292be0e73a6c051fb6913a201d440bf817ed4922c95d9e4394376af3f79bd6fffebac1a23c8ad4b4dc987b27e8db14f7f3cdf889efb8431f062cba7d0ae916e74b254de102818100873d0b5c8ff92f916d39230d13f35a651dd7d2fbba9354dea6102d7017cd97c004256f1dd22a9097f6bb2d4ae2a2cd27d629b7813c96fafd0a2108082ee79d532c58979c6217b7630d862b8deec1e4711afbd7ec601309696cf01f4e26366a0f09015f7f00d43b84b0df72c9636e7ec14cd8689efc62f3d18bbe6ec4b3312658";
    static byte[] un(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }
    static String clean(String s) { return s.replaceAll("ssl=0x[0-9a-f]+", "ssl=X").replaceAll(" 0x[0-9a-f]+:", " P:"); }
    static PrivateKey key(String kind, String k) throws Exception { return KeyFactory.getInstance(kind).generatePrivate(new PKCS8EncodedKeySpec(un(k))); }
    static X509Certificate cert(String c) throws Exception { return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(un(c))); }

    static class Keys extends X509ExtendedKeyManager {
        final String who; final boolean ec, rsa;
        Keys(String who, boolean ec, boolean rsa) { this.who = who; this.ec = ec; this.rsa = rsa; }
        String pick(String[] kinds, String why) { for (String k : kinds) { if (ec && k.startsWith("EC")) return "ec"; if (rsa && k.startsWith("RSA")) return "rsa"; } return null; }
        public String chooseEngineClientAlias(String[] k, Principal[] p, SSLEngine e) { say(who + " asked for a key of " + Arrays.toString(k) + " by " + Arrays.toString(p)); return pick(k, "client"); }
        public String chooseEngineServerAlias(String k, Principal[] p, SSLEngine e) { say(who + " asked for a key of " + k); return pick(new String[] {k}, "server"); }
        public String chooseClientAlias(String[] k, Principal[] p, java.net.Socket s) { return pick(k, "client"); }
        public String chooseServerAlias(String k, Principal[] p, java.net.Socket s) { return pick(new String[] {k}, "server"); }
        public X509Certificate[] getCertificateChain(String a) { try { return new X509Certificate[] {cert(a.equals("ec") ? EC : RC)}; } catch (Exception e) { throw new Error(e); } }
        public PrivateKey getPrivateKey(String a) { try { return a.equals("ec") ? key("EC", EK) : key("RSA", RK); } catch (Exception e) { throw new Error(e); } }
        public String[] getClientAliases(String k, Principal[] p) { return null; }
        public String[] getServerAliases(String k, Principal[] p) { return null; }
    }
    static class Trusts implements X509TrustManager {
        final String who; final boolean no;
        Trusts(String who, boolean no) { this.who = who; this.no = no; }
        void looks(X509Certificate[] c, String by) throws CertificateException { say(who + " sees " + c.length + " " + c[0].getSubjectX500Principal() + " by " + by); if (no) throw new CertificateException("not this one"); }
        public void checkClientTrusted(X509Certificate[] c, String by) throws CertificateException { looks(c, by); }
        public void checkServerTrusted(X509Certificate[] c, String by) throws CertificateException { looks(c, by); }
        public X509Certificate[] getAcceptedIssuers() { try { return new X509Certificate[] {cert(EC)}; } catch (Exception e) { throw new Error(e); } }
    }
    static StringBuilder said = new StringBuilder();
    static void say(String s) { said.append("  ").append(clean(s)).append('\n'); }
    static void tells(Throwable t) { String s = t.toString(); for (t = t.getCause(); t != null; t = t.getCause()) s += " by " + t; say(s); }

    static SSLContext context(boolean server, boolean ec, boolean rsa, boolean no) throws Exception {
        SSLContext c = SSLContext.getInstance("TLS");
        String who = server ? "server" : "client";
        c.init(new KeyManager[] {new Keys(who, ec, rsa)}, new TrustManager[] {new Trusts(who, no)}, null);
        return c;
    }
    /** Android has it, Java 17 doesn't. */
    static void groups(SSLParameters p, String[] all) {
        try { SSLParameters.class.getMethod("setNamedGroups", String[].class).invoke(p, (Object) all); } catch (ReflectiveOperationException e) { throw new Error(e); }
    }
    static ByteBuffer[] net = new ByteBuffer[2];
    static String of(SSLEngineResult r) { return r.getStatus() + " " + r.getHandshakeStatus() + " " + r.bytesConsumed(); }
    /** One side goes on as far as it can: whether it did anything. */
    static boolean goes(SSLEngine e, int i, ByteBuffer out, ByteBuffer in, boolean talks) throws Exception {
        String who = i == 0 ? "client " : "server ";
        boolean did = false;
        for (int n = 0; n < 50; n++) {
            HandshakeStatus h = e.getHandshakeStatus();
            if (h == HandshakeStatus.NEED_TASK) { Runnable r; while ((r = e.getDelegatedTask()) != null) r.run(); did = true; continue; }
            if (h == HandshakeStatus.NEED_WRAP || h == HandshakeStatus.NOT_HANDSHAKING && talks && out.hasRemaining()) {
                SSLEngineResult r = e.wrap(out, net[i]);
                if (talks) say(who + "wraps " + of(r));
                if (r.bytesProduced() == 0 && r.bytesConsumed() == 0) return did;
                did = true;
                continue;
            }
            net[1 - i].flip();
            int had = net[1 - i].remaining();
            SSLEngineResult r = e.unwrap(net[1 - i], in);
            net[1 - i].compact();
            if (talks) say(who + "unwraps " + r.getStatus() + " " + r.getHandshakeStatus() + " " + r.bytesProduced());
            if (r.bytesConsumed() == 0 && r.bytesProduced() == 0) return did;
            did = true;
        }
        return did;
    }
    static void shakes(SSLEngine c, SSLEngine s) throws Exception {
        ByteBuffer none = ByteBuffer.allocate(0), a = ByteBuffer.allocate(20000), b = ByteBuffer.allocate(20000);
        c.beginHandshake(); s.beginHandshake();
        while (goes(c, 0, none, a, false) | goes(s, 1, none, b, false));
    }
    static String session(SSLEngine e) throws Exception {
        SSLSession s = e.getSession();
        String t = s.getProtocol() + " " + s.getCipherSuite() + " id " + s.getId().length + " packets " + s.getPacketBufferSize() + " " + s.getApplicationBufferSize() + " valid " + s.isValid() + " alpn " + e.getApplicationProtocol();
        try { t += " peer " + s.getPeerCertificates().length; } catch (SSLPeerUnverifiedException x) { t += " " + x; }
        if (s instanceof ExtendedSSLSession) try { t += " names " + ((ExtendedSSLSession) s).getRequestedServerNames(); } catch (UnsupportedOperationException x) { t += " no names"; }
        return t;
    }
    static void run(String what, SSLContext cc, SSLContext sc, Consumer<SSLEngine> client, Consumer<SSLEngine> server) throws Exception {
        said.append(what).append('\n');
        net[0] = ByteBuffer.allocate(70000); net[1] = ByteBuffer.allocate(70000);
        SSLEngine c = cc.createSSLEngine("some.host", 443), s = sc.createSSLEngine();
        c.setUseClientMode(true); s.setUseClientMode(false);
        try {
            client.accept(c); server.accept(s);
            shakes(c, s);
        } catch (Throwable t) { tells(t); }
        ByteBuffer none = ByteBuffer.allocate(0), a = ByteBuffer.allocate(40000), b = ByteBuffer.allocate(40000);
        for (int i = 0; i < 2; i++) try { goes(s, 1, none, b, false); goes(c, 0, none, a, false); } catch (Throwable t) { tells(t); }
        try { say("client " + session(c)); say("server " + session(s)); } catch (Throwable t) { tells(t); }
        if (c.getSession().isValid() && s.getSession().isValid() && c.getHandshakeStatus() == HandshakeStatus.NOT_HANDSHAKING) try {
            byte[] big = new byte[20000]; for (int i = 0; i < big.length; i++) big[i] = (byte) (i * 7);
            goes(c, 0, ByteBuffer.wrap(big), a, true); goes(s, 1, ByteBuffer.wrap("hello".getBytes()), b, true); goes(s, 1, ByteBuffer.wrap("hello".getBytes()), b, true); goes(c, 0, none, a, true);
            say("sums " + Arrays.hashCode(Arrays.copyOf(b.array(), b.position())) + " " + new String(a.array(), 0, a.position()) + " same " + Arrays.equals(big, Arrays.copyOf(b.array(), b.position())));
            c.closeOutbound(); goes(c, 0, none, a, true); goes(s, 1, none, b, true); goes(c, 0, none, a, true);
            say("closed " + c.isInboundDone() + c.isOutboundDone() + s.isInboundDone() + s.isOutboundDone());
        } catch (Throwable t) { tells(t); }
        System.out.print(said); said.setLength(0);
    }
    static Consumer<SSLEngine> all(Object... a) {
        return e -> {
            SSLParameters p = e.getSSLParameters();
            for (Object o : a) {
                String s = (String) o, v = s.substring(s.indexOf('=') + 1);
                if (s.startsWith("v=")) p.setProtocols(v.split(","));
                if (s.startsWith("c=")) p.setCipherSuites(v.split(","));
                if (s.startsWith("a=")) p.setApplicationProtocols(v.split(","));
                if (s.equals("need")) p.setNeedClientAuth(true);
                if (s.equals("want")) p.setWantClientAuth(true);
                if (s.startsWith("n=")) p.setServerNames(Arrays.asList(new SNIHostName(v)));
                if (s.startsWith("g=")) groups(p, v.split(","));
            }
            e.setSSLParameters(p);
        };
    }
    public static void main(String[] args) throws Exception {
        SSLContext c = context(false, true, true, false), s = context(true, true, true, false), e = context(true, true, false, false), r = context(true, false, true, false), n = context(true, false, false, false);
        run("plain", c, s, all(), all());
        run("plain again", c, s, all(), all());
        run("1.2", c, s, all("v=TLSv1.2"), all());
        run("1.2 again", c, s, all("v=TLSv1.2"), all());
        run("rsa", c, r, all("v=TLSv1.2"), all());
        run("rsa 1.3", c, r, all(), all());
        run("alpn", c, s, all("a=h2,http/1.1"), all("a=http/1.1"));
        run("alpn 1.2", c, s, all("a=h2,http/1.1", "v=TLSv1.2"), all("a=http/1.1,h2"));
        run("alpn none", c, s, all("a=h2"), all("a=x"));
        run("need", c, s, all(), all("need"));
        run("need 1.2", c, s, all("v=TLSv1.2"), all("need"));
        run("need, none", context(false, false, false, false), s, all(), all("need"));
        run("need, none 1.2", context(false, false, false, false), s, all("v=TLSv1.2"), all("need"));
        run("want, none", context(false, false, false, false), s, all(), all("want"));
        run("no key", c, n, all(), all());
        run("no key 1.2", c, n, all("v=TLSv1.2"), all());
        run("no trust", context(false, true, true, true), s, all(), all());
        run("no trust 1.2", context(false, true, true, true), s, all("v=TLSv1.2"), all());
        run("no trust in client", c, context(true, true, true, true), all(), all("need"));
        run("versions", c, s, all("v=TLSv1.3"), all("v=TLSv1.2"));
        run("name", c, s, all("n=other.host"), all());
        for (String x : new String[] {"TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA", "TLS_RSA_WITH_AES_128_GCM_SHA256", "TLS_RSA_WITH_AES_256_CBC_SHA", "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256", "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384"})
            run(x, c, s, all("c=" + x, "v=TLSv1.2"), all("c=" + x));
        run("other suites", c, s, all("c=TLS_RSA_WITH_AES_256_CBC_SHA", "v=TLSv1.2"), all("c=TLS_RSA_WITH_AES_128_CBC_SHA"));
        for (String x : new String[] {"X25519", "secp256r1", "secp384r1", "X25519MLKEM768"}) run("group " + x, c, s, all("g=" + x), all());
        run("other groups", c, s, all("g=X25519"), all("g=secp256r1"));
        run("other first", c, s, all("g=X25519,secp384r1"), all("g=secp384r1"));
        run("another name", c, s, x -> {}, x -> x.setWantClientAuth(true));
    }
}
