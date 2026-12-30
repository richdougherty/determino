import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/** The classes of the calls that lead to one, as `SecurityManager.getClassContext` lists them. */
@SuppressWarnings("removal")
public class Context {
    static class Asks extends SecurityManager {
        List<String> classes() {
            return Arrays.stream(getClassContext()).map(Class::getName).map(n -> n.replaceAll("[$][$]Lambda.*", "\\$\\$Lambda")).toList();
        }
    }

    static class Below {
        static void told(String how) {
            System.out.println(how + " " + new Asks().classes());
        }
    }

    public static void told(String how) {
        Below.told(how);
    }

    public static void main(String[] args) throws Throwable {
        told("called");
        Context.class.getMethod("told", String.class).invoke(null, "by reflection");
        MethodHandles.lookup().findStatic(Context.class, "told", MethodType.methodType(void.class, String.class)).invoke("by a handle");
        Runnable lambda = () -> told("in a lambda");
        lambda.run();
        Supplier<Asks> made = Asks::new;
        System.out.println(made.get().classes());
        for (Object o : new java.util.TreeSet<>((a, b) -> 0) {{ add(1); }}) {
            List.of(o).forEach(x -> told("below the library"));
        }
        Thread t = new Thread(() -> told("in a thread"));
        t.start();
        t.join();
    }
}
