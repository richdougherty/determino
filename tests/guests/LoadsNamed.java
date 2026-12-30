import java.nio.file.Files;
import java.nio.file.Path;

/** Loads the classes that a file names, and initializes none of them. */
class LoadsNamed {
    public static void main(String[] args) throws Exception {
        for (String name : Files.readAllLines(Path.of("/names"))) {
            try {
                Class.forName(name, false, ClassLoader.getSystemClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                System.out.println(e);
            }
        }
        System.out.println("done");
    }
}
