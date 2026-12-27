import java.io.*;
import java.net.*;

/** What another reads of a stream in which some bytes are urgent: each pair of brackets is one read. `!` stands before those. */
public class Urgent {
    static void one(String sent, boolean inline, boolean waits) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket from = new Socket(server.getInetAddress(), server.getLocalPort()); Socket to = server.accept()) {
            to.setOOBInline(inline);
            to.setSoTimeout(200);
            from.setTcpNoDelay(true);
            for (int i = 0; i < sent.length(); i++) {
                if (sent.charAt(i) == '!') {
                    from.sendUrgentData(sent.charAt(++i));
                } else {
                    from.getOutputStream().write(sent.charAt(i));
                }
                Thread.sleep(20);
            }
            StringBuilder got = new StringBuilder();
            InputStream in = to.getInputStream();
            byte[] some = new byte[10];
            if (waits) {
                got.append(" available ").append(in.available());
            } else {
                from.shutdownOutput();
            }
            try {
                for (int n; (n = in.read(some)) >= 0;) {
                    got.append(" [").append(new String(some, 0, n, "ISO-8859-1")).append(']');
                }
                got.append(" end");
            } catch (SocketTimeoutException e) {
                got.append(" no more");
            }
            System.out.println((inline ? "in line " : "") + sent + ":" + got);
        }
    }

    static void sends(String what, boolean resets) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket from = new Socket(server.getInetAddress(), server.getLocalPort()); Socket to = server.accept()) {
            if (resets) to.setSoLinger(true, 0);
            to.close();
            Thread.sleep(100);
            for (int i = 0; i < 2; i++) {
                try {
                    from.sendUrgentData(1);
                    System.out.println(what + ": sent");
                } catch (IOException e) {
                    System.out.println(what + ": " + e.getMessage());
                }
                Thread.sleep(100);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        for (boolean inline : new boolean[] {false, true}) {
            for (String sent : new String[] {"a!Ab", "a!A!Bc", "a!Ab!Bc", "!A", "!Ab", "!A!B", "!A!B!C", "ab!A"}) {
                one(sent, inline, true);
                one(sent, inline, false);
            }
        }
        sends("the other has closed", false);
        sends("the other has reset", true);
    }
}
