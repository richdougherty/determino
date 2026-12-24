package examples.machine;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Names that don't resolve and hosts that don't answer: a name under {@code invalid} (which RFC 6761 reserves so
 * that it never resolves), and an address in 240.0.0.0/4 (reserved, which no host has). On a JVM the first is
 * refused by the resolver and the second drops SYNs; the run does the same, where before every name resolved and
 * every closed port refused at once.
 */
public class NamesThatFail {
    interface Attempt { Object run() throws Exception; }

    static String attempt(String what, Attempt a) {
        try {
            return what + " -> " + a.run();
        } catch (Throwable t) {
            return what + " -> " + t;
        }
    }

    public static void main(String[] args) {
        System.out.println(attempt("getByName", () -> InetAddress.getByName("no.such.host.invalid")));
        System.out.println(attempt("getAllByName", () -> InetAddress.getAllByName("no.such.host.invalid").length));
        System.out.println(attempt("resolves", () -> InetAddress.getByName("db.example")));
        System.out.println(attempt("socket address", () -> new InetSocketAddress("no.such.host.invalid", 80)));
        System.out.println(attempt("connect", () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("no.such.host.invalid", 80), 1000);
            }
            return "connected";
        }));
        System.out.println(attempt("constructor", () -> {
            try (Socket s = new Socket("no.such.host.invalid", 80)) {
                return "connected " + s;
            }
        }));
        System.out.println(attempt("with a timeout", () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("240.0.0.1", 80), 3000);
            }
            return "connected";
        }));
        long started = System.currentTimeMillis();
        System.out.println(attempt("no timeout", () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("255.255.255.255", 80));
            }
            return "connected";
        }));
        System.out.println("waited " + (System.currentTimeMillis() - started) + " ms");
    }
}
