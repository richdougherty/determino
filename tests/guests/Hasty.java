import java.io.FileInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.locks.LockSupport;

/** Goes well nearly always: it takes for granted what Java doesn't promise. */
public class Hasty {
    static volatile boolean ready;
    static int plain;

    public static void main(String[] args) throws Exception {
        try (ServerSocket s = new ServerSocket(0); Socket out = new Socket(InetAddress.getLoopbackAddress(), s.getLocalPort());
             Socket in = s.accept()) {
            out.getOutputStream().write("all of it".getBytes());
            byte[] all = new byte[100];
            System.out.println("one read: " + new String(all, 0, in.getInputStream().read(all)));
        }
        Thread main = Thread.currentThread();
        new Thread(() -> {
            ready = true;
            LockSupport.unpark(main);
        }).start();
        LockSupport.park();
        System.out.println("one park: " + ready);
        Thread[] both = new Thread[2];
        for (int i = 0; i < 2; i++) (both[i] = new Thread(() -> { for (int n = 0; n < 50; n++) plain++; })).start();
        for (Thread t : both) t.join();
        System.out.println("two threads: " + plain);
    }
}
