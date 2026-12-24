package examples;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import nz.rd.determino.Guest;

/** What a guest sees of its host's network interfaces (the sandbox's, see Network.Interfaces). */
public final class Interfaces {
    /** Each interface: name, up, loopback, MAC, addresses; or the exception listing them threw. */
    public static String describe() {
        try {
            List<String> out = new ArrayList<>();
            for (NetworkInterface i : java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String mac;
                try {
                    byte[] m = i.getHardwareAddress();
                    mac = m == null ? "none" : HexFormat.ofDelimiter(":").formatHex(m);
                } catch (java.net.SocketException e) {
                    mac = "threw";
                }
                List<String> addrs = new ArrayList<>();
                i.inetAddresses().forEach(a -> addrs.add(a.getHostAddress()));
                out.add(i.getName() + (i.isUp() ? " up" : " down") + (i.isLoopback() ? " loopback" : "") + " mac=" + mac + " " + addrs
                        + " /" + i.getInterfaceAddresses().get(0).getNetworkPrefixLength());
            }
            return String.join("; ", out);
        } catch (java.net.SocketException e) {
            return "SocketException: " + e.getMessage();
        }
    }

    /** describe() on two simulated hosts, and the lookups by name, index and address. */
    public static String twoHosts() throws Exception {
        String[] seen = new String[2];
        Thread a = new Thread(() -> {
            Guest.setHost("alpha");
            seen[0] = describe();
        });
        Thread b = new Thread(() -> {
            Guest.setHost("beta");
            seen[1] = describe();
        });
        a.start();
        b.start();
        a.join();
        b.join();
        NetworkInterface eth0 = NetworkInterface.getByName("eth0");
        boolean lookups = eth0 != null && eth0.equals(NetworkInterface.getByIndex(eth0.getIndex()))
                && eth0.equals(NetworkInterface.getByInetAddress(eth0.getInetAddresses().nextElement()))
                && NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress()).isLoopback()
                && NetworkInterface.getByName("wlan9") == null;
        return seen[0] + " | " + seen[1] + " | lookups=" + lookups;
    }
}
