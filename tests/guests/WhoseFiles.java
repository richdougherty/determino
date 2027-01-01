import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** Whose files are, and who may give them away. What it prints has no name or number of its own user. */
public class WhoseFiles {
    interface Act {
        Object does() throws Exception;
    }

    static void says(String what, Act a) {
        try {
            System.out.println(what + ": " + a.does());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    static Path f, link, folder;
    static int user, group;

    static String of(Path p, LinkOption... how) throws Exception {
        Map<String, Object> m = Files.readAttributes(p, "unix:uid,gid", how);
        return named((Integer) m.get("uid"), user) + "/" + named((Integer) m.get("gid"), group);
    }

    static String named(int n, int own) {
        return n == own ? "own" : "" + n;
    }

    public static void main(String[] args) throws Exception {
        folder = Files.createDirectory(Path.of(args.length > 0 ? args[0] : "/tmp/whose"));
        f = Files.writeString(folder.resolve("f"), "text");
        link = Files.createSymbolicLink(folder.resolve("link"), f.getFileName());
        user = (Integer) Files.getAttribute(f, "unix:uid");
        group = (Integer) Files.getAttribute(f, "unix:gid");
        boolean root = user == 0;
        System.out.println("root " + root);
        says("folder", () -> of(folder));
        says("link itself", () -> of(link, LinkOption.NOFOLLOW_LINKS));
        PosixFileAttributeView v = Files.getFileAttributeView(f, PosixFileAttributeView.class);
        UserPrincipal me = Files.getOwner(f);
        GroupPrincipal mine = v.readAttributes().group();
        says("to myself", () -> { Files.setOwner(f, me); v.setGroup(mine); return of(f); });
        says("-1", () -> { Files.setAttribute(f, "unix:uid", -1); Files.setAttribute(f, "unix:gid", -1); return of(f); });
        says("group 1234", () -> { Files.setAttribute(f, "unix:gid", 1234); return of(f); });
        says("still", () -> of(f));
        says("user 4321", () -> { Files.setAttribute(f, "unix:uid", 4321); return of(f); });
        says("still", () -> of(f));
        says("names", () -> Files.getOwner(f).getName().equals(me.getName()) + " "
                + v.readAttributes().group().getName().equals(mine.getName()));
        if (root) {
            says("nobody's names", () -> Files.getOwner(f) + " " + v.readAttributes().group());
        }
        says("by the link", () -> { Files.setAttribute(link, "unix:uid", 77); return of(f) + " " + of(link, LinkOption.NOFOLLOW_LINKS); });
        says("the link itself", () -> {
            Files.setAttribute(link, "unix:uid", 78, LinkOption.NOFOLLOW_LINKS);
            return of(f) + " " + of(link, LinkOption.NOFOLLOW_LINKS);
        });
        says("still", () -> of(f) + " " + of(link, LinkOption.NOFOLLOW_LINKS));
        says("a copy", () -> of(Files.copy(f, folder.resolve("copy"), StandardCopyOption.COPY_ATTRIBUTES)));
        says("a plain copy", () -> of(Files.copy(f, folder.resolve("plain"))));
        says("moved", () -> of(Files.move(f, folder.resolve("moved"))));
        says("a second name", () -> of(Files.createLink(folder.resolve("second"), folder.resolve("moved"))));
        says("a folder's", () -> { Files.setAttribute(folder, "unix:uid", 5); return of(folder) + " " + of(Files.createDirectory(folder.resolve("in"))); });
        says("null's", () -> of(Path.of("/dev/null")).equals(root ? "own/own" : "0/0"));
        says("give null", () -> { Files.setAttribute(Path.of("/dev/null"), "unix:uid", -1); return "done"; });
        says("one who isn't there", () -> folder.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("nobodyofthatname"));
        says("root", () -> folder.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("root"));
        says("nowhere", () -> { Files.setAttribute(folder.resolve("none"), "unix:uid", -1); return "done"; });
    }
}
