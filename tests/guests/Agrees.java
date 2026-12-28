import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

/** Two loaders with a class of the same name each, and what passes one from one to the other (JVMS 5.3.4). */
public class Agrees {
    public static class Thing { public String toString() { return "a thing"; } }

    /** What the loader above has. */
    public static class Shop {
        public static Thing thing = new Thing();
        public static Thing[] things = {thing};
        public Thing buys(int n) { return thing; }
        public void sells(String to, Thing[][] t) { }
        public static String counts(int n, String s) { return s + n; }
        protected Object kept(Thing t) { return t; }
    }

    public interface Sells { Object sell(Thing t); default Thing first() { return null; } }

    public interface Runs { String runs() throws Throwable; }

    public static class CallsVirtual implements Runs { public String runs() { return "" + new Shop().buys(1); } }
    public static class CallsWithArray implements Runs { public String runs() { new Shop().sells("", null); return "sold"; } }
    public static class CallsAgreed implements Runs { public String runs() { return Shop.counts(1, "n"); } }
    public static class GetsField implements Runs { public String runs() { return "" + Shop.thing; } }
    public static class GetsArray implements Runs { public String runs() { return "" + Shop.things.length; } }
    public static class CallsInterface implements Runs { public String runs() { Sells s = null; return "" + s.first(); } }

    /** Overrides with the other class in the signature. */
    public static class Below extends Shop { public Thing buys(int n) { return null; } }
    public static class Overrides implements Runs { public String runs() { return new Below().getClass().getName(); } }
    public static class Seller implements Sells { public Object sell(Thing t) { return t; } }
    public static class Implements implements Runs { public String runs() { return new Seller().getClass().getName(); } }

    /** Only by name: nothing here has looked for the class yet, and the one that comes later must be the same. */
    public static class Later implements Runs {
        public String runs() throws Throwable {
            Object kept = new Shop().buys(2);
            return "called; then " + Class.forName("Agrees$Thing", false, Later.class.getClassLoader()).getSimpleName();
        }
    }
    public static class Handles implements Runs {
        public String runs() throws Throwable {
            MethodType of = MethodType.methodType(Thing.class, int.class);
            System.out.println(MethodHandles.publicLookup().findVirtual(Shop.class, "sells",
                MethodType.methodType(void.class, String.class, Class.forName("[[LAgrees$Thing;", false, Shop.class.getClassLoader()))) != null);
            return "" + (MethodHandles.lookup().findVirtual(Shop.class, "buys", of) != null);
        }
    }
    public static class Reflects implements Runs {
        public String runs() throws Throwable { return "" + Shop.class.getMethod("buys", int.class).invoke(new Shop(), 1); }
    }
    /** A class of the JDK's in the signature, which both have from the same loader. */
    public static class Lists implements Runs {
        public String runs() { return "" + List.of(new Shop()).size(); }
    }

    /** Defines these classes itself, those named and Thing. */
    static class Own extends ClassLoader {
        final List<String> own;
        final String thing;
        Own(String name, String thing, ClassLoader above, String... own) {
            super(name, above);
            this.own = List.of(own);
            this.thing = thing;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            Class<?> c = findLoadedClass(name);
            if (c != null) return c;
            String simple = name.substring(name.indexOf('$') + 1);
            if (!own.contains(simple) && !simple.equals(thing)) return super.loadClass(name, resolve);
            try (InputStream in = Agrees.class.getResourceAsStream(name + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    static void tries(ClassLoader l, String name) {
        for (int i = 0; i < 2; i++) {
            try {
                System.out.println(name + ": " + ((Runs) l.loadClass("Agrees$" + name).getDeclaredConstructor().newInstance()).runs());
            } catch (Throwable e) {
                System.out.println(name + ": " + e.toString().replaceAll("@[0-9a-f]+", "@...")
                    + (e.getCause() == null ? "" : " because of " + e.getCause()));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println(Shop.thing);
        String[] all = {"CallsVirtual", "CallsWithArray", "CallsAgreed", "GetsField", "GetsArray", "CallsInterface", "Overrides",
            "Implements", "Later", "Handles", "Reflects", "Lists"};
        ClassLoader app = Agrees.class.getClassLoader();
        for (String name : all) {
            tries(new Own("own", "Thing", app, name, "Below", "Seller"), name);
            Own early = new Own("early", "Thing", app, name, "Below", "Seller");
            early.loadClass("Agrees$Thing");
            tries(early, name);
        }
        // Without one of its own, all agree.
        for (String name : all) {
            tries(new Own(null, "", app, name, "Below", "Seller"), name);
        }
        // Three loaders: the first agrees with the shop's before it has a class of that name, and then defines one.
        Own first = new Own("first", "", app, "CallsVirtual", "Later");
        tries(first, "CallsVirtual");
        try (InputStream in = Agrees.class.getResourceAsStream("Agrees$Thing.class")) {
            byte[] b = in.readAllBytes();
            System.out.println(new Own("free", "", app) { Class<?> defines() { return defineClass("Agrees$Thing", b, 0, b.length); } }.defines());
            Own bound = new Own("bound", "", app, "Later") {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    return name.equals("Agrees$Thing") ? defineClass(name, b, 0, b.length) : super.loadClass(name, resolve);
                }
            };
            tries(bound, "Later");
        }
        // It says that a class is its own which another loader has.
        Own other = new Own("other", "Thing", app);
        Own given = new Own("given", "", app, "Later") {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                return name.equals("Agrees$Thing") ? other.loadClass(name) : super.loadClass(name, resolve);
            }
        };
        tries(given, "Later");
    }
}
