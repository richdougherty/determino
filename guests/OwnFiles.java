import java.nio.file.*;

/** How long some of the JDK's files are, those that programs read beside its modules. */
public class OwnFiles {
    public static void main(String[] args) throws Exception {
        for (String name : args) {
            Path file = Path.of(System.getProperty("java.home"), name);
            System.out.println(name + ": " + (Files.exists(file) ? Files.size(file) : -1));
        }
    }
}
