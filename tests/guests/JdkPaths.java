import java.nio.file.Path;

/** The real paths of files of the JDK that runs it. */
public class JdkPaths {
    public static void main(String[] args) throws Exception {
        Path home = Path.of(System.getProperty("java.home"));
        for (String name : new String[] {"", "lib", "lib/modules", "lib/../lib/modules"}) {
            Path p = home.resolve(name);
            System.out.println("/" + name + ": " + p.toRealPath().equals(p.normalize()));
        }
        System.out.println(home.resolve("lib/modules").toRealPath().getFileName());
    }
}
