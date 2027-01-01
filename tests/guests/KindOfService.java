import java.net.DatagramSocket;
import java.net.Socket;

/** What is kept of the kind of service that a socket asks for. */
public class KindOfService {
    public static void main(String[] args) throws Exception {
        try (var tcp = new Socket(); var udp = new DatagramSocket()) {
            for (int asked : new int[] {0xff, 1, 0x10}) {
                tcp.setTrafficClass(asked);
                udp.setTrafficClass(asked);
                System.out.println(asked + ": " + tcp.getTrafficClass() + " " + udp.getTrafficClass());
            }
        }
    }
}
