import java.lang.invoke.MethodHandles;
import java.util.Map;

/** The flags of each kind of class, and what is said of classes and arrays that can't be made. */
public class Kinds {
    enum Colour {
        RED,
        BLUE {}
    }

    record Pair(int a, int b) {}

    interface Shape {}

    static class Inner {}

    interface Makes {
        Object make() throws Throwable;
    }

    static void says(String what, Makes makes) {
        String says;
        try {
            says = String.valueOf(makes.make());
        } catch (Throwable e) {
            says = e.toString();
        }
        System.out.println(what + ": " + says.replaceAll("0x[0-9a-f]+", "0x"));
    }

    static byte[] inner() throws Exception {
        return Kinds.class.getResourceAsStream("Kinds$Inner.class").readAllBytes();
    }

    public static void main(String[] args) {
        Class<?>[] all = {
            Kinds.class, Colour.class, Colour.BLUE.getClass(), Pair.class, Shape.class, Inner.class, new Object() {}.getClass(),
            int[].class, String[][].class, int.class, void.class, Override.class, Map.Entry.class, String.class, Runnable.class
        };
        for (Class<?> c : all) {
            says(c.getName(), () -> c.accessFlags() + " " + c.getModifiers());
        }
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        says("defined twice", () -> {
            lookup.defineClass(inner());
            return lookup.defineClass(inner());
        });
        says("hidden", () -> lookup.defineHiddenClass(inner(), false).lookupClass().getDeclaringClass());
        says("too long", () -> new long[Integer.MAX_VALUE]);
    }
}
