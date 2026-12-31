import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** What a hidden class may be and what is said of its type, and constants of a class that isn't initialized yet. */
public class Hides {
    record Point(int x) {
    }

    enum Two {
        ONE, TWO
    }

    static class Itself {
        static {
            System.out.println("Itself is ready");
        }

        Itself other;

        Itself self() {
            other = this;
            return this;
        }
    }

    interface Holds {
        String TEXT = "a text";
        long LONG = 10;
        Object MADE = new Object();
    }

    static class Held implements Holds {
    }

    static class Constants {
        static final String S = "s";
        static final int N = 7;
        static final char C = 'c';
        static final float F = 1.5f;
        static final Object O = "o";

        static {
            System.out.println("Constants is ready");
        }
    }

    interface Runs {
        Object run() throws Throwable;
    }

    static void tell(String what, Runs r) {
        try {
            System.out.println(what + ": " + numbered(String.valueOf(r.run())));
        } catch (Throwable e) {
            System.out.println(what + ": " + numbered(String.valueOf(e).lines().findFirst().get()));
        }
    }

    static String numbered(String s) {
        return s.replaceAll("[+./]0x[0-9a-f]+", "+N");
    }

    static Class<?> hide(Class<?> c, boolean ready) throws Exception {
        String name = c.getName();
        byte[] bytes = Hides.class.getResourceAsStream(name + ".class").readAllBytes();
        return MethodHandles.lookup().defineHiddenClass(bytes, ready).lookupClass();
    }

    static class Plain {
        static {
            System.out.println("Plain is ready");
        }

        int one() {
            return 1;
        }
    }

    public static void main(String[] a) throws Throwable {
        for (Class<?> c : new Class<?>[] {Point.class, Itself.class, Plain.class, Held.class}) {
            tell(c.getSimpleName() + " hidden", () -> hide(c, false).isHidden());
            tell(c.getSimpleName() + " hidden and ready", () -> hide(c, true).isHidden());
        }
        // Which of its methods is refused first is open.
        for (boolean ready : new boolean[] {false, true}) {
            try {
                System.out.println("Two hidden: " + hide(Two.class, ready));
            } catch (LinkageError e) {
                System.out.println("Two hidden: " + e.getClass());
            }
        }
        Class<?> h = hide(Plain.class, false);
        tell("descriptor", h::descriptorString);
        tell("described", h::describeConstable);
        MethodType t = MethodType.methodType(h, h, int.class);
        tell("of a method", t::toMethodDescriptorString);
        tell("and back", () -> MethodType.fromMethodDescriptorString(t.toMethodDescriptorString(), Hides.class.getClassLoader()));

        var l = MethodHandles.lookup();
        tell("text", () -> (String) l.findStaticVarHandle(Held.class, "TEXT", String.class).get());
        tell("long", () -> (long) l.findStaticVarHandle(Held.class, "LONG", long.class).get());
        tell("made", () -> (Object) l.findStaticVarHandle(Held.class, "MADE", Object.class).get() != null);
        tell("made, by the interface", () -> (Object) l.findStaticVarHandle(Holds.class, "MADE", Object.class).get() != null);
        var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        var u = (sun.misc.Unsafe) f.get(null);
        for (var c : Constants.class.getDeclaredFields()) {
            Object base = u.staticFieldBase(c);
            long at = u.staticFieldOffset(c);
            Class<?> type = c.getType();
            System.out.println(c.getName() + " " + (type.isPrimitive() ? type == char.class ? u.getChar(base, at) : u.getInt(base, at) : u.getObject(base, at)));
        }
        System.out.println(new Constants() != null);
    }
}
