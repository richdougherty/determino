import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.channels.DatagramChannel;
import jdk.net.ExtendedSocketOptions;

/** Whether datagrams may be cut up, and that it's kept apart from how far those to a group go; and what of a kind of service is kept. */
public class Uncut {
    public static void main(String[] args) throws Exception {
        try (var c = DatagramChannel.open(StandardProtocolFamily.INET)) {
            for (boolean b : new boolean[] {true, false}) {
                c.setOption(ExtendedSocketOptions.IP_DONTFRAGMENT, b);
                System.out.println(c.getOption(ExtendedSocketOptions.IP_DONTFRAGMENT) + " "
                    + c.getOption(StandardSocketOptions.IP_MULTICAST_TTL));
            }
        }
    }
}
