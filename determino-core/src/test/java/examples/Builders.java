package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/** Thread.ofPlatform() / ofVirtual() builders and their factories, in the sandbox. */
public final class Builders {
    private Builders() {}

    /** A builder that comes out of a collection, which javac casts. */
    public static String kept() throws InterruptedException {
        List<Thread.Builder> builders = List.of(Thread.ofPlatform(), Thread.ofVirtual());
        for (Thread.Builder b : builders) {
            b.start(() -> {}).join();
        }
        return "started";
    }

    /** Builders found by reflection, as code built for an older Java finds them. */
    public static String reflected() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        Object b = Thread.class.getMethod("ofVirtual").invoke(null);
        Class<?> type = Class.forName("java.lang.Thread$Builder");
        type.getMethod("name", String.class).invoke(b, "r");
        Thread t = (Thread) type.getMethod("start", Runnable.class)
                .invoke(b, (Runnable) () -> seen.add(Thread.currentThread().getName()));
        t.join();
        return String.join(" ", seen) + " " + t.isVirtual();
    }

    /** Builders found by method handles, looked up by type or from a method, and a method's return type's own methods. */
    public static String handles() throws Throwable {
        List<String> seen = new CopyOnWriteArrayList<>();
        Runnable note = () -> seen.add(Thread.currentThread().getName() + Thread.currentThread().isVirtual());
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        Class<?> virtual = Class.forName("java.lang.Thread$Builder$OfVirtual");
        Object b = lookup.findStatic(Thread.class, "ofVirtual", MethodType.methodType(virtual)).invoke();
        b = lookup.findVirtual(virtual, "name", MethodType.methodType(virtual, String.class)).invoke(b, "found ");
        Class<?> builder = Class.forName("java.lang.Thread$Builder");
        ((Thread) lookup.findVirtual(builder, "start", MethodType.methodType(Thread.class, Runnable.class))
                        .invoke(b, note))
                .join();

        Object p = lookup.unreflect(Thread.class.getMethod("ofPlatform")).invoke();
        p = lookup.unreflect(builder.getMethod("name", String.class)).invoke(p, "unreflected ");
        ((Thread) lookup.unreflect(builder.getMethod("start", Runnable.class)).invoke(p, note)).join();

        ((Thread) lookup.unreflect(Thread.class.getMethod("startVirtualThread", Runnable.class)).invoke(note)).join();
        ((Thread) lookup.findStatic(
                                Thread.class,
                                "startVirtualThread",
                                MethodType.methodType(Thread.class, Runnable.class))
                        .invoke(note))
                .join();

        Method of = Thread.class.getMethod("ofVirtual");
        Object r = of.invoke(null);
        r = of.getReturnType().getMethod("name", String.class).invoke(r, "of its type ");
        ((Thread) of.getReturnType().getMethod("start", Runnable.class).invoke(r, note)).join();
        Object h = lookup.unreflect(of.getReturnType().getMethod("name", String.class)).invoke(r, "of its handle ");
        ((Thread) builder.getMethod("start", Runnable.class).invoke(h, note)).join();
        return String.join(", ", seen);
    }

    /** Method references to a builder and on one. */
    public static String references() throws Exception {
        java.util.function.Supplier<Thread.Builder.OfVirtual> make = Thread::ofVirtual;
        Thread.Builder.OfVirtual b = make.get().name("m");
        java.util.function.Function<Runnable, Thread> start = b::start;
        Thread t = start.apply(() -> {});
        t.join();
        return t.getName() + " " + (b instanceof Thread.Builder) + " " + t.isVirtual();
    }

    public static String threads() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        Runnable note = () -> seen.add(Thread.currentThread().getName() + (Thread.currentThread().isDaemon() ? "/d" : ""));
        Thread a = Thread.ofPlatform().name("a").unstarted(note);
        a.start();
        a.join();
        Thread.Builder.OfPlatform b = Thread.ofPlatform().name("w-", 7).daemon(true);
        b.start(note).join();
        b.start(note).join();
        ThreadFactory f = Thread.ofPlatform().name("pool-", 0).daemon(true).factory();
        ScheduledExecutorService s = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(f);
        s.schedule(note, 1, TimeUnit.SECONDS).get();
        s.shutdown();
        Thread.ofVirtual().name("v").start(note).join();
        Thread.startVirtualThread(note).join();
        return String.join(" ", seen.subList(0, 5)) + " " + seen.size();
    }
}
