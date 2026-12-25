package probe;

import java.net.ServerSocket;
import java.net.Socket;

/** A reader that takes one read for the whole message: a read may return fewer bytes than were sent. */
public class ShortRead {
    public static Object run() throws Exception {
        ServerSocket server = new ServerSocket(7779);
        Thread s = new Thread(() -> {
            try (Socket c = server.accept()) {
                c.getOutputStream().write("hello".getBytes());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        s.start();
        String got;
        try (Socket c = new Socket("127.0.0.1", 7779)) {
            byte[] b = new byte[5];
            int n = c.getInputStream().read(b);
            got = new String(b, 0, Math.max(n, 0));
        }
        s.join();
        server.close();
        return got;
    }
}
