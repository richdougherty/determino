package probe.grid;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.util.function.Supplier;

/**
 * Every way a method begins, against what must hold when it does: a synchronized method holds its monitor (its
 * object's, or its class's), lets it go when it throws, and a class is initialized before its first use and not
 * earlier. One line for each cell; one thread at a time, so a real JVM gives one answer and is the judge.
 *
 * <p>The ways: the invoke instructions (static, virtual, interface, special for a private method and for super), a
 * lambda and a method reference, reflection, a method handle, a thread's start (a Runnable, a subclass of Thread), the
 * handler of an uncaught exception, a class's initializer.
 */
public class Begins {
    static StringBuilder log;

    static void say(String cell, Object what) {
        log.append(cell).append(": ").append(what).append('\n');
    }

    interface Face {
        String inst();
    }

    static class T implements Face, Runnable {
        @Override
        public synchronized String inst() {
            return "held " + Thread.holdsLock(this);
        }

        public static synchronized String stat() {
            return "held " + Thread.holdsLock(T.class);
        }

        public synchronized String thrower() {
            throw new IllegalStateException("thrown holding " + Thread.holdsLock(this));
        }

        public static synchronized String statThrower() {
            throw new IllegalStateException("thrown holding " + Thread.holdsLock(T.class));
        }

        private synchronized String priv() {
            return "held " + Thread.holdsLock(this);
        }

        String special() {
            return priv();
        }

        @Override
        public synchronized void run() {
            say("thread start, a Runnable's synchronized run", "held " + Thread.holdsLock(this));
        }
    }

    static class Sub extends T {
        @Override
        public synchronized String inst() {
            return "sub " + super.inst();
        }
    }

    static class Runner extends Thread {
        final boolean throwing;

        Runner(boolean throwing) {
            this.throwing = throwing;
        }

        @Override
        public synchronized void run() {
            say("thread start, a Thread's synchronized run", "held " + Thread.holdsLock(this));
            if (throwing) {
                throw new IllegalStateException("from run, holding " + Thread.holdsLock(this));
            }
        }
    }

    // Classes not yet initialized, one for each way of first use.
    static class ByStatic {
        static { say("  initializer", "ByStatic"); }
        static synchronized String m() { return "held " + Thread.holdsLock(ByStatic.class); }
    }

    static class ByNew {
        static { say("  initializer", "ByNew"); }
    }

    static class ByField {
        static { say("  initializer", "ByField"); }
        static int f = 7;
    }

    static class ByConstant {
        static { say("  initializer", "ByConstant (must not run)"); }
        static final int C = 7;
    }

    static class ByReflection {
        static { say("  initializer", "ByReflection"); }
        public static synchronized String m() { return "held " + Thread.holdsLock(ByReflection.class); }
    }

    static class ByHandle {
        static { say("  initializer", "ByHandle"); }
        static synchronized String m() { return "held " + Thread.holdsLock(ByHandle.class); }
    }

    static class ByReference {
        static { say("  initializer", "ByReference"); }
        static synchronized String m() { return "held " + Thread.holdsLock(ByReference.class); }
    }

    static class ByForName {
        static { say("  initializer", "ByForName"); }
    }

    static class Base {
        static { say("  initializer", "Base"); }
    }

    static class Derived extends Base {
        static { say("  initializer", "Derived"); }
        static int f = 1;
    }

    static class ByArray {
        static { say("  initializer", "ByArray (must not run)"); }
    }

    static class Failing {
        static {
            say("  initializer", "Failing");
            if (log != null) {
                throw new IllegalStateException("in the initializer");
            }
        }
        static String m() { return "ran"; }
    }

    static String caught(Throwable e) {
        Throwable c = e instanceof InvocationTargetException ? e.getCause() : e;
        return e.getClass().getSimpleName() + (c != e ? " of " + c.getClass().getSimpleName() : "") + " (" + c.getMessage() + ")";
    }

