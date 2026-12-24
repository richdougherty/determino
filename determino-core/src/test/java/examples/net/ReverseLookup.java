package examples.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * Reverse lookups inside the sandbox: answered by the simulated network, never the host's resolver. ZooKeeper's
 * client calls getCanonicalHostName on every connect (SaslServerPrincipal); with a real lookup, where DNS was absent,
 * each one blocked the whole execution for 10 s of wall time.
 */
public final class ReverseLookup {
    public static String names() throws Exception {
        InetAddress db = InetAddress.getByName("db");
        InetAddress bare = InetAddress.getByAddress(db.getAddress()); // the same address, no name attached
        InetAddress other = InetAddress.getByName("10.200.0.9");      // a literal no simulated host has
        InetSocketAddress sa = new InetSocketAddress(bare, 2181);
        return db.getCanonicalHostName() + " " + bare.getHostName() + " " + bare.getCanonicalHostName() + " "
                + other.getCanonicalHostName() + " " + other.getHostName() + " " + sa.getHostName() + " "
                + InetAddress.getLoopbackAddress().getCanonicalHostName();
    }
}
