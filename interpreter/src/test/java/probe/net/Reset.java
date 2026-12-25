package probe.net;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import nz.rd.determino.guest.Wire;

/** A request is written; then the connection may be reset. Does the server read it? */
public class Reset {
    public static Object run() throws Exception {
        try (ServerSocket server = new ServerSocket(7002); Socket c = new Socket("127.0.0.1", 7002); Socket s = server.accept()) {
            c.getOutputStream().write("hi".getBytes());
            boolean reset = Wire.mayReset();
            String out = reset ? "reset: " : "no reset: ";
            try {
                out += "server read " + new String(s.getInputStream().readNBytes(2));
            } catch (IOException e) {
                out += "server's read fails (" + e.getMessage() + ")";
            }
            try {
                c.getOutputStream().write('!');
                out += ", client's next write succeeds";
            } catch (IOException e) {
                out += ", client's next write fails (" + e.getMessage() + ")";
            }
            return out;
        }
    }
}
