import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Methods, constructors and fields by reflection, and what goes wrong with them; and classes that can't be initialized. */
public class Reflects {
    interface Greets<T> {
        String greet(T whom, int times) throws java.io.IOException;

        default String twice(T whom) throws java.io.IOException {
            return greet(whom, 2);
        }
    }

    static class Host implements Greets<String> {
        private final String name;
        protected long count = 3;
        public static double ratio = 0.5;

        Host() {
            this("nobody");
        }

        private Host(String name) {
            if (name == null) {
                throw new IllegalStateException("no name");
            }
            this.name = name;
        }

        public String greet(String whom, int times) {
            return (name + " greets " + whom + " ").repeat(times).trim();
        }

        private int secret(byte b, long l, char c, double d, boolean z) {
            return (int) (b + l + c + d) + (z ? 1000 : 0);
        }

        static List<? extends Number> made(int... of) {
            return Arrays.stream(of).boxed().collect(Collectors.toList());
        }

        void fails(String how) throws Exception {
            throw new java.io.IOException(how);
        }
    }

    static class Broken {
        static final int THERE = 5;
        static int value = Integer.parseInt("x");
    }

    static class BrokenByError {
        static {
            if (true) {
                throw new AssertionError("on purpose");
            }
        }

        static void touch() {}
    }

    static class AboveIt extends Broken {}

    interface Tried {
        Object run() throws Throwable;
    }

    static void say(String what, Tried t) {
        try {
            System.out.println(what + ": " + t.run());
        } catch (Throwable e) {
            if (e instanceof NullPointerException || String.valueOf(e.getMessage()).contains("NullPointer")) {
                // A JVM's own text for these says more than the emulated one's does.
                System.out.println(what + ": a null");
                return;
            }
            Throwable c = e instanceof InvocationTargetException || e instanceof ExceptionInInitializerError ? e.getCause() : null;
            System.out.println(what + ": " + e + (c == null ? "" : " of " + c));
        }
    }

    static String sorted(Object[] all) {
        return Stream.of(all).map(Object::toString).sorted().collect(Collectors.joining("\n  "));
    }

    public static void main(String[] args) throws Exception {
        Class<?> c = Host.class;
        System.out.println(sorted(c.getDeclaredMethods()));
        System.out.println(sorted(c.getDeclaredConstructors()));
        System.out.println(sorted(c.getDeclaredFields()));
        System.out.println(sorted(Greets.class.getMethods()));
        System.out.println(c.getMethod("greet", String.class, int.class).toGenericString());
        System.out.println(c.getDeclaredMethod("made", int[].class).toGenericString());
        System.out.println(Greets.class.getMethod("greet", Object.class, int.class).toGenericString());
        System.out.println(Arrays.toString(c.getGenericInterfaces()) + Arrays.toString(c.getInterfaces()));
        System.out.println(c.getSimpleName() + " " + c.getEnclosingClass() + " " + c.getDeclaringClass() + " " + c.getNestHost());
        Object local = new Object() {};
        System.out.println(local.getClass().getSimpleName().isEmpty() + " " + local.getClass().getEnclosingMethod());
        System.out.println(int[][].class.getSimpleName() + " " + Modifier.toString(c.getModifiers()));

        Constructor<?> k = c.getDeclaredConstructor(String.class);
        k.setAccessible(true);
        Object host = k.newInstance("Ann");
        Object nobody = c.getDeclaredConstructor().newInstance();
        Method greet = c.getMethod("greet", String.class, int.class);
        say("greet", () -> greet.invoke(host, "Bob", 2));
        say("by its interface", () -> Greets.class.getMethod("twice", Object.class).invoke(nobody, "Cid"));
        Method secret = c.getDeclaredMethod("secret", byte.class, long.class, char.class, double.class, boolean.class);
        secret.setAccessible(true);
        say("widened", () -> secret.invoke(host, (byte) 1, 'a', 'b', 2.5f, true));
        say("too wide", () -> secret.invoke(host, 1, 1L, 'b', 2.5, true));
        say("static", () -> c.getDeclaredMethod("made", int[].class).invoke(null, new int[] {1, 2}));
        say("nothing given back", () -> c.getDeclaredMethod("fails", String.class).invoke(host, "how"));
        say("no object", () -> greet.invoke(null, "Bob", 2));
        say("another object", () -> greet.invoke("a text", "Bob", 2));
        say("too few", () -> greet.invoke(host, "Bob"));
        say("none", () -> greet.invoke(host));
        say("too many", () -> greet.invoke(host, "Bob", 2, 3));
        say("another type", () -> greet.invoke(host, 7, 2));
        say("thrown by a constructor", () -> k.newInstance((Object) null));
        say("of an interface", () -> Greets.class.getDeclaredConstructor());
        say("no such method", () -> c.getMethod("secret"));
        say("not allowed", () -> Class.forName("java.util.ArrayList").getDeclaredMethod("grow").getName());

        Field count = c.getDeclaredField("count");
        count.setLong(host, 9);
        say("a field", () -> count.get(host) + " " + c.getField("ratio").getDouble(null));
        say("a field of another type", () -> {
            count.set(host, "x");
            return null;
        });
        Object numbers = Array.newInstance(int.class, 3);
        Array.set(numbers, 1, (short) 4);
        System.out.println(Array.get(numbers, 1) + " " + Array.getLength(numbers));
        say("no such class", () -> Class.forName("no.Such"));

        System.out.println(Broken.THERE);
        say("broken", () -> Broken.value);
        say("broken again", () -> new Broken());
        say("above it", () -> new AboveIt());
        say("by an error", () -> {
            BrokenByError.touch();
            return null;
        });
        say("by an error again", () -> Class.forName("Reflects$BrokenByError"));
    }
}
