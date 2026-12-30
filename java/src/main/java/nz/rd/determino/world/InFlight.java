package nz.rd.determino.world;

import java.util.Arrays;
import java.util.Set;

/**
 * What was sent and has not arrived: a datagram, or what one end of a connection has sent. One entry of
 * {@link World#inFlight}.
 *
 * @param protocol {@code tcp}, {@code udp}, or {@code icmp}
 * @param from the address and port of the sender
 * @param to the address and port of the receiver
 * @param flags {@code SYN}, {@code ACK}, {@code FIN}, and {@code RST} of a connection; {@code port unreachable} of ICMP
 * @param data the bytes
 * @param shown all of it as one line of text
 */
public record InFlight(String protocol, String from, String to, Set<String> flags, byte[] data, String shown) {
    /** Two entries are equal if all their parts are, the bytes by their values. */
    @Override
    public boolean equals(Object other) {
        return other instanceof InFlight f && f.shown.equals(shown) && Arrays.equals(f.data, data);
    }

    @Override
    public int hashCode() {
        return 31 * shown.hashCode() + Arrays.hashCode(data);
    }

    @Override
    public String toString() {
        return shown;
    }
}
