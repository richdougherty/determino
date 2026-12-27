import java.io.IOException;
import java.net.*;

/** One end shuts its input, and the other goes on writing: what each is told then. */
public class ShutInput {
    interface Does {
        Object it() throws Exception;
    }

    static void say(String what, Does does) throws Exception {
        try {
            System.out.println(what + ": " + does.it());
        } catch (IOException e) {
            System.out.println(what + ": " + e);
        }
    }

    public static void main(String[] args) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket writes = new Socket(server.getInetAddress(), server.getLocalPort()); Socket shuts = server.accept()) {
            shuts.setSoTimeout(100);
            writes.setSoTimeout(100);
            shuts.shutdownInput();
            for (int i = 1; i <= 2; i++) {
                say("write " + i, () -> {
                    writes.getOutputStream().write(new byte[100]);
                    return "ok";
                });
                Thread.sleep(100);
            }
            say("its read", () -> writes.getInputStream().read());
            say("the other's read", () -> shuts.getInputStream().read());
            say("the other's write", () -> {
                shuts.getOutputStream().write(1);
                return "ok";
            });
        }
    }
}
