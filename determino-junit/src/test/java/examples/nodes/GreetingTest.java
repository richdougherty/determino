package examples.nodes;

// doc:begin world-junit
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.ServerSocket;
import java.net.Socket;
import nz.rd.determino.Cluster;
import nz.rd.determino.Edition;
import nz.rd.determino.Guest;
import nz.rd.determino.junit.Determino;
import org.junit.jupiter.api.Test;

class GreetingTest {
    public static class Server {
        public static void serve() throws Exception {
            try (ServerSocket listening = new ServerSocket(9000)) {
                Guest.send("harness", "up"); // To the test code, which receives it.
                while (true) {
                    try (Socket s = listening.accept()) {
                        s.getOutputStream().write("hello".getBytes());
                    }
                }
            }
        }
    }

    public static class Client {
        public static void greet() throws Exception {
            try (Socket s = new Socket("server", 9000)) { // A node's host has the node's name, unless you give another.
                Guest.send("harness", new String(s.getInputStream().readNBytes(5)));
            }
        }
    }

    @Test
    void theClientReadsTheWholeGreeting() {
        Cluster cluster = Cluster.of(GreetingTest.class)
                .edition(Edition.E2026_12_TYPICAL)
                .node("server", Server.class.getName(), "serve")
                .node("client", Client.class.getName(), "greet");
        Determino.check(cluster, Determino.Runs.usual().explore(1), h -> {
            h.start("server");
            assertEquals("up", h.receive());
            h.start("client");
            assertEquals("hello", h.receive());
        });
    }
}
// doc:end world-junit
