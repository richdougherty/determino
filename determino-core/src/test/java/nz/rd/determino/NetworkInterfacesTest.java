package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.Interfaces;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/**
 * Network interfaces are the simulated host's, never the real machine's. Two hosts are two nodes of a
 * {@link Cluster}; the presets are {@link Interfaces}.
 */
class NetworkInterfacesTest {
    private static String describe() {
        return Scenario.of(Interfaces.class, "describe").run(Oracle.usual()).label();
    }

    private static String describe(nz.rd.determino.NetworkInterfaces preset) {
        return Scenario.of(Interfaces.class, "describe").networkInterfaces(preset).run(Oracle.usual()).label();
    }

    private static String twoHosts() {
        return twoHosts(nz.rd.determino.NetworkInterfaces.TYPICAL);
    }

    private static String twoHosts(nz.rd.determino.NetworkInterfaces preset) {
        return Cluster.of(Interfaces.class).networkInterfaces(preset)
                .node("alpha", Interfaces.class.getName(), "describe")
                .node("beta", Interfaces.class.getName(), "describe")
                .run(Oracle.usual(), h -> {
                    h.start("alpha");
                    h.start("beta");
                    h.emit(h.call("alpha", Interfaces.class.getName(), "describe") + " | " + h.call("beta", Interfaces.class.getName(), "describe"));
                }).label();
    }

    @Test
    void aHostHasLoopbackAndAnEth0WithItsOwnMac() {
        String r = describe();
        assertTrue(r.startsWith("lo up loopback mac=none [127.0.0.1, 0:0:0:0:0:0:0:1] /8; eth0 up mac=02:"), r);
        assertTrue(r.contains("[10."), r);
        assertEquals(r, describe(), "the same every run");
    }

    @Test
    void eachHostHasItsOwnMac() {
        String r = twoHosts();
        String[] parts = r.split(" \\| ");
        assertEquals(2, parts.length, r);
        assertTrue(parts[1].contains("eth0 up mac=02:"), r);
        assertNotEquals(mac(parts[0]), mac(parts[1]), r);
        assertEquals(r, twoHosts(), "the same every run");
    }

    @Test
    void thePresetsAreWhatRealMachinesReport() {
        assertEquals("lo up loopback mac=none [127.0.0.1, 0:0:0:0:0:0:0:1] /8", describe(nz.rd.determino.NetworkInterfaces.LOOPBACK_ONLY));
        assertEquals("SocketException: No network interfaces configured", describe(nz.rd.determino.NetworkInterfaces.NONE));
        assertTrue(describe(nz.rd.determino.NetworkInterfaces.NO_MAC).contains("eth0 up mac=none"));
        assertTrue(describe(nz.rd.determino.NetworkInterfaces.ZERO_MAC).contains("eth0 up mac=00:00:00:00:00:00"));
        assertTrue(describe(nz.rd.determino.NetworkInterfaces.MAC_FAILS).contains("eth0 up mac=threw"));
        assertTrue(describe(nz.rd.determino.NetworkInterfaces.DOWN).contains("eth0 down mac=02:"));
        String same = twoHosts(nz.rd.determino.NetworkInterfaces.SAME_MAC);
        String[] parts = same.split(" \\| ");
        assertEquals(mac(parts[0]), mac(parts[1]), same);
    }

    private static String mac(String described) {
        int i = described.indexOf("eth0");
        return described.substring(described.indexOf("mac=", i), described.indexOf(' ', described.indexOf("mac=", i)));
    }

    /** What a JVM says where {@code /etc/resolv.conf} is empty; the real machine's servers would differ between machines. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aHostHasNoNameServers() {
        for (int run = 0; run < 2; run++) {
            assertEquals("dns://", dns("servers"));
        }
    }

    /** Accepted: a question by JNDI goes out through the JDK's own sockets, not the run's, so the run stops before it. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aQuestionToANameServerIsNotModelled() throws Exception {
        String asked = dns("mailServers");
        assertTrue(asked.startsWith("UNSUPPORTED(real I/O"), asked);
        assertTrue(asked.contains("(the host's resolver): com.sun.jndi.dns.DnsClient, through "), asked);
        // Not by the native it gets to first: with the server's name in the JVM's cache, that was another.
        java.net.InetAddress.getByName("localhost");
        assertEquals(asked, dns("mailServers"));
    }

    private static String dns(String program) {
        return Scenario.of(examples.net.NameServers.class, program).run(Oracle.usual()).label();
    }
}
