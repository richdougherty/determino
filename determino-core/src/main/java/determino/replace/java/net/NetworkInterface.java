package determino.replace.java.net;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.stream.Stream;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * {@code java.net.NetworkInterface}, answered from the simulated host instead of the real machine's: {@code lo} and
 * {@code eth0} by default, or whatever the run's {@code NetworkInterfaces} preset says (no interfaces, loopback only, no MAC, a zero
 * MAC, the same MAC on every host, a MAC that can't be read, eth0 down). Each guest thread sees its own host's.
 */
public final class NetworkInterface {
    private final String name;
    private final int index;
    private final List<InetAddress> addresses;
    private final List<InterfaceAddress> bindings;
    private final byte[] mac;
    private final boolean loopback;
    private final boolean up;
    private final boolean macFails;

    private NetworkInterface(
            String name,
            int index,
            List<InetAddress> addresses,
            short prefix,
            byte[] mac,
            boolean loopback,
            boolean up,
            boolean macFails) {
        this.name = name;
        this.index = index;
        this.addresses = addresses;
        List<InterfaceAddress> b = new ArrayList<>();
        for (InetAddress a : addresses) {
            InetAddress broadcast = null;
            if (a instanceof Inet4Address && !loopback) {
                byte[] ip = a.getAddress();
                ip[3] = (byte) 255;
                try {
                    broadcast = InetAddress.getByAddress(ip);
                } catch (UnknownHostException e) {
                    throw new IllegalStateException(e);
                }
            }
            b.add(new InterfaceAddress(
                    a, broadcast, a instanceof Inet4Address ? prefix : (short) (loopback ? 128 : 64)));
        }
        this.bindings = b;
        this.mac = mac;
        this.loopback = loopback;
        this.up = up;
        this.macFails = macFails;
    }

    /** The current host's interfaces. */
    private static List<NetworkInterface> all() {
        String preset = SocketsRt.interfacesPreset();
        if (preset.equals("NONE")) {
            return List.of();
        }
        List<NetworkInterface> list = new ArrayList<>();
        try {
            list.add(new NetworkInterface(
                    "lo",
                    1,
                    List.of(
                            InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1}),
                            InetAddress.getByAddress("localhost", ipv6Loopback())),
                    (short) 8,
                    null,
                    true,
                    true,
                    false));
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        if (preset.equals("LOOPBACK_ONLY")) {
            return list;
        }
        String host = SocketsRt.currentHost();
        InetAddress address = host.equals("localhost") ? mainHostAddress() : SocketsRt.known(host);
        byte[] mac =
                switch (preset) {
                    case "NO_MAC" -> null;
                    case "ZERO_MAC" -> new byte[6];
                    case "SAME_MAC" -> new byte[] {0x02, 0x42, (byte) 0xac, 0x11, 0x00, 0x02};
                    default -> SocketsRt.hostMac(host);
                };
        list.add(new NetworkInterface(
                "eth0",
                2,
                List.of(address),
                (short) 24,
                mac,
                false,
                !preset.equals("DOWN"),
                preset.equals("MAC_FAILS")));
        return list;
    }

    private static byte[] ipv6Loopback() {
        byte[] b = new byte[16];
        b[15] = 1;
        return b;
    }

    /** The main host ("localhost") has an eth0 too, on the simulated network's 10.0.0.0/8. */
    private static InetAddress mainHostAddress() {
        try {
            return InetAddress.getByAddress(new byte[] {10, 0, 0, 2});
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<NetworkInterface> nonEmpty() throws SocketException {
        List<NetworkInterface> all = all();
        if (all.isEmpty()) {
            throw new SocketException("No network interfaces configured");
        }
        return all;
    }

    public static Enumeration<NetworkInterface> getNetworkInterfaces() throws SocketException {
        return Collections.enumeration(nonEmpty());
    }

    public static Stream<NetworkInterface> networkInterfaces() throws SocketException {
        return nonEmpty().stream();
    }

    public static NetworkInterface getByName(String name) throws SocketException {
        if (name == null) {
            throw new NullPointerException("name");
        }
        for (NetworkInterface i : all()) {
            if (i.name.equals(name)) {
                return i;
            }
        }
        return null;
    }

    public static NetworkInterface getByIndex(int index) throws SocketException {
        if (index < 0) {
            throw new IllegalArgumentException("Interface index can't be negative");
        }
        for (NetworkInterface i : all()) {
            if (i.index == index) {
                return i;
            }
        }
        return null;
    }

    public static NetworkInterface getByInetAddress(InetAddress address) throws SocketException {
        if (address == null) {
            throw new NullPointerException("address");
        }
        for (NetworkInterface i : all()) {
            for (InetAddress a : i.addresses) {
                if (java.util.Arrays.equals(a.getAddress(), address.getAddress())) {
                    return i;
                }
            }
        }
        return null;
    }

    public String getName() {
        return name;
    }

    public String getDisplayName() {
        return name;
    }

    public int getIndex() {
        return index;
    }

    public Enumeration<InetAddress> getInetAddresses() {
        return Collections.enumeration(addresses);
    }

    public Stream<InetAddress> inetAddresses() {
        return addresses.stream();
    }

    public List<InterfaceAddress> getInterfaceAddresses() {
        return new ArrayList<>(bindings);
    }

    public Enumeration<NetworkInterface> getSubInterfaces() {
        return Collections.emptyEnumeration();
    }

    public Stream<NetworkInterface> subInterfaces() {
        return Stream.empty();
    }

    public NetworkInterface getParent() {
        return null;
    }

    public boolean isUp() throws SocketException {
        return up;
    }

    public boolean isLoopback() throws SocketException {
        return loopback;
    }

    public boolean isPointToPoint() throws SocketException {
        return false;
    }

    public boolean supportsMulticast() throws SocketException {
        return !loopback;
    }

    public byte[] getHardwareAddress() throws SocketException {
        if (macFails) {
            throw new SocketException("No such device (getMacAddr0 failed)");
        }
        return mac == null ? null : mac.clone();
    }

    public int getMTU() throws SocketException {
        return loopback ? 65536 : 1500;
    }

    public boolean isVirtual() {
        return false;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof NetworkInterface other && other.name.equals(name) && other.addresses.equals(addresses);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    @Override
    public String toString() {
        return "name:" + name + " (" + name + ")";
    }
}
