import java.net.DatagramSocket;
import java.util.ArrayList;
import java.util.List;

/** Has so many sockets that nobody sends to, and works. */
public class Idle {
    public static void main(String[] args) throws Exception {
        List<DatagramSocket> open = new ArrayList<>();
        for (int n = Integer.parseInt(args[0]); n > 0; n--) open.add(new DatagramSocket());
        System.out.println("open");
        long sum = 0;
        for (int i = 0; i < 100_000; i++) sum += i;
        System.out.println(sum);
        open.forEach(DatagramSocket::close);
    }
}
