import java.net.*;
import java.util.*;

/** What a machine says of its interfaces and their addresses. */
public class OwnAddresses {
    public static void main(String[] args) throws Exception {
        for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            System.out.println(i.getName() + " " + i.inetAddresses().map(InetAddress::getHostAddress).toList());
        }
        System.out.println(NetworkInterface.getByInetAddress(InetAddress.getByName("fd00::9")));
    }
}
