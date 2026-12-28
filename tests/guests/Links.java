import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.stream.Stream;

/** Symbolic links: how they are followed, and what is done to a link itself. In the directory of the first argument. */
public class Links {
    interface Does {
        Object it() throws Exception;
    }

    static Path in;

    static void say(String what, Does does) {
        Object said;
        try {
            said = does.it();
        } catch (Exception e) {
            said = e;
        }
        System.out.println(what + ": " + String.valueOf(said).replace(in.toString(), "IN"));
    }

    static Path at(String name) {
        return in.resolve(name);
    }

    static Path link(String name, String to) throws IOException {
        return Files.createSymbolicLink(at(name), Path.of(to));
    }

    public static void main(String[] args) throws Exception {
        in = Path.of(args[0]).toRealPath();
        Files.createDirectories(at("d/e"));
        Files.writeString(at("d/f"), "here");
        link("one", "d/f");
        link("whole", at("d").toString());
        link("d/e/up", "../f");
        link("two", "one");
        link("nowhere", "missing/file");
        link("later", "d/later");
        link("round", "round");
        link("a", "b");
        link("b", "a");

        say("through one", () -> Files.readString(at("one")));
        say("through two", () -> Files.readString(at("two")));
        say("through a folder's", () -> Files.readString(at("whole/e/up")));
        say("up from a link", () -> Files.exists(at("whole/../d/f")));
        say("where", () -> Files.readSymbolicLink(at("one")) + " " + Files.readSymbolicLink(at("whole")));
        say("where no link", () -> Files.readSymbolicLink(at("d/f")));
        say("where nothing", () -> Files.readSymbolicLink(at("none")));
        say("is", () -> Files.isSymbolicLink(at("one")) + " " + Files.isSymbolicLink(at("d/f")));
        say("nowhere", () -> Files.exists(at("nowhere")) + " " + Files.exists(at("nowhere"), LinkOption.NOFOLLOW_LINKS));
        say("nowhere read", () -> Files.readString(at("nowhere")));
        say("round read", () -> Files.readString(at("round")));
        say("to and fro read", () -> Files.readString(at("a")));
        say("round exists", () -> Files.exists(at("round")) + " " + Files.isSymbolicLink(at("round")));
        say("itself", () -> {
            BasicFileAttributes a = Files.readAttributes(at("one"), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            BasicFileAttributes b = Files.readAttributes(at("one"), BasicFileAttributes.class);
            return a.isSymbolicLink() + " " + a.size() + " " + b.isSymbolicLink() + " " + b.size();
        });
        say("rights", () -> Files.getPosixFilePermissions(at("one"), LinkOption.NOFOLLOW_LINKS).size());
        say("real", () -> at("whole/e/up").toRealPath());
        say("real itself", () -> at("whole/e/up").toRealPath(LinkOption.NOFOLLOW_LINKS));
        say("canonical", () -> new File(in.toFile(), "whole/e/up").getCanonicalPath());
        say("canonical of what isn't there", () -> new File(in.toFile(), "whole/none/x").getCanonicalPath());
        say("canonical of nowhere", () -> new File(in.toFile(), "nowhere").getCanonicalPath());
        say("again", () -> link("one", "d"));
        say("a new file there", () -> Files.createFile(at("nowhere")));
        say("a new file through it", () -> Files.writeString(at("later"), "made").getFileName() + " " + Files.readString(at("d/later")));
        say("not through one", () -> FileChannel.open(at("one"), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        say("another name", () -> Files.isSymbolicLink(Files.createLink(at("name"), at("one"))));
        say("copy", () -> Files.isSymbolicLink(Files.copy(at("one"), at("copy"))));
        say("copy itself", () -> Files.readSymbolicLink(Files.copy(at("one"), at("copied"), LinkOption.NOFOLLOW_LINKS)));
        say("move", () -> Files.readSymbolicLink(Files.move(at("copied"), at("moved"))));
        say("move over", () -> {
            Files.move(at("d/later"), at("moved"), StandardCopyOption.REPLACE_EXISTING);
            return Files.isSymbolicLink(at("moved")) + " " + Files.readString(at("moved")) + " " + Files.readString(at("d/f"));
        });
        say("time", () -> {
            Files.setLastModifiedTime(at("one"), FileTime.fromMillis(5000));
            return Files.getLastModifiedTime(at("d/f")) + " " + Files.getLastModifiedTime(at("one"), LinkOption.NOFOLLOW_LINKS).equals(FileTime.fromMillis(5000));
        });
        say("same", () -> Files.isSameFile(at("two"), at("d/f")));
        say("list", () -> {
            try (Stream<Path> s = Files.list(at("whole"))) {
                return s.map(p -> p.getFileName().toString()).sorted().toList();
            }
        });
        say("walk", () -> {
            try (Stream<Path> s = Files.walk(in)) {
                return s.map(p -> in.relativize(p).toString()).sorted().toList();
            }
        });
        say("delete one", () -> {
            Files.delete(at("one"));
            return Files.exists(at("d/f")) + " " + Files.exists(at("two"));
        });
        say("delete a folder's", () -> new File(in.toFile(), "whole").delete() + " " + Files.isDirectory(at("d")));
        say("a folder there", () -> Files.createDirectory(at("round")));
    }
}
