import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ForkJoinPool;

/** What the options of a start script change that a program can see. */
public class Tunes {
    static long collections() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> b.getCollectionCount()).sum();
    }

    static void starts(String... words) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> command = new java.util.ArrayList<>(List.of(java));
        command.addAll(List.of(words));
        System.out.flush();
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String text = new String(p.getInputStream().readAllBytes());
        System.out.println(words[words.length - 1] + ": " + p.waitFor() + " " + text.lines().findFirst().orElse("")
                .replace(System.getProperty("java.version"), "V").replaceAll("[0-9]+-[0-9]+-[0-9]+.*", "D"));
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("starts")) {
            Files.writeString(Path.of("Hello.java"),
                    "public class Hello { public static void main(String[] a) { System.out.println(\"hello from source\"); } }");
            starts("-version");
            starts("--version");
            starts("--source", "17", "Hello.java");
            starts("Hello.java");
            starts("Absent.java");
            return;
        }
        System.out.println(Runtime.getRuntime().availableProcessors() + " processors, "
                + ForkJoinPool.commonPool().getParallelism() + " in the common pool");
        System.out.println((Runtime.getRuntime().maxMemory() >> 20) + " MB at most");
        long before = collections();
        System.gc();
        System.out.println("collections: " + (collections() - before));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        try {
            throw new OutOfMemoryError("the program's own");
        } catch (OutOfMemoryError e) {
            System.out.println(e.getMessage());
        }
        if (args[0].equals("full")) {
            try {
                System.out.println(new long[Integer.MAX_VALUE / 2].length);
            } catch (OutOfMemoryError e) {
                System.out.println("caught: " + e.getMessage());
            }
        }
    }
}
