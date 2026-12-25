package probe.net;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The peer reads all it was sent and closes. Three writes to it, then a read: which succeed, and what are the others
 * told? (mac-windows.md section 2, rows "writes after the peer closed, it had read all" and "a read after those
 * failed writes"; linux-sockets.md "Writing after the peer has closed".)
 */
public class WriteAfterClose {
    public static Object run() throws Exception {
        try (ServerSocket server = new ServerSocket(7013); Socket c = new Socket("127.0.0.1", 7013)) {
            Socket s = server.accept();
            c.getOutputStream().write('?');
            s.getInputStream().read();
            s.close();
            String out = "";
            for (int i = 1; i <= 3; i++) {
                try {
                    c.getOutputStream().write('!');
                    out += "write " + i + " ok, ";
                } catch (IOException e) {
                    out += "write " + i + ": " + e.getClass().getSimpleName() + " " + e.getMessage() + ", ";
                }
            }
            try {
                out += "read: " + (c.getInputStream().read() < 0 ? "the end" : "a byte");
            } catch (IOException e) {
                out += "read: " + e.getClass().getSimpleName() + " " + e.getMessage();
            }
            return out;
        }
    }
}
