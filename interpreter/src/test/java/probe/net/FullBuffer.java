package probe.net;

import java.net.ServerSocket;
import java.net.Socket;

/**
 * A writer sends more than the connection's queue holds (run with -Dinterp.net.queue=8) to a peer that reads only
 * when {@code reads}: the write returns only if the peer reads; otherwise the writer waits for ever.
 */
public class FullBuffer {
    static boolean reads = true;

    public static Object run() throws Exception {
        try (ServerSocket server = new ServerSocket(7003); Socket c = new Socket("127.0.0.1", 7003); Socket s = server.accept()) {
            int[] got = new int[1];
            Thread reader = new Thread(() -> {
                try {
                    if (reads) {
                        got[0] = s.getInputStream().readNBytes(20).length;
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            reader.start();
            c.getOutputStream().write(new byte[20]);
            reader.join();
            return "wrote 20, peer read " + got[0];
        }
    }
}
