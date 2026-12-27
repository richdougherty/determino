// flags: ; seconds: 300
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;

/** Connects to addresses where nobody answers, all at the same time: what each one is told, and after how long. */
public class Unreached {
    interface Step { Object run() throws Exception; }

    static final List<Thread> all = new ArrayList<>();

    static void say(String what, Step s) {
        Thread t = new Thread(() -> {
            long start = System.nanoTime();
            String told;
            try { told = String.valueOf(s.run()); } catch (Throwable e) { told = e.getClass().getSimpleName() + " \"" + e.getMessage() + "\""; }
            double seconds = (System.nanoTime() - start) / 1e9;
            synchronized (all) { System.out.printf("%s: %s, after %.2f s%n", what, told, seconds); }
        });
        t.setDaemon(true); t.start(); all.add(t);
    }

    public static void main(String[] args) throws Exception {
        String[] addresses = {
                "192.0.2.1", // An address for documents, which nobody has.
                "240.0.0.1", "255.255.255.255", "224.0.0.1", "0.0.0.0", "0.1.2.3", "127.1.2.3", "169.254.1.2",
                "2001:db8::1", "::", "fe80::1", "ff02::1", "::1"};
        for (String a : addresses) {
            InetSocketAddress to = new InetSocketAddress(a, 9);
            say("SocketChannel to " + a, () -> { try (SocketChannel c = SocketChannel.open(to)) { return "connected"; } });
            say("DatagramChannel, connect and send to " + a, () -> { try (DatagramChannel c = DatagramChannel.open()) { c.connect(to); return "sent " + c.write(ByteBuffer.allocate(1)); } });
        }
        InetSocketAddress nobody = new InetSocketAddress("192.0.2.1", 9);
        say("Socket to 192.0.2.1", () -> { try (Socket s = new Socket()) { s.connect(nobody); return "connected"; } });
        say("Socket to 192.0.2.1, 2 s at most", () -> { try (Socket s = new Socket()) { s.connect(nobody, 2000); return "connected"; } });
        say("Socket by a name that nobody has", () -> { try (Socket s = new Socket("nobody.invalid", 9)) { return "connected"; } });
        long end = System.nanoTime() + 200_000_000_000L;
        for (Thread t : all) t.join(Math.max(1, (end - System.nanoTime()) / 1_000_000));
        synchronized (all) { System.out.println(all.stream().filter(Thread::isAlive).count() + " still wait after 200 s"); }
    }
}
