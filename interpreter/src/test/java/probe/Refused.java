package probe;

import java.net.Socket;

/** Nobody listens: the connection is refused. */
public class Refused {
    public static Object run() {
        try (Socket c = new Socket("127.0.0.1", 7778)) {
            return "connected";
        } catch (Exception e) {
            return e.getClass().getName();
        }
    }
}
