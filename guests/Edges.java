import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
/** What Linux says at the edges: sizes and places that no file has, names that are taken or not there, rights. */
public class Edges {
    interface Does { Object it() throws Throwable; }
    static void tries(String what, Does d) { String s; try { s = "" + d.it(); } catch (Throwable t) { s = t.toString(); if (s.length() > 300) s = s.substring(0, 40) + ".." + s.substring(s.length() - 20); } System.out.println(what + ": " + s); }
    static RandomAccessFile file(String n) throws IOException { return new RandomAccessFile("/tmp/edges/" + n, "rw"); }
    public static void main(String[] a) throws Throwable {
        Path d = Path.of("/tmp/edges"); Files.createDirectories(d);
        tries("setLength(-1)", () -> { try (var f = file("a")) { f.setLength(-1); return f.length(); } });
        tries("setLength(max)", () -> { try (var f = file("a")) { f.setLength(Long.MAX_VALUE); return f.length(); } });
        tries("setLength(1<<45)", () -> { try (var f = file("a")) { f.setLength(1L << 45); return f.length(); } });
        tries("write at max", () -> { try (var f = file("b")) { f.seek(Long.MAX_VALUE); f.write(1); return f.length(); } });
        tries("write at 1<<45", () -> { try (var f = file("b")) { f.seek(1L << 45); f.write(1); return f.length(); } });
        tries("channel write at max", () -> { try (var c = file("b").getChannel()) { return c.write(ByteBuffer.wrap(new byte[1]), Long.MAX_VALUE); } });
        tries("read at max", () -> { try (var c = file("b").getChannel()) { return c.read(ByteBuffer.allocate(1), Long.MAX_VALUE); } });
        for (String from : new String[] {"none", "0.0.0.0:0", "0.0.0.0:5000", "127.0.0.1:0", "127.0.0.1:5000"})
            tries("disconnected, bound to " + from, () -> { try (var c = DatagramChannel.open(StandardProtocolFamily.INET)) {
                int colon = from.indexOf(':');
                if (colon > 0) c.bind(new InetSocketAddress(from.substring(0, colon), Integer.parseInt(from.substring(colon + 1))));
                var before = (InetSocketAddress) c.getLocalAddress();
                c.connect(new InetSocketAddress("127.0.0.1", 5001)); var with = (InetSocketAddress) c.getLocalAddress();
                c.disconnect(); var after = (InetSocketAddress) c.getLocalAddress();
                return (before == null ? "null" : before.getAddress()) + " " + with.getAddress() + " " + (after == null ? "null" : after.getAddress() + " " + (after.getPort() == with.getPort())); } });
        tries("mkdir /", () -> Files.createDirectory(Path.of("/")));
        tries("mkdir there", () -> Files.createDirectory(d));
        tries("long path", () -> Files.exists(Path.of("/" + "a/".repeat(2100))) + " " + Files.size(Path.of("/" + "./".repeat(2100))));
        tries("unix file", () -> { Path p = d.resolve("s"); try (var c = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) { c.bind(UnixDomainSocketAddress.of(p)); return Files.newInputStream(p); } finally { Files.deleteIfExists(p); } });
        tries("lock(0, 0)", () -> { try (var c = file("c").getChannel()) { var l = c.lock(0, 0, false); return l.toString().replaceAll("@[0-9a-f]+", ""); } });
        tries("lock(0, 0) and another", () -> { try (var c = file("c").getChannel()) { c.lock(0, 0, false); return c.tryLock(5, 5, false) != null; } });
        tries("file/.", () -> { Files.writeString(d.resolve("f"), "x"); return new File("/tmp/edges/f/.").exists() + " " + new File("/tmp/edges/f/..").exists() + " " + new File("/tmp/edges/f/").exists(); });
        tries("nio file/..", () -> Files.size(d.resolve("f/../f")));
        Path shut = d.resolve("shut"), dark = d.resolve("dark");
        for (Path p : new Path[] {shut, dark}) { Files.createDirectory(p); Files.writeString(p.resolve("f"), "x"); Files.createDirectory(p.resolve("d")); }
        rights(shut, "r-xr-xr-x"); rights(dark, "rw-rw-rw-");
        for (Path p : new Path[] {shut, dark}) {
            tries("mkdir there", () -> Files.createDirectory(p.resolve("d")));
            tries("mkdirs there", () -> Files.createDirectories(p.resolve("d")));
            tries("mkdir new", () -> Files.createDirectory(p.resolve("n")));
            tries("link there", () -> Files.createSymbolicLink(p.resolve("f"), Path.of("x")));
            tries("hard link there", () -> Files.createLink(p.resolve("f"), p.resolve("f")));
            tries("new file there", () -> Files.createFile(p.resolve("f")));
            tries("new file", () -> Files.createFile(p.resolve("n")));
            tries("delete none", () -> Files.deleteIfExists(p.resolve("n")));
            tries("delete", () -> Files.deleteIfExists(p.resolve("f")));
            tries("move none", () -> Files.move(p.resolve("n"), p.resolve("m")));
            tries("move", () -> Files.move(p.resolve("f"), p.resolve("m")));
            tries("move in", () -> Files.move(d.resolve("f"), p.resolve("m")));
            tries("read", () -> Files.readString(p.resolve("f")));
            tries("read below", () -> Files.exists(p.resolve("d/x")) + " " + Files.size(p.resolve("d/..")));
            tries("exists", () -> p.resolve("f").toFile().exists() + " " + p.resolve("n").toFile().exists());
            tries("list", () -> Arrays.toString(p.toFile().list().length == 2 ? new Object[] {2} : new Object[0]));
        }
        for (Path p : new Path[] {shut, dark}) { rights(p, "rwxr-xr-x"); Files.delete(p.resolve("d")); Files.delete(p.resolve("f")); Files.delete(p); }
        tries("cut", () -> { Path p = d.resolve("a"); Files.write(p, new byte[0]); Files.setLastModifiedTime(p, FileTime.fromMillis(1000)); Files.write(p, new byte[0]); return Files.getLastModifiedTime(p).toMillis() > 1000; });
        tries("same length", () -> { Path p = d.resolve("a"); Files.setLastModifiedTime(p, FileTime.fromMillis(1000)); try (var f = file("a")) { f.setLength(0); } return Files.getLastModifiedTime(p).toMillis() > 1000; });
        Pipe.open().source().close();
        var open = new ArrayList<Closeable>();
        tries("too many", () -> { while (true) open.add(new FileInputStream("/tmp/edges/a")); });
        open.remove(0).close();
        tries("a pipe with one number left", Pipe::open);
        tries("a file then", () -> { open.add(new FileInputStream("/tmp/edges/a")); return "opened"; });
        for (var o : open) o.close();
        for (String n : new String[] {"a", "b", "c", "f"}) Files.deleteIfExists(d.resolve(n));
        Files.delete(d);
    }
    static void rights(Path p, String r) throws IOException { Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(r)); }
}
