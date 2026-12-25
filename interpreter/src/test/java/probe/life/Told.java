package probe.life;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/** What a JVM tells of its threads and of itself. */
public final class Told {
    private static final Object LOCK = new Object();
    private static final ReentrantLock HELD = new ReentrantLock();

    private Told() {}

    /** Three threads, each in another kind of wait, by the management bean and by Thread. */
    public static Object waiting() throws Exception {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        StringBuilder s = new StringBuilder();
        Thread enters = new Thread(() -> {
            synchronized (LOCK) { } // on one line: HotSpot's interpreter tells the instruction after the one that waits
        }, "enters");
        Thread parks = new Thread(() -> {
            HELD.lock();
            HELD.unlock();
        }, "parks");
        Thread waits = new Thread(() -> {
            synchronized (HELD) {
                try {
                    HELD.wait();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        }, "waits");
        List<Thread> all = List.of(enters, parks, waits);
        waits.setDaemon(true);
        synchronized (LOCK) {
            HELD.lock();
            all.forEach(Thread::start);
            while (enters.getState() != Thread.State.BLOCKED || parks.getState() != Thread.State.WAITING || waits.getState() != Thread.State.WAITING) {
                Thread.sleep(1);
            }
            for (Thread t : all) {
                ThreadInfo i = bean.getThreadInfo(t.threadId());
                s.append(i.getThreadName()).append(' ').append(i.getThreadState()).append(" on ").append(i.getLockInfo().getClassName()).append(" of ").append(i.getLockOwnerName())
                        .append(' ').append(i.getStackTrace().length).append(i.isDaemon()).append(i.getPriority());
                StackTraceElement[] at = t.getStackTrace();
                s.append(" in ").append(at[at.length - 2]).append(" under ").append(at[at.length - 1]).append('\n');
            }
            Map<Thread, StackTraceElement[]> traces = Thread.getAllStackTraces();
            s.append(traces.keySet().containsAll(all)).append(traces.containsKey(Thread.currentThread())).append(traces.get(parks).length > 3);
            Thread[] in = new Thread[50];
            int n = Thread.currentThread().getThreadGroup().enumerate(in);
            s.append(Set.of(java.util.Arrays.copyOf(in, n)).containsAll(all));
            s.append(bean.getThreadCount() >= 4).append(bean.getThreadInfo(new long[] {parks.threadId(), 1L << 60})[1]);
            HELD.unlock();
        }
        synchronized (HELD) {
            HELD.notify();
        }
        for (Thread t : all) {
            t.join();
        }
        return s.append(bean.getThreadInfo(enters.threadId())).append(enters.getStackTrace().length).toString();
    }

    /** Twenty threads that each make ten: no two with one id, and what each made is what it made. */
    public static Object many() throws Exception {
        Set<Long> ids = Collections.synchronizedSet(new HashSet<>());
        Object[] made = new Object[200];
        Thread[] outer = new Thread[20];
        for (int i = 0; i < outer.length; i++) {
            int n = i;
            outer[i] = new Thread(() -> {
                Thread[] inner = new Thread[10];
                for (int j = 0; j < inner.length; j++) {
                    int m = n * 10 + j;
                    inner[j] = new Thread(() -> made[m] = new int[] {m});
                    ids.add(inner[j].threadId());
                    inner[j].start();
                }
                for (Thread t : inner) {
                    try {
                        t.join();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
            });
            ids.add(outer[i].threadId());
        }
        for (Thread t : outer) {
            t.start();
        }
        for (Thread t : outer) {
            t.join();
        }
        int right = 0;
        for (int i = 0; i < made.length; i++) {
            right += ((int[]) made[i])[0] == i ? 1 : 0;
        }
        return ids.size() + " ids, " + right + " right";
    }

    /** A stack trace through a lambda and Thread's own code. */
    public static Object trace() {
        try {
            new Thread(() -> {
                throw new IllegalStateException();
            }).run();
            return null;
        } catch (IllegalStateException e) {
            StackTraceElement[] at = e.getStackTrace();
            return at[0] + " " + at[1] + " " + at[2] + " " + at[1].getModuleName() + at[1].getModuleVersion() + at[2].getClassLoaderName();
        }
    }

    /** The system properties that any JDK has: which there are, and the values that don't go by the machine it is on. */
    public static Object properties() {
        Map<String, Object> all = new TreeMap<>();
        Set<String> there = new TreeSet<>();
        for (String name : new String[] {"java.version", "java.version.date", "java.vendor", "java.vendor.url", "java.home", "java.class.path", "java.library.path", "java.io.tmpdir",
            "java.vm.name", "java.vm.vendor", "java.vm.version", "java.vm.info", "java.runtime.name", "java.runtime.version", "os.name", "os.arch", "os.version", "user.name", "user.home", "user.dir",
            "stdout.encoding", "native.encoding", "sun.jnu.encoding", "sun.arch.data.model", "sun.cpu.endian", "java.vendor.url.bug"}) {
            if (System.getProperty(name) != null) {
                there.add(name);
            }
        }
        for (String name : new String[] {"java.specification.version", "java.specification.name", "java.specification.vendor", "java.class.version", "java.vm.specification.version",
            "java.vm.specification.name", "java.vm.specification.vendor", "file.encoding", "path.separator", "file.separator", "no.such"}) {
            all.put(name, System.getProperty(name) + "");
        }
        return there + " " + all + " " + System.getProperties().containsKey("java.class.version");
    }
}
