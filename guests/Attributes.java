import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** What Windows keeps of a file besides its contents, and what that hinders. */
public class Attributes {
    interface Do { void go() throws Exception; }

    static void tell(Path p, String what, Do that) throws Exception {
        String got = "done";
        try { that.go(); } catch (Exception e) { got = e.getClass().getSimpleName(); }
        File f = p.toFile();
        System.out.println(what + ": " + got + ", " + Files.readAttributes(p, "dos:*").get("attributes")
            + (f.isHidden() ? " hidden" : "") + (f.canWrite() ? "" : " only to read"));
    }

    public static void main(String[] args) throws Exception {
        Path f = Files.createFile(Path.of("f")), d = Files.createDirectory(Path.of("d"));
        for (Path p : new Path[] {f, d}) {
            tell(p, "new", () -> { });
            tell(p, "hidden", () -> Files.setAttribute(p, "dos:hidden", true));
            tell(p, "archive", () -> Files.setAttribute(p, "dos:archive", p == d));
        }
        tell(f, "written", () -> Files.newOutputStream(f, StandardOpenOption.WRITE).close());
        tell(f, "made anew", () -> new FileOutputStream("f").close());
        tell(d, "in it", () -> Files.createFile(d.resolve("x")));
        tell(d, "readonly", () -> Files.setAttribute(d, "dos:readonly", true));
        tell(d, "in it", () -> Files.createFile(d.resolve("y")));
        tell(f, "no more", () -> Files.setAttribute(f, "dos:hidden", false));
        tell(f, "readonly", () -> f.toFile().setReadOnly());
        tell(f, "written", () -> Files.newOutputStream(f, StandardOpenOption.WRITE).close());
        tell(f, "made anew", () -> new FileOutputStream("f").close());
        tell(f, "writable", () -> f.toFile().setWritable(true));
        tell(f, "made anew", () -> new FileOutputStream("f").close());
    }
}
