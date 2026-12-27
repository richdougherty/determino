import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.List;

/** Starts itself in another directory, where all it names is meant from there. */
public class Relative {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            Path dir = Files.createTempDirectory("relative");
            Process p = new ProcessBuilder(ProcessHandle.current().info().command().get(), "-cp",
                new File(System.getProperty("java.class.path")).getAbsolutePath(), "Relative", "child")
                .directory(dir.toFile()).inheritIO().start();
            System.out.println(p.waitFor() + " " + List.of(dir.toFile().list()));
            return;
        }
        WatchService watches = FileSystems.getDefault().newWatchService();
        Path.of(".").register(watches, StandardWatchEventKinds.ENTRY_CREATE);
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of("socket"));
            for (var e : watches.take().pollEvents()) System.out.println(e.kind() + " " + e.context());
            try (var client = SocketChannel.open(UnixDomainSocketAddress.of("socket"))) {
                System.out.println(client.isConnected() + " " + Files.exists(Path.of("socket")));
            }
        }
    }
}
