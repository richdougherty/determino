package examples.machine;
import java.nio.file.*;
public class FileListing {
    public static void main(String[] a) throws Exception {
        Path dir = Path.of(System.getProperty("user.home"), "det-test");
        Files.createDirectories(dir);
        for (String n : new String[] {"b.txt", "a.txt", "c.txt"}) Files.writeString(dir.resolve(n), n);
        StringBuilder sb = new StringBuilder();
        try (java.util.stream.Stream<Path> s = Files.list(dir)) { s.forEach(p -> sb.append(p.getFileName()).append(',')); }
        sb.append(" read=").append(Files.readString(dir.resolve("a.txt")));
        sb.append(" tmp=").append(Files.createTempFile("det", ".tmp").getFileName().toString().startsWith("det"));
        sb.append(" exists=").append(Files.exists(Path.of("/etc/passwd")));
        sb.append(" insideHome=").append(Path.of("/").resolve("home").resolve("guest").resolve("det-test").equals(dir));
        System.out.println(sb);
    }
}
