package probe.net;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * A listener with a backlog of 2 that does not accept, and five connects one after the other: how many are connected
 * after a second, and what becomes of the rest once the listener accepts? (mac-windows.md section 2, rows "backlog n"
 * and "connects beyond it"; linux-sockets.md "Connecting and accepting".)
 */
public class Backlog {
    static volatile int connected;
    static volatile String refused = "";

    public static Object run() throws Exception {
        try (ServerSocket server = new ServerSocket(7014, 2)) {
            Socket[] sockets = new Socket[5];
            Thread connector = new Thread(() -> {
                for (int i = 0; i < sockets.length; i++) {
                    try {
                        sockets[i] = new Socket("127.0.0.1", 7014);
                        connected++;
                    } catch (IOException e) {
                        refused += (refused.isEmpty() ? "" : ", ") + e.getClass().getSimpleName() + " " + e.getMessage();
                    }
                }
            });
            connector.start();
            Thread.sleep(1000);
            String out = "connected while nobody accepts: " + connected;
            for (int i = connected; i < sockets.length && refused.isEmpty(); i = connected) {
                server.accept().close();
                Thread.sleep(1000);
            }
            connector.join();
            return out + ", in the end: " + connected + (refused.isEmpty() ? "" : ", refused: " + refused);
        }
    }
}
