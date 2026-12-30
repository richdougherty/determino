import java.nio.file.Files;
import java.nio.file.Path;

/** Loads the classes that a file names, and initializes none of them. */
class LoadsNamed {
    public static void main(String[] args) throws Exception {
        int loaded = 0;
        for (String name : Files.readAllLines(Path.of("/names"))) {
            Class.forName(name, false, null);
            loaded++;
        }
        System.out.println("loaded " + loaded);
    }
}
