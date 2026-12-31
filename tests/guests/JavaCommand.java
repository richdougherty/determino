import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** What the command {@code java} does with some of its options, in a process of its own. */
public class JavaCommand {
    static final String CLASSES = Path.of(System.getProperty("java.class.path")).toAbsolutePath().toString();

    static void run(String... words) throws Exception {
        List<String> all = new ArrayList<>(List.of(words));
        all.add(0, System.getProperty("java.home") + "/bin/java");
        Path out = Files.createTempFile("out", ""), err = Files.createTempFile("err", "");
        // Some write files where they are.
        Path directory = Files.createTempDirectory("here");
        Process p = new ProcessBuilder(all).directory(directory.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        System.out.println(String.join(" ", words).replace("-cp " + CLASSES, "-cp PATH") + ": " + p.waitFor());
        try (var left = Files.list(directory)) {
            for (Path file : left.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(directory);
        // The versions are those of this JVM.
        for (Path said : List.of(out, err)) {
            String text = Files.readString(said);
            // The vendor's can be how the version begins, or have the version in it: the longer one first.
            boolean isShort = System.getProperty("java.version")
                    .startsWith(System.getProperty("java.vendor.version", "none"));
            for (String name : List.of("java.vm.info", "java.vm.version", "java.runtime.version",
                    isShort ? "java.version" : "java.vendor.version",
                    isShort ? "java.vendor.version" : "java.version", "java.vm.name")) {
                text = text.replace(System.getProperty(name, "none"), "<" + name + ">");
            }
            text.lines().map(l -> l.replaceAll(" \\d{4}-.*| <java.vendor.version>", ""))
                    // What an OpenJ9 says of the files that it writes.
                    .filter(l -> !l.startsWith("JVMDUMP")).forEach(l -> System.out.println("  " + l));
        }
    }

    public static void main(String[] a) throws Exception {
        if (a.length > 0) {
            // The others' names are the library's.
            for (String name : List.of("java.vm.name", "java.vm.info", "jdk.debug", "os.name")) {
                System.out.println(name + (System.getProperty(name).equals("mine") ? " is mine" : " is kept"));
            }
            if (a[0].equals("fill")) {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("a hook")));
                try {
                    throw new OutOfMemoryError("thrown by the program");
                } catch (OutOfMemoryError e) {
                    System.out.println(e.getMessage());
                }
                try {
                    System.out.println(new long[1 << 28].length);
                } catch (OutOfMemoryError e) {
                    System.out.println("caught " + e.getMessage());
                }
            }
            return;
        }
        String mine = "-Djava.vm.name=mine -Djava.vm.info=mine -Djdk.debug=mine -Dos.name=mine";
        run("-version");
        run("--version");
        run(("-showversion " + mine + " -cp " + CLASSES + " JavaCommand said").split(" "));
        run("-Xmx64m", "-cp", CLASSES, "JavaCommand", "fill");
        run("-Xmx64m", "-XX:+ExitOnOutOfMemoryError", "-cp", CLASSES, "JavaCommand", "fill");
    }
}
