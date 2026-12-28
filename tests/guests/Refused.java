import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import static java.nio.file.StandardOpenOption.*;

/** One thing asked of the system, and what comes of it. */
public class Refused {
    interface Asks { Object ask() throws Exception; }

    static final Path FILE = Path.of("/tmp/refused");

    static Object asks(String what) throws Exception {
        ByteBuffer ten = ByteBuffer.wrap("0123456789".getBytes());
        switch (what) {
            case "stream" -> {
                try (var out = new FileOutputStream(FILE.toFile())) { out.write(ten.array()); }
                return Files.size(FILE);
            }
            case "channel" -> {
                try (var c = FileChannel.open(FILE, CREATE, WRITE)) { return c.write(ten) + " of 10"; }
            }
            case "force" -> {
                try (var c = FileChannel.open(FILE, CREATE, WRITE)) { c.write(ten); c.force(true); return "safe"; }
            }
            case "read" -> {
                Files.writeString(FILE, "0123456789");
                try (var in = new FileInputStream(FILE.toFile())) { return in.read(new byte[100]) + " bytes"; }
            }
            case "string" -> { Files.writeString(FILE, "0123456789"); return Files.readString(FILE); }
            case "size" -> {
                try (var f = new RandomAccessFile(FILE.toFile(), "rw")) { f.setLength(5); return f.length(); }
            }
            case "move" -> {
                Files.writeString(FILE, "x");
                Path to = Path.of("/tmp/moved");
                Files.move(FILE, to, StandardCopyOption.ATOMIC_MOVE);
                return Files.exists(FILE) + " " + Files.exists(to);
            }
            case "rename" -> {
                Files.writeString(FILE, "x");
                return FILE.toFile().renameTo(new File("/tmp/renamed"));
            }
            case "directory" -> { return Files.createDirectory(Path.of("/tmp/new")); }
            case "delete" -> { Files.writeString(FILE, "x"); Files.delete(FILE); return "gone"; }
            case "list" -> { try (var all = Files.list(Path.of("/tmp"))) { return all.count(); } }
            case "map" -> {
                Files.writeString(FILE, "x");
                try (var c = FileChannel.open(FILE, READ)) { return c.map(FileChannel.MapMode.READ_ONLY, 0, 1).get(0); }
            }
            case "lock" -> { try (var c = FileChannel.open(FILE, CREATE, WRITE)) { return c.lock().isValid(); } }
            case "name" -> { return InetAddress.getByName("m0") != null; }
            case "listen" -> { try (var s = new ServerSocket(80)) { return s.getLocalPort(); } }
            case "connect", "accept", "socket" -> {
                try (var s = new ServerSocket(81)) {
                    Thread client = new Thread(() -> say("client", () -> {
                        try (var c = new Socket(InetAddress.getLoopbackAddress(), 81)) {
                            c.getOutputStream().write(ten.array());
                            return "wrote";
                        }
                    }));
                    client.start();
                    if (what.equals("connect")) { client.join(); return "waited"; }
                    try (var c = s.accept()) { return new String(c.getInputStream().readAllBytes()); }
                }
            }
            case "launch" -> { return new ProcessBuilder("/bin/true").start() != null; }
            default -> throw new IllegalArgumentException(what);
        }
    }

    static void say(String who, Asks a) {
        try {
            System.out.println(who + ": " + a.ask());
        } catch (Exception e) {
            System.out.println(who + ": " + e);
        }
    }

    public static void main(String[] args) {
        say(args[0], () -> asks(args[0]));
        say("again", () -> asks(args[0]));
    }
}
