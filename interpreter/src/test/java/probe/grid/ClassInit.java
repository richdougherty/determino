package probe.grid;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * A class initialized by two threads (JLS 12.4.2): each program has one answer, whatever the order its threads run in, so
 * one run on a real JVM gives what every schedule of the machine must give. Each program has classes of its own, since
 * a class is initialized once. {@link #triggers} is for one thread: what begins an initialization, and what doesn't.
 */
public final class ClassInit {
    private ClassInit() {}

    /** The programs with one answer. */
    public static final String[] ONE_ANSWER = {"once", "fails", "subclassOfOneThatFails", "subclassWithoutInitializer", "interfaceWithABody",
        "bareSubclassOfOneThatFails", "recursive", "startsAUserOfItself", "interruptedWhileItWaits", "whatTheInitializerWroteElsewhere",
        "twoSubclassesOfOne", "enumConstants", "holder", "byDifferentWays", "failsInAUserOfAnother"};

    private static String told(Callable<?> c) {
        try {
            return String.valueOf(c.call());
        } catch (Throwable t) {
            Throwable by = t.getCause();
            return t.getClass().getName() + ": " + t.getMessage() + (by == null ? "" : " by " + by.getClass().getName() + ": " + by.getMessage());
        }
    }

    /** Both at once, each in a thread of the same name; what they gave, in the order of the alphabet. */
    private static String both(Callable<?> a, Callable<?> b) throws Exception {
        String[] got = new String[2];
        Thread one = new Thread(() -> got[0] = told(a), "user");
        Thread two = new Thread(() -> got[1] = told(b), "user");
        one.start();
        two.start();
        one.join();
        two.join();
        Arrays.sort(got);
        return got[0] + " | " + got[1];
    }

    // ---- one initializer, two users ----

    static final AtomicInteger ONCE = new AtomicInteger();

    static class Once {
        static int value;
        static {
            ONCE.incrementAndGet();
            value = 42;
        }
    }

    public static Object once() throws Exception {
        return both(() -> Once.value, () -> Once.value) + ", run " + ONCE.get();
    }

    // ---- an initializer that throws ----

    static class Fails {
        static int value = refuse("no");
    }

    static int refuse(String why) {
        throw new IllegalStateException(why);
    }

    public static Object fails() throws Exception {
        return both(() -> Fails.value, () -> Fails.value);
    }

    // ---- the superclass fails: the subclass's initializer never runs ----

    static final AtomicInteger SUB_RAN = new AtomicInteger();

    static class FailingBase {
        static int value = refuse("base");
    }

    static class SubOfFailing extends FailingBase {
        static int own = SUB_RAN.incrementAndGet();
    }

    public static Object subclassOfOneThatFails() throws Exception {
        both(() -> FailingBase.value, () -> SubOfFailing.own);
        return "ran " + SUB_RAN.get() + "; " + kind(() -> SubOfFailing.own) + "; " + kind(() -> FailingBase.value);
    }

    /** What was thrown and its message, without the cause: that goes by who came first. */
    private static String kind(Callable<?> c) {
        try {
            return String.valueOf(c.call());
        } catch (Throwable t) {
            return t.getClass().getName() + ": " + t.getMessage();
        }
    }

    // ---- a subclass that has no initializer of its own is ready when its superclass is ----

    static class Note {
        static volatile boolean slowBase, slowInterface;
    }

    static class SlowBase {
        static int some = 1;
        static {
            Note.slowBase = true;
        }
    }

    static class Bare extends SlowBase {
        static boolean baseIsReady() {
            return Note.slowBase;
        }
    }

    public static Object subclassWithoutInitializer() throws Exception {
        return both(Bare::baseIsReady, Bare::baseIsReady);
    }

    interface WithABody {
        Object SOME = noteInterface();

        default int body() {
            return 1;
        }
    }

    static Object noteInterface() {
        Note.slowInterface = true;
        return "some";
    }

    static class BareImplementor implements WithABody {
        static boolean interfaceIsReady() {
            return Note.slowInterface;
        }
    }

    public static Object interfaceWithABody() throws Exception {
        return both(BareImplementor::interfaceIsReady, BareImplementor::interfaceIsReady);
    }

    // ---- a subclass without an initializer, of a class that fails ----

    static class FailingBase2 {
        static int value = refuse("base 2");
    }

    static class BareOfFailing extends FailingBase2 {
        static int one() {
            return 1;
        }
    }

    public static Object bareSubclassOfOneThatFails() {
        return kind(BareOfFailing::one) + "; " + told(BareOfFailing::one) + "; " + told(BareOfFailing::new) + "; " + told(() -> FailingBase2.value);
    }

    // ---- the initializing thread itself sees the class as it is so far ----

    static class Recursive {
        static int seen = Recursive2.read();
        static int value = Integer.parseInt("5");
    }

    static class Recursive2 {
        static int read() {
            return Recursive.value;
        }
    }

    public static Object recursive() throws Exception {
        return both(() -> Recursive.seen + " " + Recursive.value, () -> Recursive.seen + " " + Recursive.value);
    }

    // ---- an initializer starts a thread that uses the class ----

    static class StartsAUser {
        static final int[] GOT = new int[1];
        static final Thread USER;
        static int value;
        static {
            USER = new Thread(() -> GOT[0] = StartsAUser.value);
            USER.start();
            value = 9;
        }
    }

    public static Object startsAUserOfItself() throws Exception {
        StartsAUser.USER.join();
        return StartsAUser.GOT[0];
    }

    // ---- a wait for an initializer is no wait that an interrupt ends ----

    static class Slow {
        static int value;
        static {
            Thread.yield();
            value = 3;
        }
    }

    public static Object interruptedWhileItWaits() throws Exception {
        Callable<?> user = () -> {
            Thread.currentThread().interrupt();
            return Slow.value + " " + Thread.interrupted();
        };
        return both(user, user);
    }

    // ---- all the initializer did comes before all that a user does after it ----

    static class Elsewhere {
        static int a, b;
    }

    static class Writer {
        static int value;
        static {
            Elsewhere.a = 1;
            Elsewhere.b = 2;
            value = 3;
        }
    }

    public static Object whatTheInitializerWroteElsewhere() throws Exception {
        Callable<?> user = () -> Writer.value + " " + Elsewhere.b + " " + Elsewhere.a;
        return both(user, user);
    }

    // ---- two subclasses, one superclass ----

    static final AtomicInteger BASE_RAN = new AtomicInteger();

    static class SharedBase {
        static int base = BASE_RAN.incrementAndGet() * 10;
    }

    static class Left extends SharedBase {
        static int left = base + 1;
    }

    static class Right extends SharedBase {
        static int right = base + 2;
    }

    public static Object twoSubclassesOfOne() throws Exception {
        return both(() -> Left.left, () -> Right.right) + ", base run " + BASE_RAN.get();
    }

    enum Colour { RED, GREEN { @Override int more() { return 2; } }; int more() { return 1; } }

    public static Object enumConstants() throws Exception {
        return both(() -> Colour.GREEN.more() + Colour.values().length, () -> Colour.valueOf("RED").more());
    }

    static class Holder {
        private static final class Lazy {
            static final int[] INSTANCE = {7, 8};
        }

        static int[] get() {
            return Lazy.INSTANCE;
        }
    }

    public static Object holder() throws Exception {
        return both(() -> Holder.get()[0] + Holder.get()[1], () -> Holder.get()[0] + Holder.get()[1]);
    }

    static class ManyWays {
        static int value = Integer.parseInt("11");
    }

    public static Object byDifferentWays() throws Exception {
        Field f = ManyWays.class.getDeclaredField("value");
        return both(() -> f.getInt(null), () -> {
            Class.forName(ManyWays.class.getName());
            return ManyWays.value;
        });
    }

    static class NeedsAnother {
        static int value = Another.value;
    }

    static class Another {
        static int value = refuse("another");
    }

    public static Object failsInAUserOfAnother() throws Exception {
        both(() -> NeedsAnother.value, () -> Another.value);
        return kind(() -> NeedsAnother.value) + "; " + kind(() -> Another.value);
    }

    // ---- more than one answer: two classes that need each other ----

    static class Hen {
        static int value = Egg.value + 1;
    }

    static class Egg {
        static int value = Hen.value + 1;
    }

    /** Each needs the other: one thread may do both, or each holds one and both are stuck. */
    public static Object needEachOther() throws Exception {
        both(() -> Hen.value, () -> Egg.value);
        return Hen.value + " " + Egg.value;
    }

    static class Fern {
        static int value;
        static {
            Thread.yield();
            value = Spore.value + 1;
        }
    }

    static class Spore {
        static int value;
        static {
            Thread.yield();
            value = Fern.value + 1;
        }
    }

    /** The same with a step of the schedule between the beginning of each initializer and its use of the other class. */
    public static Object needEachOtherLater() throws Exception {
        both(() -> Fern.value, () -> Spore.value);
        return Fern.value + " " + Spore.value;
    }

    static class JoinsAUser {
        static int value = 1;
        static {
            Thread user = new Thread(() -> System.out.println(JoinsAUser.value));
            user.start();
            try {
                user.join();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** The initializer waits for a thread that waits for the initializer: stuck, always. */
    public static Object joinsAUserOfItself() {
        return JoinsAUser.value;
    }

    // ---- what begins an initialization ----

    private static final StringBuilder RAN = new StringBuilder();

    static int ran(String name) {
        RAN.append(" ran ").append(name);
        return 1;
    }

    static class T1 { static int v = ran("T1"); static final int CONSTANT = 5; }
    static class T2 { static int v = ran("T2"); static int m() { return 2; } }
    static class T3 { static int v = ran("T3"); }
    static class T4 { static int v = ran("T4"); static int m() { return 4; } }
    static class T5 { static int v = ran("T5"); int f; }
    static class T6 { static int v = ran("T6"); static int m() { return 6; } }
    static class T7 { static int v = ran("T7"); static int m() { return 7; } }
    static class T8 { static int v = ran("T8"); }
    static class T9 { static int v = ran("T9"); }
    static class T10 { static int v = ran("T10"); }
    static class T11 { static int v = ran("T11"); }
    static class T12 { static int v = ran("T12"); }
    static class T13 { static int v = ran("T13"); }
    static class T14 { static int v = ran("T14"); static class In { static int v = ran("T14.In"); } }
    interface T15 { int V = ran("T15"); static int m() { return 15; } }
    interface T16 { int V = ran("T16"); int m(); }
    static class T17 implements T16 { static int v = ran("T17"); @Override public int m() { return 17; } }
    static class T18 { static int v = ran("T18"); }
    static class T19 extends T18 { static int w = ran("T19"); }
    record T20(int a) { static int v = ran("T20"); }
    static class T21 { static int v = ran("T21"); static synchronized int m() { return 21; } }
    static class T22 { static int v = ran("T22"); }

    private static void cell(StringBuilder b, String what, Callable<?> c) {
        RAN.setLength(0);
        String got = told(c);
        b.append(what).append(" = ").append(got).append(RAN).append('\n');
    }

    public static Object triggers() throws Exception {
        StringBuilder b = new StringBuilder();
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        cell(b, "a constant", () -> T1.CONSTANT);
        cell(b, "a class literal", () -> T1.class.getSimpleName());
        cell(b, "an array", () -> new T1[1].length);
        cell(b, "an array of arrays", () -> new T1[1][1].length);
        cell(b, "Array.newInstance", () -> Array.getLength(Array.newInstance(T1.class, 2)));
        cell(b, "instanceof", () -> (Object) b instanceof T1);
        cell(b, "a cast of null", () -> (T1) null);
        cell(b, "getDeclaredFields", () -> T1.class.getDeclaredFields().length);
        cell(b, "Class.forName without", () -> Class.forName("probe.grid.ClassInit$T1", false, ClassInit.class.getClassLoader()).getSimpleName());
        cell(b, "loadClass", () -> ClassInit.class.getClassLoader().loadClass("probe.grid.ClassInit$T1").getSimpleName());
        cell(b, "Class.forName of an array", () -> Class.forName("[Lprobe.grid.ClassInit$T1;").getSimpleName());
        cell(b, "a write", () -> T1.v = 3);
        cell(b, "a call", () -> T2.m());
        Method m = T4.class.getDeclaredMethod("m");
        cell(b, "getDeclaredMethod", () -> m.getName());
        cell(b, "Method.invoke", () -> m.invoke(null));
        Constructor<T3> c3 = T3.class.getDeclaredConstructor();
        cell(b, "getDeclaredConstructor", () -> c3.getParameterCount());
        cell(b, "newInstance", () -> c3.newInstance() != null);
        Field f5 = T5.class.getDeclaredField("f");
        cell(b, "getDeclaredField", () -> f5.getName());
        cell(b, "Field.get of null, not static", () -> f5.get(null));
        cell(b, "new", () -> new T5().f);
        MethodHandle h = lookup.findStatic(T6.class, "m", MethodType.methodType(int.class));
        cell(b, "findStatic", () -> h.type());
        cell(b, "a method handle's call", () -> {
            try {
                return (int) h.invokeExact();
            } catch (Throwable t) {
                throw new AssertionError(t);
            }
        });
        Supplier<Integer> s = T7::m;
        cell(b, "a method reference", () -> s != null);
        cell(b, "its call", s::get);
        cell(b, "findStaticVarHandle", () -> lookup.findStaticVarHandle(T8.class, "v", int.class).varType());
        VarHandle v = lookup.findStaticVarHandle(T8.class, "v", int.class);
        cell(b, "a var handle's read", () -> (int) v.getVolatile());
        cell(b, "Lookup.ensureInitialized", () -> lookup.ensureInitialized(T9.class).getSimpleName());
        cell(b, "Lookup.findClass", () -> lookup.findClass("probe.grid.ClassInit$T10").getSimpleName());
        cell(b, "Lookup.accessClass", () -> lookup.accessClass(T10.class).getSimpleName());
        Field f11 = T11.class.getDeclaredField("v");
        cell(b, "Field.setInt, static", () -> {
            f11.setInt(null, 4);
            return f11.getInt(null);
        });
        cell(b, "a member class", () -> T14.In.v);
        cell(b, "the class around it", () -> T14.v);
        cell(b, "an interface's method", () -> T15.m());
        cell(b, "a class with an interface without bodies", () -> new T17().m());
        cell(b, "that interface's field", () -> T16.V);
        cell(b, "a superclass's field through the subclass", () -> T19.v);
        cell(b, "the subclass's own", () -> T19.w);
        cell(b, "getRecordComponents", () -> T20.class.getRecordComponents().length);
        cell(b, "a record", () -> new T20(1));
        cell(b, "a synchronized call", () -> T21.m());
        cell(b, "Class.forName", () -> Class.forName("probe.grid.ClassInit$T12").getSimpleName());
        cell(b, "a second time", () -> Class.forName("probe.grid.ClassInit$T12").getSimpleName());
        cell(b, "a lock on the class", () -> {
            synchronized (T22.class) {
                return "held";
            }
        });
        cell(b, "a read of an unset static", () -> T13.v);
        return b.toString();
    }
}
