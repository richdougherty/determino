package examples.machine;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * What a JVM on Linux says of a name that doesn't resolve: the resolver's reason the first time, then the bare name
 * while the JDK's negative cache (10 s) holds the failure, whichever lookup made it. Runs on a JVM too, to compare.
 */
public class NameLookups {
    interface Attempt { Object run() throws Exception; }

    static void attempt(String what, Attempt a) {
        try {
            System.out.println(what + " -> " + a.run());
        } catch (Exception e) {
            System.out.println(what + " -> " + e);
        }
    }

    public static void main(String[] args) throws Exception {
        attempt("getAllByName", () -> InetAddress.getAllByName("first.invalid").length);
        attempt("getByName, cached", () -> InetAddress.getByName("first.invalid"));
        Thread.sleep(11_000);
        attempt("getByName, expired", () -> InetAddress.getByName("first.invalid"));
        attempt("constructor", () -> new Socket("second.invalid", 80));
        attempt("getByName after it", () -> InetAddress.getByName("second.invalid"));
        attempt("socket address", () -> new InetSocketAddress("third.invalid", 80));
        attempt("getAllByName after it", () -> InetAddress.getAllByName("third.invalid").length);
        attempt("unroutable", () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("240.0.0.1", 80));
            }
            return "connected";
        });
    }
}
