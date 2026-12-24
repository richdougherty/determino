package examples.dist;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import nz.rd.determino.Guest;

/**
 * Leader election by timeout, on two hosts. Node A leads and sends B a heartbeat every 20 ms;
 * B acknowledges each, and takes over if it hears nothing for 50 ms. A partition between them
 * (or slow messages) must not leave both leading at once: A has to step down first. It holds a
 * 40 ms lease, renewed by B's acknowledgements, and leads only while that lease holds.
 * Where the lease is measured from is the whole difference:
 * <ul>
 *   <li>{@code NO_LEASE}: A never steps down. Any partition gives two leaders.</li>
 *   <li>{@code LEASE_FROM_ACK}: from when the acknowledgement arrives. A slow acknowledgement
 *       stretches A's lease past B's timeout, which started when B received the heartbeat.</li>
 *   <li>{@code LEASE_FROM_SEND}: from when the acknowledged heartbeat was sent, before B could
 *       have received it. Safe, whatever the delays (both use the same clock).</li>
 * </ul>
 */
public final class Lease {
    private Lease() {}

    static final long HEARTBEAT = 20;
    static final long LEASE = 40;
    static final long ELECTION = 50;

    /** Who believes they lead, and whether two ever did at once. */
    static final class Leaders {
        private final Map<String, Boolean> leading = new HashMap<>();
        private String overlap;

        synchronized void set(String node, boolean leader) {
            leading.put(node, leader);
            if (leading.values().stream().filter(b -> b).count() > 1 && overlap == null) {
                overlap = "split brain";
            }
        }

        synchronized String result() {
            return overlap == null ? "never two leaders" : overlap;
        }
    }

    public static String scenario(String variant) throws Exception {
        Leaders leaders = new Leaders();
        Guest.setHost("10.0.0.2");
        ServerSocket server = new ServerSocket();
        server.bind(new InetSocketAddress("10.0.0.2", 7000));
        Thread b = new Thread(() -> nodeB(server, leaders), "B");
        b.setDaemon(true);
        b.start();
        Guest.setHost("10.0.0.1");
        Thread a = new Thread(() -> nodeA(variant, leaders), "A");
        a.setDaemon(true);
        a.start();
        Thread.sleep(300);
        return leaders.result();
    }

    static void nodeA(String variant, Leaders leaders) {
        leaders.set("A", true);
        try (Socket s = new Socket("10.0.0.2", 7000)) {
            OutputStream out = s.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            Map<Integer, Long> sent = new HashMap<>();
            long leaseStart = System.currentTimeMillis();
            int seq = 0;
            long nextBeat = System.currentTimeMillis();
            for (;;) {
                long now = System.currentTimeMillis();
                if (now >= nextBeat) {
                    sent.put(seq, now);
                    out.write(("hb " + seq++ + "\n").getBytes(StandardCharsets.UTF_8));
                    nextBeat = now + HEARTBEAT;
                }
                boolean leader = variant.equals("NO_LEASE") || System.currentTimeMillis() < leaseStart + LEASE;
                leaders.set("A", leader);
                // Wake for the next heartbeat, an acknowledgement, or the lease running out.
                long wake = nextBeat;
                if (leader && !variant.equals("NO_LEASE")) {
                    wake = Math.min(wake, leaseStart + LEASE);
                }
                s.setSoTimeout((int) Math.max(1, wake - System.currentTimeMillis()));
                try {
                    String line = in.readLine();
                    if (line == null) {
                        return;
                    }
                    int acked = Integer.parseInt(line.substring(4)); // "ack <seq>"
                    long renewed = variant.equals("LEASE_FROM_SEND") ? sent.get(acked) : System.currentTimeMillis();
                    leaseStart = Math.max(leaseStart, renewed);
                } catch (SocketTimeoutException e) {
                    // On to the next heartbeat, or the lease check.
                }
            }
        } catch (IOException e) {
            leaders.set("A", false);
        }
    }

    static void nodeB(ServerSocket server, Leaders leaders) {
        leaders.set("B", false);
        try (Socket s = server.accept()) {
            s.setSoTimeout((int) ELECTION);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            for (;;) {
                try {
                    String line = in.readLine();
                    if (line == null) {
                        return;
                    }
                    out.write(("ack " + line.substring(3) + "\n").getBytes(StandardCharsets.UTF_8));
                } catch (SocketTimeoutException e) {
                    leaders.set("B", true); // Nothing from A for too long: take over.
                    return;
                }
            }
        } catch (IOException e) {
            // Done.
        }
    }
}
