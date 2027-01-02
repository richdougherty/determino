import java.lang.reflect.*;
import java.util.*;

/** The frames of threads with the monitors that each has, and what it is blocked on. */
public class LocksOfFrames {
    static Object a = new StringBuilder(), b = new ArrayList<Object>(), c = new Random();
    static String name(Object o) { return o == null ? "null" : o instanceof Class ? "" + o : o.getClass().getSimpleName(); }

    static void show(String what, Thread t) throws Exception {
        Method m = Class.forName("dalvik.system.VMStack").getDeclaredMethod("getAnnotatedThreadStackTrace", Thread.class);
        m.setAccessible(true);
        Object[] all = (Object[]) m.invoke(null, t);
        System.out.println(what + " " + t.getState() + (all == null ? " nothing" : ""));
        if (all == null) return;
        for (Object e : all) {
            StringBuilder s = new StringBuilder("  ");
            for (String n : new String[] {"stackTraceElement", "heldLocks", "blockedOn"}) {
                Field f = e.getClass().getDeclaredField(n);
                f.setAccessible(true);
                Object v = f.get(e);
                if (v instanceof Object[] o) for (Object x : o) s.append(" holds ").append(name(x));
                else if (v != null) s.append(" ").append(n.equals("blockedOn") ? "blocked on " + name(v) : v);
            }
            System.out.println(s);
        }
    }

    synchronized void method() throws Exception { synchronized (b) { synchronized (c) { enters(); } } }
    void enters() throws Exception { synchronized (a) { System.out.println("in"); } }
    static synchronized void ofClass(Object on) throws Exception { synchronized (a) { synchronized (b) { b.wait(); } } }
    static synchronized void enteredLate() { }

    static Thread start(String name, Thread.State until, java.util.concurrent.Callable<?> r) throws Exception {
        Thread t = new Thread(() -> { try { r.call(); } catch (Exception e) { System.out.println(e); } }, name);
        t.start();
        while (t.getState() != until) Thread.sleep(1);
        return t;
    }

    public static void main(String[] args) throws Exception {
        Thread t;
        synchronized (a) {
            t = start("one", Thread.State.BLOCKED, () -> { new LocksOfFrames().method(); return 0; });
            show("blocked", t);
        }
        t.join();
        t = start("two", Thread.State.WAITING, () -> { ofClass(0); return 0; });
        show("waits", t);
        synchronized (b) { b.notify(); }
        t.join();
        synchronized (LocksOfFrames.class) {
            t = start("three", Thread.State.BLOCKED, () -> { enteredLate(); return 0; });
            show("method", t);
            show("self", Thread.currentThread());
        }
        t.join();
        show("ended", t);
        t = start("four", Thread.State.TIMED_WAITING, () -> { synchronized (a) { Thread.sleep(200); } return 0; });
        show("sleeps", t);
        t.join();
        Object lock = new java.util.concurrent.locks.ReentrantLock();
        t = start("five", Thread.State.WAITING, () -> { synchronized (a) { java.util.concurrent.locks.LockSupport.park(lock); } return 0; });
        show("parks", t);
        java.util.concurrent.locks.LockSupport.unpark(t);
        t.join();
    }
}