    public static Object run() throws Throwable {
        log = new StringBuilder();
        T t = new T();
        MethodHandles.Lookup lookup = MethodHandles.lookup();

        // ---- a synchronized method holds its monitor, whoever begins it ----
        say("invokevirtual", t.inst());
        say("invokeinterface", ((Face) t).inst());
        say("invokestatic", T.stat());
        say("invokespecial, private", t.special());
        say("invokespecial, super", new Sub().inst());
        Supplier<String> lambda = () -> t.inst();
        say("lambda", lambda.get());
        Supplier<String> reference = t::inst;
        say("method reference, bound", reference.get());
        Supplier<String> staticReference = T::stat;
        say("method reference, static", staticReference.get());
        say("reflection", T.class.getMethod("inst").invoke(t));
        say("reflection, static", T.class.getMethod("stat").invoke(null));
        MethodHandle virtual = lookup.findVirtual(T.class, "inst", MethodType.methodType(String.class));
        say("method handle", (String) virtual.invoke(t));
        say("method handle, exact", (String) virtual.invokeExact(t));
        MethodHandle statik = lookup.findStatic(T.class, "stat", MethodType.methodType(String.class));
        say("method handle, static", (String) statik.invoke());
        say("method handle, bound", (String) virtual.bindTo(t).invoke());
        Thread asRunnable = new Thread(t);
        asRunnable.start();
        asRunnable.join();
        Runner runner = new Runner(false);
        runner.start();
        runner.join();

        // ---- and lets it go when it throws ----
        try {
            t.thrower();
        } catch (IllegalStateException e) {
            say("invokevirtual, throws", caught(e) + ", after it held " + Thread.holdsLock(t));
        }
        try {
            T.statThrower();
        } catch (IllegalStateException e) {
            say("invokestatic, throws", caught(e) + ", after it held " + Thread.holdsLock(T.class));
        }
        try {
            T.class.getMethod("thrower").invoke(t);
        } catch (InvocationTargetException e) {
            say("reflection, throws", caught(e) + ", after it held " + Thread.holdsLock(t));
        }
        try {
            String never = (String) lookup.findVirtual(T.class, "thrower", MethodType.methodType(String.class)).invoke(t);
        } catch (IllegalStateException e) {
            say("method handle, throws", caught(e) + ", after it held " + Thread.holdsLock(t));
        }
        Runner thrower = new Runner(true);
        thrower.setUncaughtExceptionHandler((thread, e) -> say("uncaught exception's handler", caught(e) + ", on the thread itself " + (thread == Thread.currentThread()) + ", holding " + Thread.holdsLock(thread)));
        thrower.start();
        thrower.join();
        synchronized (thrower) {
            say("thread start, throws", "its monitor is free after it ended");
        }

        // ---- a class is initialized at its first use, and not before ----
        say("first use: invokestatic", "before");
        say("first use: invokestatic", ByStatic.m());
        say("first use: new", "before");
        Object made = new ByNew();
        say("first use: new", "after");
        say("first use: getstatic", "before");
        say("first use: getstatic", ByField.f);
        say("a constant is no use", ByConstant.C);
        say("an array of it is no use", new ByArray[1].length);
        say("its Class object is no use", ByForName.class.getSimpleName());
        say("first use: reflection", "getMethod");
        java.lang.reflect.Method m = ByReflection.class.getMethod("m");
        say("first use: reflection", "invoke");
        say("first use: reflection", m.invoke(null));
        say("first use: method handle", "findStatic");
        MethodHandle h = lookup.findStatic(ByHandle.class, "m", MethodType.methodType(String.class));
        say("first use: method handle", "invoke");
        say("first use: method handle", (String) h.invoke());
        say("first use: method reference", "made");
        Supplier<String> r = ByReference::m;
        say("first use: method reference", "get");
        say("first use: method reference", r.get());
        say("first use: Class.forName, not initializing", Class.forName("probe.grid.Begins$ByForName", false, Begins.class.getClassLoader()).getSimpleName());
        say("first use: Class.forName", Class.forName("probe.grid.Begins$ByForName").getSimpleName());
        say("first use: a subclass's field", "before");
        say("first use: a subclass's field", Derived.f);

        // ---- an initializer that throws ----
        try {
            Failing.m();
        } catch (Throwable e) {
            say("initializer throws, first use", e.getClass().getSimpleName() + " of " + e.getCause().getClass().getSimpleName());
        }
        try {
            Failing.m();
        } catch (Throwable e) {
            say("initializer threw, second use", e.getClass().getSimpleName());
        }
        try {
            Class.forName("probe.grid.Begins$Failing").getDeclaredMethod("m").invoke(null);
        } catch (Throwable e) {
            say("initializer threw, by reflection", e.getClass().getSimpleName());
        }
        return log.toString();
    }
}
