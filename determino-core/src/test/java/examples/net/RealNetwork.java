package examples.net;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.URL;

/**
 * The JDK's own networking, which would reach the real network: each refused where the program reaches it; and the
 * JDK's HTTP clients and asynchronous channels, which are inside.
 */
public final class RealNetwork {
    private RealNetwork() {}

    public static String https() throws Exception {
        try (InputStream in = new URL("https://example.invalid/").openStream()) {
            return "read " + in.read();
        }
    }

    /** On the run's network, where nobody has this name. */
    public static String http() throws Exception {
        try (InputStream in = new URL("http://example.invalid/").openStream()) {
            return "read " + in.read();
        } catch (java.net.UnknownHostException e) {
            return "unknown " + e.getMessage();
        }
    }

    public static String async() throws Exception {
        return "open " + java.nio.channels.AsynchronousSocketChannel.open().isOpen();
    }

    public static String httpClient() {
        return "client " + (java.net.http.HttpClient.newHttpClient().version() == java.net.http.HttpClient.Version.HTTP_2);
    }

    /** What isn't the network: a class-path resource, opened as it is; names, without a resolver. */
    public static String local() throws Exception {
        URL u = RealNetwork.class.getResource("RealNetwork.class");
        int first;
        try (InputStream in = u.openStream()) {
            first = in.read();
        }
        InetAddress[] all = InetAddress.getAllByName("db1");
        InetAddress literal = InetAddress.getByAddress(new byte[] {10, 1, 2, 3});
        return Integer.toHexString(first) + " " + all.length + " " + all[0].getHostName() + " " + literal.getHostName()
                + " " + InetAddress.getLoopbackAddress().getCanonicalHostName();
    }
}
