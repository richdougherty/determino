package probe.life;

import java.io.File;
import java.nio.file.Path;

/** Where a program is, by java.nio.file and by java.io, and its environment. */
public final class Where {
    private Where() {}

    public static Object paths() {
        Path p = Path.of("a", "b").toAbsolutePath();
        return p.isAbsolute() + " " + p.getName(p.getNameCount() - 2) + " " + p.getFileName() + " " + System.getProperty("user.dir") + " " + File.separator
                + " " + System.getenv().get("USER") + " " + System.getenv().size();
    }
}
