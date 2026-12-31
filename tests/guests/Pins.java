import java.util.concurrent.locks.*;
import java.util.function.*;
/** Below which calls a virtual thread that parks, sleeps, waits or enters a monitor leaves its carrier. */
public class Pins {
    static final Object NOTICE = new Object(), MONITOR = new Object();
    static int how;
    static void stop() {
        try {
            switch (how) {
                case 0 -> LockSupport.park();
                case 1 -> Thread.sleep(1_000_000);
                case 2 -> { synchronized (NOTICE) { NOTICE.wait(); } }
                case 3 -> { synchronized (NOTICE) { NOTICE.wait(1_000_000); } }
                default -> { synchronized (MONITOR) { MONITOR.notify(); } }
            }
        } catch (InterruptedException e) { }
    }
    static class A0 { static { stop(); } static void go() {} }
    static class A1 { static { stop(); } static void go() {} }
    static class A2 { static { stop(); } static void go() {} }
    static class A3 { static { stop(); } static void go() {} }
    static class A4 { static { stop(); } static void go() {} }
    static void initialized() { switch (how) { case 0 -> A0.go(); case 1 -> A1.go(); case 2 -> A2.go(); case 3 -> A3.go(); default -> A4.go(); } }
    static class Mine extends ClassLoader {
        protected Class<?> findClass(String n) throws ClassNotFoundException { stop(); throw new ClassNotFoundException(n); }
    }
    static void loaded() { try { Class.forName("Nothing" + how, true, new Mine()); } catch (ClassNotFoundException e) { } }
    static void reflected() { try { Pins.class.getDeclaredMethod("stop").invoke(null); } catch (ReflectiveOperationException e) { } }
    static void constructed() { try { Made.class.getDeclaredConstructor().newInstance(); } catch (ReflectiveOperationException e) { } }
    static class Made { Made() { stop(); } }
    @SuppressWarnings("removal")
    static void privileged() { java.security.AccessController.doPrivileged((java.security.PrivilegedAction<Object>) () -> { stop(); return null; }); }
    static void handled() { try { java.lang.invoke.MethodHandles.lookup().findStatic(Pins.class, "stop", java.lang.invoke.MethodType.methodType(void.class)).invoke(); } catch (Throwable e) { } }
    static void withMonitor() { Object own = new Object(); synchronized (own) { stop(); } }
    public static void main(String[] a) throws Exception {
        // A real pool may start no others for those that stay.
        System.setProperty("jdk.virtualThreadScheduler.parallelism", "60");
        System.setProperty("jdk.virtualThreadScheduler.maxPoolSize", "100");
        Runnable[] ways = {Pins::stop, Pins::withMonitor, Pins::initialized, Pins::loaded, Pins::reflected, Pins::constructed, Pins::privileged, Pins::handled};
        String[] names = {"plain", "withMonitor", "initializer", "loader", "reflected", "constructed", "privileged", "handled"}, hows = {"park", "sleep", "wait", "waitFor", "enter"};
        synchronized (MONITOR) {
            for (how = 0; how < 5; how++) for (int i = 0; i < ways.length; i++) {
                Thread t = Thread.ofVirtual().start(ways[i]);
                Thread.sleep(150);
                System.out.println(names[i] + " " + hows[how] + " " + t.getState() + (t.toString().contains("@") ? " keeps its carrier" : " leaves"));
            }
        }
        System.out.flush();
        Runtime.getRuntime().halt(0);
    }
}
