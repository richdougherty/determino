package examples.env;

import java.net.URLConnection;

/** Statics the JDK keeps for the whole JVM, that the next run could find changed. */
public final class LeftBehind {
    private LeftBehind() {}

    /** What the last run left in statics the JDK keeps for the whole JVM, if any: then leaves something in each. */
    public static String leavesNothing() throws Exception {
        javax.net.ssl.SSLSessionContext sessions = javax.net.ssl.SSLContext.getDefault().getClientSessionContext();
        java.lang.management.MemoryMXBean memory = java.lang.management.ManagementFactory.getMemoryMXBean();
        String found = "sessions " + sessions.getSessionCacheSize()
                + ", servers " + javax.management.MBeanServerFactory.findMBeanServer(null).size()
                + ", type " + URLConnection.guessContentTypeFromName("a.zzz")
                + ", verbose " + memory.isVerbose();
        sessions.setSessionCacheSize(7);
        javax.management.MBeanServer server = javax.management.MBeanServerFactory.createMBeanServer("run");
        URLConnection.setFileNameMap(name -> "run/" + name);
        memory.setVerbose(true);
        return found + "; then sessions "
                + javax.net.ssl.SSLContext.getDefault().getClientSessionContext().getSessionCacheSize()
                + ", server " + (javax.management.MBeanServerFactory.findMBeanServer(null).get(0) == server)
                + ", type " + URLConnection.guessContentTypeFromName("a.zzz");
    }

    /** The first bytes a TLS client sends from the default context: its random value among them. */
    public static String defaultTls() throws Exception {
        javax.net.ssl.SSLEngine e = javax.net.ssl.SSLContext.getDefault().createSSLEngine("host", 1);
        e.setUseClientMode(true);
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(e.getSession().getPacketBufferSize());
        e.wrap(java.nio.ByteBuffer.allocate(0), out);
        return java.util.HexFormat.of().formatHex(out.array(), 0, out.position());
    }
}
