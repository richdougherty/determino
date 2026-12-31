package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What became of all data that was sent while the world was observed: the result of {@link World#networkSummary}. Printed, it
 * shows the flows, the totals of the datagrams, and each datagram that was never sent, resent, or not delivered.
 *
 * <p>It covers sockets only: data that a program kept in its own queue and never wrote is not included. Compare
 * {@link Flow#written} with what the program should have written to find that.
 *
 * @param flows one for each direction of each connection that carried bytes
 * @param datagrams one for each distinct datagram
 * @param text what is printed
 */
public record NetworkSummary(List<Flow> flows, List<Datagram> datagrams, String text) {
    /**
     * What became of the bytes in one direction of a connection.
     *
     * @param sender the address and port of the end that wrote them
     * @param receiver the address and port of the end that reads them
     * @param written how many bytes the sender's program wrote
     * @param read how many of them the receiver's program read
     * @param unread how many are in the receive buffer
     * @param inFlight how many have not arrived: in the sender's send buffer or on the network
     * @param dropped how many were discarded because an end was closed or reset before they were read
     */
    public record Flow(String sender, String receiver, long written, long read, long unread, long inFlight, long dropped) {}

    /**
     * One distinct datagram, and how often each thing happened to it. Datagrams with the same ports and data count as one.
     *
     * @param sender the port it was sent from
     * @param receiver the port it was sent to
     * @param data its bytes
     * @param sent how often the system accepted it
     * @param failed how often sending it failed, for example with {@code EAGAIN} because the send buffer was full
     * @param received how often a program received it
     * @param pending how many copies are in flight or in the receive buffer
     * @param isUndelivered whether a copy was sent that no program received and that is not pending
     */
    public record Datagram(int sender, int receiver, byte[] data, long sent, long failed, long received, long pending,
            boolean isUndelivered) {
        /** The bytes as UTF-8 text. */
        public String text() {
            return new String(data, StandardCharsets.UTF_8);
        }

        /** Two are equal if all their parts are, the bytes by their values. */
        @Override
        public boolean equals(Object other) {
            return other instanceof Datagram d && d.sender == sender && d.receiver == receiver && d.sent == sent
                    && d.failed == failed && d.received == received && d.pending == pending
                    && d.isUndelivered == isUndelivered && Arrays.equals(d.data, data);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(data);
        }
    }

    /** Flows with dropped bytes. */
    public List<Flow> dropped() {
        return flows.stream().filter(f -> f.dropped() > 0).toList();
    }

    /** Datagrams that failed to send and that the program did not send again. */
    public List<Datagram> neverSent() {
        return datagrams.stream().filter(d -> d.failed() > 0 && d.sent() == 0).toList();
    }

    /** Datagrams that were sent more than once. Protocols that resend dropped packets do this on purpose. */
    public List<Datagram> resent() {
        return datagrams.stream().filter(d -> d.sent() > 1).toList();
    }

    /** Datagrams that were sent, that no program received, and that are not pending. */
    public List<Datagram> undelivered() {
        return datagrams.stream().filter(Datagram::isUndelivered).toList();
    }

    /** Whether nothing was dropped, never sent, resent, or not delivered. */
    public boolean isClean() {
        return dropped().isEmpty() && neverSent().isEmpty() && resent().isEmpty() && undelivered().isEmpty();
    }

    @Override
    public String toString() {
        return text;
    }

    static NetworkSummary of(List<String> words) {
        int next = 2;
        List<Flow> flows = new ArrayList<>();
        for (int i = Integer.parseInt(words.get(1)); i > 0; i--, next += 7) {
            long[] n = words.subList(next + 2, next + 7).stream().mapToLong(Long::parseLong).toArray();
            flows.add(new Flow(words.get(next), words.get(next + 1), n[0], n[1], n[2], n[3], n[4]));
        }
        List<Datagram> datagrams = new ArrayList<>();
        for (; next < words.size(); next += 8) {
            long[] n = words.subList(next + 3, next + 7).stream().mapToLong(Long::parseLong).toArray();
            datagrams.add(new Datagram(Integer.parseInt(words.get(next)), Integer.parseInt(words.get(next + 1)),
                    words.get(next + 2).getBytes(StandardCharsets.ISO_8859_1), n[0], n[1], n[2], n[3],
                    Boolean.parseBoolean(words.get(next + 7))));
        }
        return new NetworkSummary(List.copyOf(flows), List.copyOf(datagrams), words.get(0));
    }
}
