import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/** How long a client waits for a server on another machine, in milliseconds. */
class RoundTrip {
    static final int PATIENCE = 90;

    static long since(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    public static void main(String[] args) throws IOException {
        if (args[0].equals("server")) {
            try (ServerSocket listener = new ServerSocket(7000); DatagramSocket datagrams = new DatagramSocket(7001)) {
                System.out.println("ready");
                DatagramPacket packet = new DatagramPacket(new byte[10], 10);
                datagrams.receive(packet);
                datagrams.send(packet);
                listener.setSoTimeout(10_000);
                try (Socket s = listener.accept()) {
                    s.getOutputStream().write(s.getInputStream().read());
                    System.out.println("the client's end: " + s.getInputStream().read());
                } catch (SocketTimeoutException e) {
                    System.out.println("nobody came");
                }
            }
            return;
        }
        InetAddress server = InetAddress.getByName("server");
        try (DatagramSocket datagrams = new DatagramSocket()) {
            long start = System.nanoTime();
            datagrams.send(new DatagramPacket(new byte[] {1}, 1, server, 7001));
            datagrams.receive(new DatagramPacket(new byte[10], 10));
            System.out.println("a datagram and its answer: " + since(start));
        }
        long start = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(server, 7000), Integer.parseInt(args[1]));
            System.out.println("connected: " + since(start));
            start = System.nanoTime();
            s.getOutputStream().write(5);
            s.setSoTimeout(PATIENCE);
            int answer;
            try {
                answer = s.getInputStream().read();
            } catch (SocketTimeoutException e) {
                System.out.println("no answer yet: " + since(start));
                answer = s.getInputStream().read();
            }
            System.out.println("answered " + answer + ": " + since(start));
        } catch (SocketTimeoutException e) {
            System.out.println(e.getMessage() + ": " + since(start));
        }
    }
}
