package examples.reuse;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Interfaces with static fields that their initialisers make: each run's own. */
public class InterfaceStatics {
    static final StringBuilder LOG = new StringBuilder();

    static <T> T log(String what, T value) {
        LOG.append(what).append(' ');
        return value;
    }

    /** One of each kind, none of them a compile-time constant. */
    interface Kinds {
        List<String> NAMES = new ArrayList<>(List.of("n"));
        int I = Integer.parseInt("-7");
        long J = Long.parseLong("5000000000");
        short S = Short.parseShort("-3");
        byte B = Byte.parseByte("-2");
        char C = "\uffee".charAt(0);
        boolean Z = Boolean.parseBoolean("true");
        float F = Float.parseFloat("1.5");
        double D = Double.parseDouble("2.25");
        int[] ARRAY = {1, 2};
        Supplier<String> LAMBDA = () -> "l" + NAMES.size();
        String CONSTANT = "c";
        AtomicInteger COUNT = new AtomicInteger();
    }

    public static class Implements implements Kinds {}

    static class Below extends Implements {}

    /** Each kind, read, and changed where it can be; the same in every run. */
    public static void kinds() throws ReflectiveOperationException {
        Kinds.NAMES.add("x");
        Implements.NAMES.add("y");
        Below.ARRAY[0]++;
        for (int i = 0; i < 3; i++) {
            Kinds.COUNT.incrementAndGet();
        }
        System.out.println(Kinds.NAMES + " " + Kinds.I + " " + Kinds.J + " " + Kinds.S + " " + Kinds.B + " "
                + (int) Kinds.C + " " + Kinds.Z + " " + Kinds.F + " " + Kinds.D + " " + Below.ARRAY[0] + " "
                + Kinds.LAMBDA.get() + " " + Kinds.CONSTANT + " " + Kinds.COUNT);
        System.out.println(Kinds.class.getDeclaredField("NAMES").get(null) == Kinds.NAMES
                && Implements.class.getField("COUNT").get(null) == Kinds.COUNT
                && Kinds.class.getDeclaredField("CONSTANT").get(null).equals("c")
                && Kinds.class.getDeclaredField("I").getInt(null) == Kinds.I);
        try {
            List<?> names = (List<?>) MethodHandles.lookup()
                    .findStaticGetter(Kinds.class, "NAMES", List.class)
                    .invoke();
            System.out.println(names == (Object) Kinds.NAMES);
        } catch (Throwable e) {
            throw new AssertionError(e);
        }
    }

    interface Plain {
        Object P = log("Plain", new Object());
    }

    interface WithDefault extends Plain {
        Object W = log("WithDefault", new Object());

        default void m() {}
    }

    interface Unused extends WithDefault {
        Object U = log("Unused", new Object());
    }

    static class Base {
        static final Object B = log("Base", new Object());
    }

    static class Derived extends Base implements Unused {
        static final Object D = log("Derived", new Object());
    }

    static class NoInitialiser implements WithDefault {}

    /** A class's initialisation is its superclass's, then its superinterfaces' that have default methods. */
    public static void order() {
        new Derived();
        System.out.println(LOG.toString().trim());
        Object p = Unused.P;
        System.out.println(LOG.toString().trim());
        Object u = Unused.U;
        System.out.println(LOG.toString().trim());
    }

    /** The same of a class with no initialiser of its own. */
    public static void withoutAnInitialiser() {
        new NoInitialiser();
        System.out.println(LOG.toString().trim());
    }

    interface Constants {
        int ONE = 1;
        Object MADE = log("Constants", new Object());
    }

    static class OfPlain implements Plain, Constants {}

    /** Not initialised: an interface with no default method by a class, nor one by its compile-time constants. */
    public static void unused() {
        new OfPlain();
        System.out.println(OfPlain.ONE + "[" + LOG + "]");
    }

    interface Fails {
        int X = Integer.parseInt("no");

        static void call() {}
    }

    /** An initialiser that throws: the first use gets its error, a later one that the class can't be used. */
    public static void fails() {
        for (int i = 0; i < 2; i++) {
            try {
                Fails.call();
            } catch (Throwable e) {
                System.out.println(e.getClass().getSimpleName());
            }
        }
    }

    interface Shared {
        List<String> SEEN = log("Shared", new java.util.Vector<>());
    }

    /** Two threads at an interface's first use: one initialises it, for both. */
    public static void twoThreads() throws InterruptedException {
        Thread a = new Thread(() -> Shared.SEEN.add("a"));
        Thread b = new Thread(() -> Shared.SEEN.add("b"));
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(LOG.toString().trim() + " " + Shared.SEEN);
    }

    /** Reads an interface's static often enough to be compiled: the run's own value all the same. */
    public static void hot() {
        List<String> mine = Kinds.NAMES;
        mine.clear();
        int same = 0;
        for (int i = 0; i < 20_000; i++) {
            same += Kinds.NAMES == mine ? 1 : 0;
        }
        mine.add("hot");
        System.out.println(same + " " + Kinds.NAMES);
    }
}
