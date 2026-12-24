package examples;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Two threads whose order shows only in what no step of theirs tells: which got which number, whose name an object goes by,
 * what a class loader did for the JVM. Each has two outcomes, unless it says.
 */
public class UnseenOrders {
    private static volatile int before;
    private static volatile int loaded;

    private static String two(Supplier<Object> a, Supplier<Object> b) throws InterruptedException {
        Object[] saw = new Object[2];
        Thread t = new Thread(() -> saw[0] = a.get(), "A"), u = new Thread(() -> saw[1] = b.get(), "B");
        t.start();
        u.start();
        t.join();
        u.join();
        return saw[0] + " " + saw[1];
    }

    public static String threadNames() throws InterruptedException {
        return two(() -> new Thread().getName(), () -> new Thread().getName());
    }

    /** After a step that nothing races with, which is then the step passed over. */
    public static String threadNamesLater() throws InterruptedException {
        return two(
                () -> {
                    int step = before;
                    return new Thread().getName();
                },
                () -> new Thread().getName());
    }

    public static String threadIds() throws InterruptedException {
        return two(() -> new Thread("x").getId(), () -> new Thread("y").getId());
    }

    private static class HasThread {
        static final Thread MADE = new Thread();
    }

    public static String threadOfAClass() throws InterruptedException {
        return two(() -> HasThread.MADE.getName(), () -> new Thread().getName());
    }

    public static String daemon() throws InterruptedException {
        Thread t = new Thread("x");
        return two(
                () -> {
                    t.setDaemon(true);
                    return "";
                },
                () -> t.isDaemon());
    }

    public static String handler() {
        Thread t = new Thread("x");
        t.start();
        return "" + (t.getUncaughtExceptionHandler() == null);
    }

    public static String group() throws InterruptedException {
        Thread t = new Thread("x");
        t.start();
        return two(
                () -> {
                    int step = before;
                    return t.getThreadGroup() == null;
                },
                () -> "");
    }

    public static String startedCount() throws InterruptedException {
        return two(
                () -> {
                    new Thread("x").start();
                    return "";
                },
                () -> {
                    int step = before;
                    return ManagementFactory.getThreadMXBean().getTotalStartedThreadCount();
                });
    }

    private static class Box {
        volatile int f;
    }

    /** An object's hash goes by its name, and that by who first used it. */
    public static String hash() throws InterruptedException {
        Box box = new Box();
        return two(() -> System.identityHashCode(box), () -> box.f = 1);
    }

    public static String toStringOfALock() throws InterruptedException {
        Object lock = new Object();
        return two(lock::toString, () -> {
            synchronized (lock) {
                return "";
            }
        });
    }

    public static class Asks implements Supplier<Object> {
        @Override
        public Object get() {
            return Asked.value();
        }
    }

    public static class Asked {
        static int value() {
            return 1;
        }
    }

    /** Loads the two classes above itself, and counts the second, which the JVM asks it for. */
    private static class Loader extends ClassLoader {
        Loader() {
            super(UnseenOrders.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals(Asks.class.getName()) && !name.equals(Asked.class.getName())) {
                return super.loadClass(name, resolve);
            }
            synchronized (this) {
                Class<?> c = findLoadedClass(name);
                if (c != null) {
                    return c;
                }
                if (name.equals(Asked.class.getName())) {
                    loaded++;
                }
                try (InputStream in = UnseenOrders.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
                    byte[] b = in.readAllBytes();
                    return defineClass(name, b, 0, b.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static String loader() throws Exception {
        Supplier<Object> asks = (Supplier<Object>)
                new Loader().loadClass(Asks.class.getName()).getConstructor().newInstance();
        return two(asks, () -> loaded);
    }

    private static volatile int number;

    /** The numbers of two threads that two others make, one of which a third may look at. Three outcomes. */
    public static String numberThatAThirdSees() throws InterruptedException {
        int[] saw = new int[1];
        Thread a = new Thread(() -> saw[0] = number, "A");
        Thread b = new Thread(() -> number = 1 + new Thread().getName().charAt("Thread-".length()) - '0', "B");
        Thread c = new Thread(() -> new Thread(), "C");
        a.start();
        b.start();
        c.start();
        a.join();
        b.join();
        c.join();
        return "" + saw[0];
    }

    private static final class Message {
        int sent, ready;
        String reader = "none", other = "none";
    }

    /**
     * The reader makes a thread only if it sees the second write and not the first, as weak memory allows; another thread
     * makes one too. What the reader does after its last read depends on which write the read sees. Three outcomes.
     */
    public static String numberAfterAStaleRead() throws InterruptedException {
        Message m = new Message();
        Thread reader = new Thread(
                () -> {
                    if (m.ready == 1 && m.sent == 0) {
                        m.reader = new Thread().getName();
                    }
                    int more = number;
                    more = number;
                },
                "reader");
        Thread other = new Thread(
                () -> {
                    m.other = new Thread().getName();
                    int more = number;
                    more = number;
                },
                "other");
        reader.start();
        other.start();
        m.sent = 1;
        m.ready = 1;
        reader.join();
        other.join();
        return m.reader + " " + m.other;
    }

    /** The same where the reader's choice is a weak compare-and-set's, which may fail with no one near. Three outcomes. */
    public static String numberAfterAWeakFailure() throws InterruptedException {
        AtomicInteger flag = new AtomicInteger();
        Message m = new Message();
        Thread setter = new Thread(
                () -> {
                    if (!flag.weakCompareAndSetPlain(0, 0)) {
                        m.reader = new Thread().getName();
                    }
                    int more = number;
                    more = number;
                },
                "setter");
        Thread other = new Thread(
                () -> {
                    m.other = new Thread().getName();
                    int more = number;
                    more = number;
                },
                "other");
        setter.start();
        other.start();
        setter.join();
        other.join();
        return m.reader + " " + m.other;
    }

    /**
     * The hash of a lock that two threads took: a number that goes by which of them took it first. It takes arguments so
     * that it isn't one of the recorded examples, as a search may miss one of its outcomes ({@code UnseenOrdersTest}).
     */
    public static String hashOfALockTwoTook(String first, String second) throws InterruptedException {
        Object lock = new Object();
        Runnable takes = () -> {
            int before = number;
            synchronized (lock) {
                before = number;
            }
        };
        Thread a = new Thread(takes, first);
        Thread b = new Thread(takes, second);
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + System.identityHashCode(lock);
    }
}
