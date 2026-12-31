import com.sun.nio.file.ExtendedOpenOption;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.TreeSet;

/** A SecureDirectoryStream finds its files also when the directory has got another name. And users by their names. */
public class SecureFiles {
    interface Try {
        Object get() throws Exception;
    }

    static void print(String what, Try t) {
        try {
            System.out.println(what + ": " + t.get());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    static SecureDirectoryStream<Path> open(Path directory) throws IOException {
        return (SecureDirectoryStream<Path>) Files.newDirectoryStream(directory);
    }

    static String read(SecureDirectoryStream<Path> in, String name) throws IOException {
        try (var channel = in.newByteChannel(Path.of(name), Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            var bytes = ByteBuffer.allocate(20);
            int n = channel.read(bytes);
            return new String(bytes.array(), 0, n);
        }
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("secure");
        Path first = Files.createDirectory(base.resolve("first"));
        Files.writeString(first.resolve("a"), "of the first");
        Files.createDirectory(first.resolve("sub"));
        Files.writeString(first.resolve("sub/b"), "below");
        Files.createSymbolicLink(first.resolve("link"), Path.of("a"));

        var stream = open(first);
        Files.move(first, base.resolve("moved"));
        Files.createDirectory(first);
        Files.writeString(first.resolve("a"), "of another");
        print("read", () -> read(stream, "a"));
        print("a link", () -> read(stream, "link"));
        print("none", () -> read(stream, "none"));
        print("absolute", () -> read(stream, first.resolve("a").toString()));
        print("below", () -> {
            try (var sub = stream.newDirectoryStream(Path.of("sub"), LinkOption.NOFOLLOW_LINKS)) {
                var names = new TreeSet<String>();
                sub.forEach(p -> names.add(p.getFileName().toString()));
                return names + " " + read(sub, "b");
            }
        });
        print("not a directory", () -> stream.newDirectoryStream(Path.of("a")));
        print("full", () -> {
            stream.deleteDirectory(Path.of("sub"));
            return "gone";
        });
        print("move", () -> {
            try (var to = open(base)) {
                stream.move(Path.of("sub/b"), to, Path.of("b"));
            }
            stream.deleteDirectory(Path.of("sub"));
            return Files.readString(base.resolve("b")) + " " + Files.exists(base.resolve("moved/sub"));
        });
        print("attributes", () -> {
            var view = stream.getFileAttributeView(Path.of("a"), PosixFileAttributeView.class);
            view.setTimes(FileTime.fromMillis(5000), FileTime.fromMillis(5000), null);
            view.setPermissions(PosixFilePermissions.fromString("rw-r-----"));
            var of = view.readAttributes();
            return PosixFilePermissions.toString(of.permissions()) + " " + of.lastModifiedTime() + " " + of.size();
        });
        print("of the link", () -> {
            var view = stream.getFileAttributeView(Path.of("link"), BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            return view.readAttributes().isSymbolicLink();
        });
        print("its own", () -> stream.getFileAttributeView(BasicFileAttributeView.class).readAttributes().isDirectory());
        print("delete", () -> {
            stream.deleteFile(Path.of("a"));
            return Files.exists(base.resolve("moved/a")) + " " + Files.exists(first.resolve("a"));
        });
        print("again", () -> {
            stream.deleteFile(Path.of("a"));
            return "gone";
        });
        stream.close();
        print("closed", () -> read(stream, "link"));

        var users = base.getFileSystem().getUserPrincipalLookupService();
        print("user", () -> users.lookupPrincipalByName("root"));
        print("group", () -> users.lookupPrincipalByGroupName("root"));
        print("number", () -> users.lookupPrincipalByName("4711"));
        print("nobody", () -> users.lookupPrincipalByName("no-such-user"));
        print("no group", () -> users.lookupPrincipalByGroupName("no-such-group"));

        print("direct", () -> {
            Path file = Files.write(base.resolve("direct"), new byte[8192]);
            try (var channel = FileChannel.open(file, StandardOpenOption.READ, ExtendedOpenOption.DIRECT)) {
                int block = (int) Files.getFileStore(file).getBlockSize();
                return channel.read(ByteBuffer.allocateDirect(2 * block).alignedSlice(block).limit(block)) == block;
            }
        });
        print("not aligned", () -> {
            try (var channel = FileChannel.open(base.resolve("direct"), StandardOpenOption.READ, ExtendedOpenOption.DIRECT)) {
                return channel.read(ByteBuffer.allocate(10));
            }
        });
        print("inherited", System::inheritedChannel);
    }
}
