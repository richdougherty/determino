package examples.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import nz.rd.determino.Guest;

/** A line echo service and its clients, over java.net sockets, as nodes. */
public final class EchoNodes {
    private EchoNodes() {}

    /** Echoes lines ("lines"), or reads a message with one read and echoes what that read got ("oneread"). */
    public static void server(String mode) throws IOException {
        ServerSocket ss = new ServerSocket(7000);
        Guest.send("harness", "listening on " + ss.getLocalPort());
        while (true) {
            Socket s = ss.accept();
            Thread t = new Thread(() -> {
                try (s) {
                    if (mode.equals("oneread")) {
                        byte[] buf = new byte[64];
                        int n = s.getInputStream().read(buf); // The bug: one read is a message.
                        s.getOutputStream().write(("got " + new String(buf, 0, n, StandardCharsets.UTF_8) + "\n").getBytes(StandardCharsets.UTF_8));
                    } else {
                        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                        PrintWriter out = new PrintWriter(s.getOutputStream(), true);
                        for (String line; (line = in.readLine()) != null; ) {
                            out.println("echo " + line);
                        }
                    }
                } catch (IOException e) {
                    // The connection went.
                }
            });
            t.start();
        }
    }

    /** Connects to {@code host}:7000 and does {@code what}; tells the harness how it went. */
    public static void client(String host, String what) {
        String result;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, what.equals("refused") ? 7001 : 7000));
            s.setSoTimeout(1000);
            OutputStream out = s.getOutputStream();
            InputStream raw = s.getInputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(raw, StandardCharsets.UTF_8));
            switch (what) {
                case "echo" -> {
                    out.write("a\nb\n".getBytes(StandardCharsets.UTF_8));
                    result = in.readLine() + "," + in.readLine();
                }
                case "hello" -> {
                    out.write("hello".getBytes(StandardCharsets.UTF_8));
                    result = in.readLine();
                }
                case "wait" -> {
                    Guest.send("harness", "connected");
                    Guest.receive(); // The harness does something to the server, then says go.
                    out.write("a\n".getBytes(StandardCharsets.UTF_8));
                    String line = in.readLine();
                    result = line == null ? "end of stream" : line;
                }
                case "writes" -> {
                    Guest.send("harness", "connected");
                    Guest.receive(); // As for wait; then writes, a step apart, never reading.
                    for (String line : new String[] {"a\n", "b\n", "c\n"}) {
                        out.write(line.getBytes(StandardCharsets.UTF_8));
                        Thread.sleep(10);
                    }
                    result = "wrote all";
                }
                default -> result = "?";
            }
        } catch (SocketTimeoutException e) {
            result = "timed out";
        } catch (InterruptedException e) {
            result = "interrupted";
        } catch (IOException e) {
            result = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        Guest.send("harness", result);
    }
}
