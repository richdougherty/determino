package examples.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * A client deposits into an account over the network, retrying when the call fails: a reset
 * connection, or no reply within its timeout. But a failed call may still have been applied (the
 * request got there, the reply didn't), so a blind retry deposits twice. The fix: an idempotency
 * key the server remembers.
 */
public final class Retries {
    private Retries() {}

    public enum Variant {
        /** Retry with the same request id; the server ignores ids it has applied. */
        IDEMPOTENT,
        /** Retry blindly: the server applies every request it gets. */
        NAIVE
    }

    public static String scenario(String variant) throws Exception {
        Variant v = Variant.valueOf(variant);
        ServerSocket server = new ServerSocket(0);
        int port = server.getLocalPort();
        int[] balance = new int[1];
        Set<String> applied = new HashSet<>();
        Thread serving = new Thread(() -> {
            for (;;) {
                try (Socket s = server.accept()) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    String line = in.readLine(); // "deposit <id> <amount>"
                    if (line == null) {
                        continue;
                    }
                    String[] parts = line.split(" ");
                    synchronized (balance) {
                        if (v == Variant.NAIVE || applied.add(parts[1])) {
                            balance[0] += Integer.parseInt(parts[2]);
                        }
                    }
                    s.getOutputStream().write("ok\n".getBytes(StandardCharsets.UTF_8));
                } catch (SocketException e) {
                    if (server.isClosed()) {
                        return;
                    }
                    // The connection failed: on to the next.
                } catch (IOException e) {
                    // On to the next.
                }
            }
        }, "server");
        serving.start();
        String result = "gave up";
        for (int attempt = 0; attempt < 3; attempt++) {
            try (Socket s = new Socket("localhost", port)) {
                s.setSoTimeout(20);
                OutputStream out = s.getOutputStream();
                out.write("deposit req-1 10\n".getBytes(StandardCharsets.UTF_8));
                String reply = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
                if ("ok".equals(reply)) {
                    result = "ok";
                    break;
                }
            } catch (SocketTimeoutException | SocketException e) {
                // Timed out or reset: try again.
            }
        }
        server.close();
        serving.join();
        synchronized (balance) {
            return result + ", balance=" + balance[0];
        }
    }
}
