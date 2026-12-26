import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Runs on two machines, `m0` and `m1`, and finds out by its name which it is on. */
public class Machines {
    static final int PORT = 7000;

    static String said(IOException e) {
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    public static void main(String[] args) throws Exception {
        InetAddress here = InetAddress.getLocalHost(), there = InetAddress.getByName(
                here.getHostName().equals("m0") ? "m1" : "m0");
        boolean serves = here.getHostName().equals("m0");
        switch (args[0]) {
            // One asks, the other answers and goes on.
            case "stream" -> {
                if (serves) {
                    try (ServerSocket server = new ServerSocket(PORT); Socket s = server.accept()) {
                        System.out.println(here + " heard " + s.getInputStream().read() + " from "
                                + s.getInetAddress().getHostName());
                        s.getOutputStream().write(2);
                    }
                } else {
                    try (Socket s = new Socket(there, PORT)) {
                        s.getOutputStream().write(1);
                        System.out.println("answer " + s.getInputStream().read());
                    } catch (IOException e) {
                        System.out.println(said(e));
                    }
                }
            }
            case "datagram" -> {
                try (DatagramSocket s = new DatagramSocket(PORT)) {
                    DatagramPacket p = new DatagramPacket(new byte[1], 1, new InetSocketAddress(there, PORT));
                    s.setSoTimeout(1000);
                    for (byte n = 1; !serves && n <= 2; n++) {
                        p.setData(new byte[] {n});
                        s.send(p);
                    }
                    while (serves) {
                        s.receive(p);
                        System.out.println("got " + p.getData()[0] + " from " + p.getAddress().getHostName());
                    }
                } catch (IOException e) {
                    System.out.println(said(e));
                }
            }
        }
    }
}
