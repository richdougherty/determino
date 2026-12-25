package probe.net;

import java.io.IOException;
import java.net.Socket;

/** A connect to a port nobody listens on: the exception and its words (mac-windows.md section 2, row "nobody listens"). */
public class NobodyListens {
    public static Object run() {
        try (Socket c = new Socket("127.0.0.1", 7015)) {
            return "connected";
        } catch (IOException e) {
            return e.getClass().getSimpleName() + " " + e.getMessage();
        }
    }
}
