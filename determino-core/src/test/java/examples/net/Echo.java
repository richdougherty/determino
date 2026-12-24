package examples.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * A line echo server and its client, over blocking sockets. The classic mistake: one
 * {@code read} is taken to be one message. TCP is a byte stream; a read may return part of it.
 */
public final class Echo {
    private Echo() {}

    public enum Bug {
        NONE,
        /** The server reads once and echoes whatever that returned. */
        READ_ONCE
    }

    public static String scenario(String bug) throws Exception {
        Bug b = Bug.valueOf(bug);
        ServerSocket server = new ServerSocket(0);
        int port = server.getLocalPort();
        Thread serving = new Thread(() -> {
            try (Socket s = server.accept()) {
                String line = b == Bug.READ_ONCE ? readOnce(s.getInputStream()) : readLine(s.getInputStream());
                s.getOutputStream().write(("echo " + line + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, "server");
        serving.start();
        try (Socket client = new Socket("localhost", port)) {
            OutputStream out = client.getOutputStream();
            out.write("hello, world\n".getBytes(StandardCharsets.UTF_8));
            String reply = readLine(client.getInputStream());
            serving.join();
            server.close();
            return reply;
        }
    }

    static String readOnce(InputStream in) throws IOException {
        byte[] buf = new byte[64];
        int n = in.read(buf);
        String s = new String(buf, 0, Math.max(n, 0), StandardCharsets.UTF_8);
        return s.endsWith("\n") ? s.substring(0, s.length() - 1) : s;
    }

    static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[64];
        for (;;) {
            int n = in.read(buf);
            if (n < 0) {
                return sb.toString();
            }
            sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            int nl = sb.indexOf("\n");
            if (nl >= 0) {
                return sb.substring(0, nl);
            }
        }
    }
}
