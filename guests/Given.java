import java.lang.management.ManagementFactory;
import java.util.List;

/** What it was given: arguments, properties, options and processors. */
public class Given {
    public static void main(String[] args) {
        System.out.println(List.of(args) + " " + args.getClass().getSimpleName());
        for (String name : new String[] {"a.b", "empty", "bare", "none"}) {
            System.out.println(name + "=" + System.getProperty(name));
        }
        System.out.println(Runtime.getRuntime().availableProcessors());
        System.out.println(ManagementFactory.getRuntimeMXBean().getInputArguments());
    }
}
