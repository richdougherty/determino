package probe;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/** A server echoes, upper-cased, what one client sends until it ends its output. */
public class Echo {
    public static Object run() throws Exception {
        ServerSocket server = new ServerSocket(7777);
        Thread s = new Thread(() -> {
            try (Socket c = server.accept()) {
                InputStream in = c.getInputStream();
                OutputStream out = c.getOutputStream();
                byte[] b = new byte[16];
                int n;
                while ((n = in.read(b)) > 0) {
                    for (int i = 0; i < n; i++) {
                        b[i] = (byte) Character.toUpperCase(b[i]);
                    }
                    out.write(b, 0, n);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        s.start();
        StringBuilder got = new StringBuilder();
        try (Socket c = new Socket("127.0.0.1", 7777)) {
            c.getOutputStream().write("hello".getBytes());
            c.shutdownOutput();
            InputStream in = c.getInputStream();
            byte[] b = new byte[16];
            int n;
            while ((n = in.read(b)) > 0) {
                got.append(new String(b, 0, n));
            }
        }
        s.join();
        server.close();
        return got.toString();
    }
}
