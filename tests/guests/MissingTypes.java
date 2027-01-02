import java.util.function.*;

/**
 * Lambdas and a `switch` that name a class that isn't there: `Plugin` and `Gone` are compiled with it and deleted then. A JVM loads
 * each class that a call site names when it links the site, so each line tells where the missing one is found out.
 */
public class MissingTypes {
    static class Plugin {}
    static final class Gone {}
    interface Takes<T> { void to(T t); }
    interface Exact { void to(Plugin p); }

    static Object made;

    static void tries(String what, Runnable r) {
        try {
            r.run();
            System.out.println(what + ": passed");
        } catch (Throwable t) {
            System.out.println(what + ": " + t + (t.getCause() == null ? "" : " <- " + t.getCause()));
        }
    }

    static int type(Object o) { return switch (o) { case String s -> 1; case Gone g -> 2; default -> 3; }; }
    static String shown(Plugin p) { return "shown"; }

    public static void main(String[] args) {
        // From the second time on a site tells what it told before.
        for (int i = 0; i < 2; i++) {
            tries("a parameter that is checked", () -> { Takes<Plugin> c = p -> {}; made = c; });
            tries("a parameter of the interface", () -> { Exact c = p -> {}; made = c; });
            tries("a result", () -> { Supplier<Plugin> c = () -> null; made = c; });
            tries("a captured null", () -> { Plugin p = null; Runnable c = () -> System.out.print(p == null ? "" : "x"); made = c; });
            tries("an array of it", () -> { Takes<Plugin[]> c = p -> {}; made = c; });
            tries("a method that takes it", () -> { Function<Plugin, String> c = MissingTypes::shown; made = c; });
            tries("a switch that an earlier type ends", () -> type("x"));
            tries("a switch that goes past it", () -> type(1));
        }
    }
}
