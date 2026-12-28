import java.util.List;

/** Tells which modules of nobody's JDK there are, or waits for ever. */
public class Waits {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            List<String> names = ModuleLayer.boot().modules().stream().map(Module::getName).sorted().toList();
            System.out.println(names.stream().filter(n -> !n.startsWith("java.") && !n.startsWith("jdk.")).toList());
            return;
        }
        System.out.println("waits");
        Thread.currentThread().join();
    }
}
