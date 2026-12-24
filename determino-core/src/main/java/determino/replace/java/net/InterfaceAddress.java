package determino.replace.java.net;

import java.net.InetAddress;
import java.util.Objects;

/** {@code java.net.InterfaceAddress}, for the sandbox's {@link NetworkInterface}. */
public final class InterfaceAddress {
    private final InetAddress address;
    private final InetAddress broadcast;
    private final short prefix;

    InterfaceAddress(InetAddress address, InetAddress broadcast, short prefix) {
        this.address = address;
        this.broadcast = broadcast;
        this.prefix = prefix;
    }

    public InetAddress getAddress() {
        return address;
    }

    public InetAddress getBroadcast() {
        return broadcast;
    }

    public short getNetworkPrefixLength() {
        return prefix;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof InterfaceAddress a
                && Objects.equals(a.address, address)
                && Objects.equals(a.broadcast, broadcast)
                && a.prefix == prefix;
    }

    @Override
    public int hashCode() {
        return Objects.hash(address, broadcast, prefix);
    }

    @Override
    public String toString() {
        return address + "/" + prefix + " [" + broadcast + "]";
    }
}
