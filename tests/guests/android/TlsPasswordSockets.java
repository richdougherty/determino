import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.security.spec.*;
import java.util.*;
import java.util.function.*;
import javax.net.ssl.*;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;

/** Two engines of TLS that talk to each other. */
/** SSLSockets over pipes: whole programs on both sides. */
public class TlsPasswordSockets {
    static final String EC = "3082017e30820123a00302010202142d9b844f826a76b55b660a87f498ce417349f312300a06082a8648ce3d04030230143112301006035504030c096c6f63616c686f7374301e170d3237303130313232313532325a170d3237303133313232313532325a30143112301006035504030c096c6f63616c686f73743059301306072a8648ce3d020106082a8648ce3d0301070342000475727c5fe50faf204d534bc7b1d6b58d91f338a87c7ac545450e3382211036d92770c425185efc8197773998b20124e5920cead5a40cc368d535a25ea78f78eca3533051301d0603551d0e04160414cacd63ac7175e286a7a47bd39825fee26c3cc973301f0603551d23041830168014cacd63ac7175e286a7a47bd39825fee26c3cc973300f0603551d130101ff040530030101ff300a06082a8648ce3d04030203490030460221008a7ee42f89dfd848f584dfae2d5a22e09fa5067f15d168c54ac62ffd529039ec022100c88a75fb77427d9da456f3606bdb790b08434fdb0b700fc6759569a8480d7225", EK = "308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b02010104204600558071dd6b6a968254835b37289a2e01bbe3df8c0a8f6fca7ba9be192cfda1440342000475727c5fe50faf204d534bc7b1d6b58d91f338a87c7ac545450e3382211036d92770c425185efc8197773998b20124e5920cead5a40cc368d535a25ea78f78ec", RC = "30820309308201f1a0030201020214368bcac28f60aa4748c8db923ff6c7589d225822300d06092a864886f70d01010b050030143112301006035504030c096c6f63616c686f7374301e170d3237303130313232313532325a170d3237303133313232313532325a30143112301006035504030c096c6f63616c686f737430820122300d06092a864886f70d01010105000382010f003082010a0282010100a5950c68fa4cbfb6128b64fbd8178c7a35c8b7b8fb16e337a5552f14d9b48164aae808d395984eefb76aba91e21b1639e9a182930b3ce811bb5e0784cc1a6199c1c3647e8a933cc8d23ca6d738db1dc7637bd273ad6eb59ef8687e05a3d2c6a96aebe5b06cb6dd04d86547f1a073b079f0a763b0d860438d72601384b289ec67724037dc629e772ccf957d0b3aaaa9399551353df54c7cf9665449681c0bdbaaf07ced9ec5c28ac4454e5e07bdad474fa6aa3e9166934f84b68affe1d235d400449b549568592e9632cbcfcc357cbf6a5b6807d0462c6508107251eff3c20ced7c0833c0ffa20fb3a82ca700cea1a6526cf3ac035f6060782b7b5ce3f9209a710203010001a3533051301d0603551d0e04160414503f3ba80f7b79dd3f1641b758a7a2b1bec35b2f301f0603551d23041830168014503f3ba80f7b79dd3f1641b758a7a2b1bec35b2f300f0603551d130101ff040530030101ff300d06092a864886f70d01010b050003820101001cb125f3699ab232053b62998e92b84705fb2a3840c392dc2dffdfea8b962964213b8f37563d9ae686ddc05bf7ba2850ce7dd158b45d61e6c167475fab94d0f3b984e0761259661e0490bcef0e8621e0d0d4bf9a4e388ceac8eecff3537f1193d0f90c4cc4d752d21ea49e15a404b8de4a4568c9c90acb1b51e6eea9654649da68d0eea05d4511ac75617d0bb348de9c1ded4774b46d32cb1ab4cdf6fddb9d143142e515f06d377464b083e55210ac4bc5dbd22a12e5b400820b010415376c319981d004bc23d16fc80bd9fa773812d85bc23442a0d83eae19580082d8de51f0632629bf1772e8eeac34b62f5310145000eada289865f22bb0562f5fba36cd98", RK = "308204be020100300d06092a864886f70d0101010500048204a8308204a40201000282010100a5950c68fa4cbfb6128b64fbd8178c7a35c8b7b8fb16e337a5552f14d9b48164aae808d395984eefb76aba91e21b1639e9a182930b3ce811bb5e0784cc1a6199c1c3647e8a933cc8d23ca6d738db1dc7637bd273ad6eb59ef8687e05a3d2c6a96aebe5b06cb6dd04d86547f1a073b079f0a763b0d860438d72601384b289ec67724037dc629e772ccf957d0b3aaaa9399551353df54c7cf9665449681c0bdbaaf07ced9ec5c28ac4454e5e07bdad474fa6aa3e9166934f84b68affe1d235d400449b549568592e9632cbcfcc357cbf6a5b6807d0462c6508107251eff3c20ced7c0833c0ffa20fb3a82ca700cea1a6526cf3ac035f6060782b7b5ce3f9209a7102030100010282010000f53e4cf8846b7d87039b1ccbe6185022b1dbc241b84dade63d25186bf4069049b42da23a6a2c56bdb5c13393de7a95463142db4d442d1c367c779dab3d4c804265e4d5c896767d10f3a736ca8e40a6052b7e64609b5488ac16400312021257d6405c2400ffae82ac7fd5828e88ecd09fcafacc2ca1a347bfb82794c120597cf354331c69c46076c588638cd740933bef361a3fa4227982ad3a38047d9596afed66e0c9f0fa631380a7a436dbdf8798334abc5f6e49cffdec7257af006b268474d940f4f1d2c92f66ce18e76c140613ff21b1d38185f578d888739ea81d738a817a53311d60a7c9a35194dab6e2f0c2c26fb5ba4c34dea3316bbb398390a5b902818100e7feb7a9cadc85aaa18f35d6e56a569f8d89c34b75754d460fe7430f9c2e7796633f0d5c5acb62a8c8a3f9a38d1ef37ae776057cdade0ffb0a0e69c75157e6c3b83ee0a032236fd9b2c96571fecbb6eb2432245b5936c0ba423a0bbcb6c77897b91910f4e11b9989e270ff05e908122adb143fe0a8582e759019ddfa090252b502818100b6b721ef9bd67e1151232447422da6fda76e3ce5132c625927af5cf688236cbbeeb596c9d54eaa99eca54de2b95a22f38b259880e9d77e0e6299fb088ae4457f97b271592c0a1421719b4fc863da000b2bb752d606a3b99748561a776243d78af966301dc46ef1beccac92bcd81ac5fb5370cf4467b31e0ceb8d2bb3f449124d02818100a525b91ec08f5d03cb8083e617682c83e620c48a69f1f7f1410ef2b921081f0f4a552f30a85d923cee9f73ed4e5f531a11bcfd491510f13556c24de09a72458edc10be9cab3478c1f338d4e3626b282a9998ac32eefe40121764f4c801215c223d9caf6a72f8cfc2cd147d267aedc8e9030d962f5a077403327287871f74ace5028180012e9e2196b8848848261a0dfbf79fa4f4785a1c814b4037a37216ffe151995a7de8ded8df706ada2415cdb331cfcb7a17e45e60372315c5b20d9cfa292be0e73a6c051fb6913a201d440bf817ed4922c95d9e4394376af3f79bd6fffebac1a23c8ad4b4dc987b27e8db14f7f3cdf889efb8431f062cba7d0ae916e74b254de102818100873d0b5c8ff92f916d39230d13f35a651dd7d2fbba9354dea6102d7017cd97c004256f1dd22a9097f6bb2d4ae2a2cd27d629b7813c96fafd0a2108082ee79d532c58979c6217b7630d862b8deec1e4711afbd7ec601309696cf01f4e26366a0f09015f7f00d43b84b0df72c9636e7ec14cd8689efc62f3d18bbe6ec4b3312658";
    static byte[] un(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }
    static String clean(String s) { return s.replaceAll("localhost/127.0.0.1:[0-9]+|port=[0-9]+", "PORT").replaceAll("ssl=0x[0-9a-f]+", "ssl=X").replaceAll(" 0x[0-9a-f]+:", " P:"); }
    static PrivateKey key(String kind, String k) throws Exception { return KeyFactory.getInstance(kind).generatePrivate(new PKCS8EncodedKeySpec(un(k))); }
    static X509Certificate cert(String c) throws Exception { return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(un(c))); }

    static class Keys extends X509ExtendedKeyManager {
        final String who; final boolean ec, rsa;
        Keys(String who, boolean ec, boolean rsa) { this.who = who; this.ec = ec; this.rsa = rsa; }
        String pick(String[] kinds, String why) { for (String k : kinds) { if (ec && k.startsWith("EC")) return "ec"; if (rsa && k.startsWith("RSA")) return "rsa"; } return null; }
        public String chooseEngineClientAlias(String[] k, Principal[] p, SSLEngine e) { say(who + " asked for a key of " + Arrays.toString(k) + " by " + Arrays.toString(p)); return pick(k, "client"); }
        public String chooseEngineServerAlias(String k, Principal[] p, SSLEngine e) { say(who + " asked for a key of " + k); return pick(new String[] {k}, "server"); }
        public String chooseClientAlias(String[] k, Principal[] p, java.net.Socket s) { say(who + " asked for a key of " + Arrays.toString(k)); return pick(k, "client"); }
        public String chooseServerAlias(String k, Principal[] p, java.net.Socket s) { say(who + " asked for a key of " + k); return pick(new String[] {k}, "server"); }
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
    static synchronized void say(String s) { said.append("  ").append(clean(s)).append('\n'); }
    static void tells(Throwable t) { String s = t.toString(); for (t = t.getCause(); t != null; t = t.getCause()) s += " by " + t; say(s); }

    static SSLContext context(boolean server, boolean ec, boolean rsa, boolean no) throws Exception {
        SSLContext c = SSLContext.getInstance("TLS");
        String who = server ? "server" : "client";
        c.init(new KeyManager[] {new Keys(who, ec, rsa)}, new TrustManager[] {new Trusts(who, no)}, null);
        return c;
    }

    static final InetAddress HERE; static { try { HERE = InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1}); } catch (UnknownHostException e) { throw new Error(e); } }
    interface Side { void does(SSLSocket s) throws Exception; }
    /** One way of a connection. */
    static class Way {
        final ArrayDeque<Byte> held = new ArrayDeque<>(); boolean over, gone; int wait;
        final OutputStream out = new OutputStream() {
            public void write(int b) throws IOException { write(new byte[] {(byte) b}, 0, 1); }
            public void write(byte[] b, int at, int n) throws IOException { synchronized (Way.this) { if (gone || over) throw new SocketException("Broken pipe"); for (int i = 0; i < n; i++) held.add(b[at + i]); Way.this.notifyAll(); } }
        };
        final InputStream in = new InputStream() {
            public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 255; }
            public int available() { synchronized (Way.this) { return held.size(); } }
            public int read(byte[] b, int at, int n) throws IOException { synchronized (Way.this) {
                try { if (held.isEmpty() && !over && !gone) { long end = System.nanoTime() + wait * 1000000L; while (wait > 0 && held.isEmpty() && !over && !gone) { long left = (end - System.nanoTime()) / 1000000; if (left <= 0) throw new SocketTimeoutException("Read timed out"); Way.this.wait(left); } while (held.isEmpty() && !over && !gone) Way.this.wait(); } } catch (InterruptedException e) { throw new Error(e); }
                if (gone) throw new SocketException("Socket closed");
                if (held.isEmpty()) return -1;
                int k = Math.min(n, held.size()); for (int i = 0; i < k; i++) b[at + i] = held.remove(); return k;
            } }
        };
    }
    static class Piped extends Socket {
        final Way from, to; boolean closed; SSLSocket over;
        Piped(Way from, Way to) { this.from = from; this.to = to; }
        public InputStream getInputStream() { return from.in; }
        /** What is written first is within the handshake. There is no class here to count it with. */
        public OutputStream getOutputStream() {
            try { java.lang.reflect.Field f = Class.forName("com.android.org.conscrypt.ConscryptEngineSocket").getDeclaredField("handshakeStartedMillis"); f.setAccessible(true); if (over != null) f.setLong(over, 0); } catch (ReflectiveOperationException e) { throw new Error(e); }
            return to.out;
        }
        public void close() { synchronized (this) { closed = true; } synchronized (from) { from.gone = true; from.notifyAll(); } synchronized (to) { to.over = true; to.notifyAll(); } }
        public void shutdownOutput() { synchronized (to) { to.over = true; to.notifyAll(); } }
        public void shutdownInput() { synchronized (from) { from.over = true; from.notifyAll(); } }
        public boolean isClosed() { return closed; }
        public boolean isConnected() { return true; }
        public boolean isBound() { return true; }
        public void setSoTimeout(int n) { from.wait = n; }
        public int getSoTimeout() { return from.wait; }
        public void setTcpNoDelay(boolean b) {}
        public InetAddress getInetAddress() { return HERE; }
        public int getPort() { return 443; }
        public String toString() { return "piped"; }
    }
    /** What both say, each in its own order. */
    static void run(String what, SSLContext cc, SSLContext sc, Side client, Side server) throws Exception {
        System.out.println(what);
        Way one = new Way(), other = new Way();
        String[] at = new String[1];
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) sc.getSocketFactory().createSocket(new Piped(one, other), "localhost", 443, true)) { s.setUseClientMode(false); server.does(s); at[0] = "  server fine"; } catch (Throwable e) { at[0] = "  server " + full(e); }
        });
        t.start();
        String own; Piped mine = new Piped(other, one);
        try (SSLSocket s = (SSLSocket) cc.getSocketFactory().createSocket(mine, "localhost", 443, true)) { mine.over = s; s.setSoTimeout(20000); client.does(s); own = "  client fine"; } catch (Throwable e) { own = "  client " + full(e); }
        mine.close(); t.join();
        List<String> lines = new ArrayList<>(Arrays.asList(said.toString().split("\n"))); said.setLength(0);
        Collections.sort(lines);
        for (String x : lines) if (!x.isEmpty()) System.out.println(x);
        System.out.println(own); System.out.println(at[0]);
    }
    static String full(Throwable t) { String s = clean(t.toString()); for (t = t.getCause(); t != null; t = t.getCause()) s += " by " + clean(t.toString()); return s; }
    static String line(SSLSocket s) throws IOException { StringBuilder b = new StringBuilder(); InputStream in = s.getInputStream(); int c; while ((c = in.read()) >= 0 && c != '\n') b.append((char) c); return b + (c < 0 ? "|end" : ""); }
    static void puts(SSLSocket s, String t) throws IOException { s.getOutputStream().write((t + "\n").getBytes(StandardCharsets.UTF_8)); }
    static String about(SSLSocket s) throws Exception { SSLSession e = s.getSession(); return e.getProtocol() + " " + e.getCipherSuite() + " " + e.getPeerHost() + " " + s.getApplicationProtocol() + " " + e.isValid(); }
    static final Side talks = s -> { puts(s, "hello"); say("client hears " + line(s)); say("client " + about(s)); };
    static final Side hears = s -> { say("server hears " + line(s)); puts(s, "yes"); say("server " + about(s).replaceAll("127.0.0.1|localhost", "HOST")); };
    static Object make(String n, Object... a) throws Exception {
        try { java.lang.reflect.Constructor<?> k = Class.forName("com.android.org.conscrypt." + n).getDeclaredConstructors()[0]; k.setAccessible(true); return k.newInstance(a); } catch (java.lang.reflect.InvocationTargetException e) { throw (Exception) e.getCause(); }
    }
    static SSLContext by(boolean server, String word, int left, String... names) throws Exception { return both(new KeyManager[] {keys(server, word, left, names)}, new TrustManager[] {(TrustManager) make("Spake2PlusTrustManager")}); }
    static KeyManager keys(boolean server, String word, int left, String... names) throws Exception {
        String[] n = {"about", "client", "server"}; System.arraycopy(names, 0, n, 0, names.length);
        return (KeyManager) make("Spake2PlusKeyManager", n[0].getBytes(), word.getBytes(), n[1].getBytes(), n[2].getBytes(), !server, left);
    }
    static SSLContext both(KeyManager[] k, TrustManager[] t) throws Exception { SSLContext c = SSLContext.getInstance("TLS"); c.init(k, t, null); return c; }
    static void makes(String what, KeyManager[] k, TrustManager... t) { System.out.print(what + ": "); try { both(k, t); System.out.println("fine"); } catch (Throwable x) { System.out.println(full(x)); } }
    static Side with(String... versions) { return x -> { x.setEnabledProtocols(versions); talks.does(x); }; }
    public static void main(String[] args) throws Exception {
        for (String n : new String[] {"KeyManagerFactory", "TrustManagerFactory"}) System.out.println(java.security.Security.getProviders(n + ".PAKE").length);
        SSLContext c = by(false, "a word", 2), s = by(true, "a word", 2);
        run("plain", c, s, talks, hears);
        run("again", c, s, talks, hears);
        run("alpn", c, s, x -> { SSLParameters p = x.getSSLParameters(); p.setApplicationProtocols(new String[] {"h2", "a"}); x.setSSLParameters(p); talks.does(x); }, x -> { SSLParameters p = x.getSSLParameters(); p.setApplicationProtocols(new String[] {"a"}); x.setSSLParameters(p); hears.does(x); });
        run("old client", c, s, with("TLSv1.2"), hears);
        run("old server", c, s, talks, x -> { x.setEnabledProtocols(new String[] {"TLSv1.2"}); hears.does(x); });
        run("need", c, s, talks, x -> { x.setNeedClientAuth(true); hears.does(x); });
        SSLContext w = by(false, "a ward", 1);
        for (int i = 0; i < 3; i++) run("wrong " + i, w, s, talks, hears);
        run("right again", c, s, talks, hears);
        run("other names", by(false, "a word", 2, "about", "you"), s, talks, hears);
        SSLContext x = context(false, true, true, false), y = context(true, true, true, false);
        run("client with certificates", x, by(true, "a word", 2), talks, hears);
        run("server with certificates", c, y, talks, hears);
        TrustManager t = (TrustManager) make("Spake2PlusTrustManager"); KeyManager k = keys(false, "a", 1);
        makes("keys only", new KeyManager[] {k});
        makes("trusts only", new KeyManager[0], t);
        byte[] b = {1};
        for (int i = 0; i < 4; i++) { Object[] a = {b, b, b, b, true, 1}; a[i] = null; makes("null " + i, new KeyManager[] {(KeyManager) make("Spake2PlusKeyManager", a)}, t); }
        SSLEngine e = c.createSSLEngine("some.host", 443); e.setUseClientMode(true);
        System.out.println(Arrays.toString(e.getSSLParameters().getProtocols()) + Arrays.toString(e.getSSLParameters().getCipherSuites()));
        System.exit(0);
    }
}
