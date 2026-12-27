import java.io.File;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;

/** Small things that a Mac does in another way than Linux: what leads where, and how much there may be. */
public class Limited {
    interface Does {
        Object get() throws Exception;
    }

    static void say(String what, Does d) {
        Object answer;
        try {
            answer = d.get();
        } catch (Exception e) {
            answer = e.getClass().getSimpleName() + " " + e.getMessage();
        }
        System.out.println(what + ": " + answer);
    }

    public static void main(String[] args) throws Exception {
        Path d = Files.createDirectories(Path.of("/tmp/limited"));
        Path f = Files.writeString(d.resolve("f"), "f");
        say("a path without links", () -> new File("/tmp/limited/f").getCanonicalPath() + " " + f.toRealPath());
        say("of what isn't there", () -> new File("/var/none").getCanonicalPath());
        Path l = Files.createSymbolicLink(d.resolve("l"), f);
        say("a link's mode", () -> Files.getAttribute(l, "unix:mode", LinkOption.NOFOLLOW_LINKS));
        File none = new File("/tmp/limited/none");
        say("a disk's room", () -> f.toFile().getTotalSpace() >= f.toFile().getFreeSpace());
        say("and by a file that isn't there", () -> none.getTotalSpace() + " " + none.getFreeSpace());

        InetAddress here = InetAddress.getLoopbackAddress();
        say("to port 0", () -> {
            try (Socket s = new Socket(here, 0)) {
                return s.getPort();
            }
        });
        for (int size : new int[] {1, 1000, 5000, 1 << 24}) {
            say("room for " + size, () -> {
                try (Socket s = new Socket()) {
                    s.setReceiveBufferSize(size);
                    s.setSendBufferSize(size);
                    return s.getReceiveBufferSize() + " " + s.getSendBufferSize();
                }
            });
        }
        say("a listener's", () -> {
            try (ServerSocket s = new ServerSocket(0, 1, here)) {
                return s.getReceiveBufferSize();
            }
        });
        for (int length : new int[] {102, 103, 106, 107}) {
            Path p = Path.of("/tmp/limited/" + "p".repeat(length - 13));
            say("a socket's path of " + length, () -> {
                try (var s = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
                    s.bind(UnixDomainSocketAddress.of(p));
                    return Files.deleteIfExists(p);
                }
            });
        }
        say("to a file", () -> SocketChannel.open(UnixDomainSocketAddress.of(f)));
        for (Path p : new Path[] {l, f, d}) {
            Files.delete(p);
        }
    }
}
