package probe.net;

import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/** A read and an accept with a time limit and nothing to come: each gives up when its time, on the run's clock, is over. */
public class Timeout {
    public static Object run() throws Exception {
        try (ServerSocket server = new ServerSocket(7001); Socket c = new Socket("127.0.0.1", 7001); Socket s = server.accept()) {
            String out = "";
            s.setSoTimeout(300);
            long t0 = System.nanoTime();
            try {
                out += s.getInputStream().read();
            } catch (SocketTimeoutException e) {
                out += "read: " + e.getMessage() + " after " + (System.nanoTime() - t0) / 1_000_000 + " ms";
            }
            c.getOutputStream().write('x');
            out += ", then read " + (char) s.getInputStream().read();
            server.setSoTimeout(200);
            long t1 = System.nanoTime();
            try {
                server.accept();
            } catch (SocketTimeoutException e) {
                out += ", accept: " + e.getMessage() + " after " + (System.nanoTime() - t1) / 1_000_000 + " ms";
            }
            return out;
        }
    }
}
