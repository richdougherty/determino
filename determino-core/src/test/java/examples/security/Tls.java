package examples.security;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.TrustManagerFactory;

/** SecureRandom and TLS in the sandbox: what a seed should replay. */
public class Tls {
    /** Each wrap's output: side, length, and a digest prefix (to see which record doesn't replay). */
    static final StringBuilder records = new StringBuilder();

    /** {@link #handshake}'s result, then each record. */
    public static String handshakeRecords(byte[] p12, String protocol) throws Exception {
        records.setLength(0);
        String result = handshake(p12, protocol);
        return result + "; records " + records.toString().trim();
    }

    /** Draws from every way of getting a SecureRandom. */
    public static String secureRandoms() throws Exception {
        SecureRandom a = new SecureRandom();
        SecureRandom b = new SecureRandom(new byte[] {1, 2, 3});
        SecureRandom c = SecureRandom.getInstance("SHA1PRNG");
        SecureRandom d = SecureRandom.getInstanceStrong();
        byte[] bytes = new byte[8];
        d.nextBytes(bytes);
        return a.nextLong() + " " + b.nextInt() + " " + c.nextInt() + " " + HexFormat.of().formatHex(bytes)
                + " " + HexFormat.of().formatHex(SecureRandom.getSeed(4)) + " " + (a instanceof SecureRandom);
    }

    static SSLContext context(byte[] p12) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(new ByteArrayInputStream(p12), "changeit".toCharArray());
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null); // as most libraries do
        return ctx;
    }

    /**
     * A TLS handshake and one message each way between two SSLEngines, in memory. Returns the
     * protocol, what each side read, and a digest of every byte on the wire.
     */
    public static String handshake(byte[] p12, String protocol) throws Exception {
        SSLContext ctx = context(p12);
        SSLEngine client = ctx.createSSLEngine("localhost", 443);
        client.setUseClientMode(true);
        client.setEnabledProtocols(new String[] {protocol});
        SSLEngine server = ctx.createSSLEngine();
        server.setUseClientMode(false);
        server.setEnabledProtocols(new String[] {protocol});
        int size = client.getSession().getPacketBufferSize() * 2;
        ByteBuffer c2s = ByteBuffer.allocate(size), s2c = ByteBuffer.allocate(size);
        ByteBuffer clientIn = ByteBuffer.allocate(size), serverIn = ByteBuffer.allocate(size);
        ByteBuffer clientOut = ByteBuffer.wrap("hello from the client".getBytes(StandardCharsets.UTF_8));
        ByteBuffer serverOut = ByteBuffer.wrap("hello from the server".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        for (int i = 0; i < 200 && (clientOut.hasRemaining() || serverOut.hasRemaining()
                || serverIn.position() < 21 || clientIn.position() < 21); i++) {
            step(client, clientOut, c2s, wire);
            step(server, serverOut, s2c, wire);
            c2s.flip();
            unwrap(server, c2s, serverIn);
            c2s.compact();
            s2c.flip();
            unwrap(client, s2c, clientIn);
            s2c.compact();
        }
        String got = new String(serverIn.array(), 0, serverIn.position(), StandardCharsets.UTF_8) + " / "
                + new String(clientIn.array(), 0, clientIn.position(), StandardCharsets.UTF_8);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(wire.toByteArray());
        return client.getSession().getProtocol() + ": " + got + "; wire " + wire.size() + " bytes, sha256 "
                + HexFormat.of().formatHex(digest, 0, 8);
    }

    private static void step(SSLEngine engine, ByteBuffer app, ByteBuffer net, ByteArrayOutputStream wire) throws Exception {
        runTasks(engine);
        int before = net.position();
        engine.wrap(app, net);
        wire.write(net.array(), before, net.position() - before);
        if (net.position() > before) {
            records.append(engine.getUseClientMode() ? "C" : "S").append(net.position() - before).append(':')
                    .append(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(java.util.Arrays.copyOfRange(net.array(), before, net.position())), 0, 3)).append(' ');
        }
        runTasks(engine);
    }

    private static void unwrap(SSLEngine engine, ByteBuffer net, ByteBuffer app) throws Exception {
        while (net.hasRemaining()) {
            SSLEngineResult r = engine.unwrap(net, app);
            runTasks(engine);
            if (r.getStatus() != SSLEngineResult.Status.OK || r.bytesConsumed() == 0) {
                return;
            }
        }
    }

    private static void runTasks(SSLEngine engine) {
        Runnable task;
        while ((task = engine.getDelegatedTask()) != null) {
            task.run();
        }
    }
}
