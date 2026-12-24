package examples.jdk;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;

/**
 * Small programs written as text: threads apart by {@code |}, each a list of calls on things of the JDK's that all of them
 * share ({@link #call}). Most say little of what else they touch: the next thread number or seed, a property, a class's
 * first use, whether an object was collected.
 */
public final class SharedEffects {
    private SharedEffects() {}

    /** Calls whose steps say what they touch, in the default edition: a search leaves out most orders of these. */
    public static final List<String> TOLD = List.of(
            "a",
            "a++",
            "active",
            "alive0",
            "cas",
            "cd",
            "cd?",
            "cdW",
            "cf",
            "cf=",
            "cfG",
            "cfT",
            "cfX",
            "drop",
            "enq",
            "exT",
            "fmt",
            "ft",
            "ft=",
            "ftX",
            "gc",
            "getN",
            "hashNew",
            "hashShared",
            "idleA",
            "idleP?",
            "idleS",
            "init1",
            "init2",
            "intern",
            "intrd",
            "isIntr",
            "loc",
            "log",
            "log=",
            "ls",
            "math",
            "ms",
            "nano",
            "notify",
            "one",
            "one?",
            "oneX",
            "park",
            "ph",
            "ph+",
            "phA",
            "port",
            "prop",
            "prop=",
            "propX",
            "rq",
            "sem",
            "sem+",
            "sem-",
            "shortJ",
            "shortS",
            "shortSt",
            "sleep",
            "state0",
            "state1",
            "stdT",
            "sync",
            "tid",
            "tlr",
            "tm=",
            "tmX",
            "tname",
            "trace0",
            "traces",
            "ueh",
            "ueh=",
            "unp",
            "uuid",
            "v",
            "v=",
            "waitT",
            "wcas",
            "weak",
            "weakX",
            "x",
            "x=",
            "yield");

    /** Calls into code that isn't stepped inside, taken to touch anything: a search leaves out little around one. */
    public static final List<String> ANYTHING = List.of(
            "rand", "rndS", "props", "out=", "out", "sysout", "chm=", "chm", "chmN", "chmS", "chmP", "chmC", "chmX",
            "clq=", "clq", "clqN", "cslm=", "cslm", "cow=", "cow", "add=", "add", "intr", "idleP", "free", "loc=",
            "tz=", "tz", "setOut", "f=", "f+", "f", "f?", "fX", "fM", "tmp", "mv", "lock", "tryL", "isL", "lStr", "sb=",
            "sb", "ht=", "ht", "vec=", "vec", "sm=", "sm", "st", "stW", "rwR", "rwW", "abq=", "abq", "abqT", "asr=",
            "asr", "ltq=", "ltq", "ltqT", "pbq=", "pbq", "gmax=", "gmax", "setN", "holds", "secR", "hook", "hookX",
            "dump");

    static final AtomicInteger FIRST = new AtomicInteger();

    private static final class First1 {
        static final int N = FIRST.incrementAndGet();
    }

    private static final class First2 {
        static final int N = 10 * FIRST.incrementAndGet();
    }

    private static final class Shared {
        int x;
        volatile int v;
        final Thread[] ts = new Thread[4];
        final AtomicInteger a = new AtomicInteger();
        final AtomicInteger w = new AtomicInteger();
        final Object shared = new Object();
        final ConcurrentHashMap<Object, Object> chm = new ConcurrentHashMap<>();
        final ConcurrentLinkedQueue<Object> clq = new ConcurrentLinkedQueue<>();
        final ConcurrentSkipListMap<Integer, Object> cslm = new ConcurrentSkipListMap<>();
        final CopyOnWriteArrayList<Object> cow = new CopyOnWriteArrayList<>();
        final LongAdder adder = new LongAdder();
        final ReentrantLock lock = new ReentrantLock();
        final Semaphore sem = new Semaphore(1);
        final CompletableFuture<Integer> cf = new CompletableFuture<>();
        final CountDownLatch latch = new CountDownLatch(2);
        final StringBuffer sb = new StringBuffer();
        final Hashtable<Object, Object> ht = new Hashtable<>();
        final Phaser ph = new Phaser(1);
        final StampedLock st = new StampedLock();
        final ReentrantReadWriteLock rw = new ReentrantReadWriteLock();
        final ArrayBlockingQueue<Integer> abq = new ArrayBlockingQueue<>(1);
        final FutureTask<Integer> ft = new FutureTask<>(() -> 5);
        final Map<Object, Object> sm = Collections.synchronizedMap(new HashMap<>());
        final ThreadGroup g = new ThreadGroup("gg");
        final Thread idle = new Thread(() -> {}, "idle");
        final Thread short1 = new Thread(
                () -> {
                    x = 7;
                },
                "short");
        final Vector<Object> vec = new Vector<>();
        Timer timer;
        java.util.logging.Logger log;
        final Random rnd = new Random(1);
        final AtomicStampedReference<Integer> asr = new AtomicStampedReference<>(0, 0);
        final LinkedTransferQueue<Integer> ltq = new LinkedTransferQueue<>();
        final PriorityBlockingQueue<Integer> pbq = new PriorityBlockingQueue<>();
        final Exchanger<Integer> ex = new Exchanger<>();
        ExecutorService one;
        ByteArrayOutputStream bytes;
        PrintStream out;
        ReferenceQueue<Object> rq;
        Object strong;
        WeakReference<Object> weak;
        Path dir;

        Shared(String program) throws Exception {
            // Only what is asked for, of what takes long to make.
            if (uses(program, "tm")) {
                timer = new Timer("tm", true);
            }
            if (uses(program, "log")) {
                log = java.util.logging.Logger.getLogger("hh");
            }
            if (uses(program, "one")) {
                one = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "one");
                    t.setDaemon(true);
                    return t;
                });
            }
            if (uses(program, "out") || uses(program, "setOut")) {
                bytes = new ByteArrayOutputStream();
                out = new PrintStream(bytes, true);
            }
            if (uses(program, "drop") || uses(program, "weak") || uses(program, "enq") || uses(program, "rq")) {
                rq = new ReferenceQueue<>();
                strong = new Object();
                weak = new WeakReference<>(strong, rq);
            }
            if (uses(program, "f") || uses(program, "ls") || uses(program, "mv")) {
                dir = Files.createTempDirectory("h");
            }
        }

        private static boolean uses(String program, String call) {
            return ("," + program.replace('|', ',')).contains("," + call);
        }
    }

    /** Makes the call: what it gave is part of the program's outcome. */
    private static Object call(String name, Shared e) throws Exception {
        switch (name) {
            case "x=" -> {
                e.x = 1;
                return "";
            }
            case "x" -> {
                return e.x;
            }
            case "v=" -> {
                e.v = 1;
                return "";
            }
            case "v" -> {
                return e.v;
            }
            case "a++" -> {
                return e.a.incrementAndGet();
            }
            case "wcas" -> {
                return e.w.weakCompareAndSetPlain(0, 1);
            }
            case "cas" -> {
                return e.w.compareAndSet(0, 1);
            }
            case "sync" -> {
                synchronized (e.shared) {
                    return ++e.x;
                }
            }
            case "hashNew" -> {
                return new Object().hashCode();
            }
            case "hashShared" -> {
                return e.shared.hashCode();
            }
            case "tname" -> {
                return new Thread(() -> {}).getName();
            }
            case "tid" -> {
                return new Thread(() -> {}, "z").threadId();
            }
            case "rand" -> {
                return new Random().nextInt();
            }
            case "rndS" -> {
                return e.rnd.nextInt(9);
            }
            case "uuid" -> {
                return UUID.randomUUID();
            }
            case "math" -> {
                return Math.random();
            }
            case "tlr" -> {
                return ThreadLocalRandom.current().nextInt();
            }
            case "prop=" -> {
                return System.setProperty("k", "1");
            }
            case "prop" -> {
                return System.getProperty("k");
            }
            case "propX" -> {
                return System.clearProperty("k");
            }
            case "props" -> {
                return System.getProperties().containsKey("k");
            }
            case "out=" -> {
                e.out.println("p");
                return "";
            }
            case "out" -> {
                return e.bytes.size();
            }
            case "sysout" -> {
                System.out.println(Thread.currentThread().getName());
                return "";
            }
            case "chm=" -> {
                return e.chm.put(1, 1);
            }
            case "chm" -> {
                return e.chm.get(1);
            }
            case "chmN" -> {
                return e.chm.size();
            }
            case "chmS" -> {
                return e.chm.toString();
            }
            case "chmP" -> {
                return e.chm.putIfAbsent(1, 2);
            }
            case "chmC" -> {
                return e.chm.compute(1, (k, v) -> v == null ? 3 : 4);
            }
            case "chmX" -> {
                return e.chm.remove(1);
            }
            case "clq=" -> {
                return e.clq.add(1);
            }
            case "clq" -> {
                return e.clq.poll();
            }
            case "clqN" -> {
                return e.clq.size();
            }
            case "cslm=" -> {
                return e.cslm.put(1, 1);
            }
            case "cslm" -> {
                return e.cslm.firstEntry();
            }
            case "cow=" -> {
                return e.cow.addIfAbsent(1);
            }
            case "cow" -> {
                return e.cow.toString();
            }
            case "add=" -> {
                e.adder.increment();
                return "";
            }
            case "add" -> {
                return e.adder.sum();
            }
            case "init1" -> {
                return First1.N;
            }
            case "init2" -> {
                return First2.N;
            }
            case "nano" -> {
                return System.nanoTime();
            }
            case "ms" -> {
                return System.currentTimeMillis();
            }
            case "sleep" -> {
                Thread.sleep(1);
                return "";
            }
            case "yield" -> {
                Thread.yield();
                return "";
            }
            case "intr" -> {
                e.ts[0].interrupt();
                return "";
            }
            case "isIntr" -> {
                return e.ts[0].isInterrupted();
            }
            case "intrd" -> {
                return Thread.interrupted();
            }
            case "state0" -> {
                return e.ts[0].getState();
            }
            case "state1" -> {
                return e.ts[1].getState();
            }
            case "alive0" -> {
                return e.ts[0].isAlive();
            }
            case "active" -> {
                return Thread.activeCount();
            }
            case "traces" -> {
                return Thread.getAllStackTraces().size();
            }
            case "trace0" -> {
                return e.ts[0].getStackTrace().length > 0;
            }
            case "idleS" -> {
                try {
                    e.idle.start();
                    return "s";
                } catch (IllegalThreadStateException x) {
                    return "itse";
                }
            }
            case "idleA" -> {
                return e.idle.isAlive();
            }
            case "idleP" -> {
                e.idle.setPriority(3);
                return "";
            }
            case "idleP?" -> {
                return e.idle.getPriority();
            }
            case "shortS" -> {
                try {
                    e.short1.start();
                    return "s";
                } catch (IllegalThreadStateException x) {
                    return "itse";
                }
            }
            case "shortSt" -> {
                return e.short1.getState();
            }
            case "shortJ" -> {
                e.short1.join(5);
                return e.x;
            }
            case "drop" -> {
                e.strong = null;
                return "";
            }
            case "gc" -> {
                System.gc();
                return "";
            }
            case "weak" -> {
                return e.weak.get() != null;
            }
            case "weakX" -> {
                e.weak.clear();
                return "";
            }
            case "enq" -> {
                return e.weak.enqueue();
            }
            case "rq" -> {
                return e.rq.poll() != null;
            }
            case "free" -> {
                return Runtime.getRuntime().freeMemory();
            }
            case "loc=" -> {
                Locale.setDefault(Locale.FRANCE);
                return "";
            }
            case "loc" -> {
                return Locale.getDefault();
            }
            case "fmt" -> {
                return String.format("%.1f", 1.5);
            }
            case "tz=" -> {
                TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
                return "";
            }
            case "tz" -> {
                return TimeZone.getDefault().getID();
            }
            case "setOut" -> {
                System.setOut(e.out);
                return "";
            }
            case "f=" -> {
                Files.writeString(e.dir.resolve("f"), "ab");
                return "";
            }
            case "f+" -> {
                Files.writeString(e.dir.resolve("f"), "c", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                return "";
            }
            case "f" -> {
                try {
                    return Files.readString(e.dir.resolve("f"));
                } catch (NoSuchFileException x) {
                    return "none";
                }
            }
            case "f?" -> {
                return Files.exists(e.dir.resolve("f"));
            }
            case "fX" -> {
                return Files.deleteIfExists(e.dir.resolve("f"));
            }
            case "ls" -> {
                try (var s = Files.list(e.dir)) {
                    return s.count();
                }
            }
            case "fM" -> {
                try {
                    return Files.getLastModifiedTime(e.dir.resolve("f")).toMillis();
                } catch (NoSuchFileException x) {
                    return "none";
                }
            }
            case "tmp" -> {
                return Files.createTempFile("p", "s").getFileName();
            }
            case "mv" -> {
                try {
                    Files.move(e.dir.resolve("f"), e.dir.resolve("g"), StandardCopyOption.REPLACE_EXISTING);
                    return "";
                } catch (NoSuchFileException x) {
                    return "none";
                }
            }
            case "lock" -> {
                e.lock.lock();
                try {
                    return ++e.x;
                } finally {
                    e.lock.unlock();
                }
            }
            case "tryL" -> {
                if (e.lock.tryLock()) {
                    e.lock.unlock();
                    return "y";
                }
                return "n";
            }
            case "isL" -> {
                return e.lock.isLocked();
            }
            case "lStr" -> {
                return e.lock.hasQueuedThreads();
            }
            case "sem-" -> {
                return e.sem.tryAcquire();
            }
            case "sem+" -> {
                e.sem.release();
                return "";
            }
            case "sem" -> {
                return e.sem.availablePermits();
            }
            case "cf=" -> {
                return e.cf.complete(1);
            }
            case "cfX" -> {
                return e.cf.completeExceptionally(new RuntimeException());
            }
            case "cf" -> {
                return e.cf.isDone();
            }
            case "cfG" -> {
                try {
                    return e.cf.getNow(0);
                } catch (CompletionException x) {
                    return "x";
                }
            }
            case "cfT" -> {
                e.cf.whenComplete((a, b) -> e.a.addAndGet(10));
                return e.a.get();
            }
            case "cd" -> {
                e.latch.countDown();
                return "";
            }
            case "cd?" -> {
                return e.latch.getCount();
            }
            case "cdW" -> {
                return e.latch.await(1, TimeUnit.MILLISECONDS);
            }
            case "sb=" -> {
                e.sb.append("q");
                return "";
            }
            case "sb" -> {
                return e.sb.toString();
            }
            case "ht=" -> {
                return e.ht.put(1, 1);
            }
            case "ht" -> {
                return e.ht.size();
            }
            case "vec=" -> {
                return e.vec.add(1);
            }
            case "vec" -> {
                return e.vec.toString();
            }
            case "sm=" -> {
                return e.sm.put(1, 1);
            }
            case "sm" -> {
                return e.sm.size();
            }
            case "ph+" -> {
                return e.ph.register();
            }
            case "ph" -> {
                return e.ph.getRegisteredParties();
            }
            case "phA" -> {
                try {
                    return e.ph.arrive();
                } catch (IllegalStateException x) {
                    return "ise";
                }
            }
            case "st" -> {
                long s = e.st.tryOptimisticRead();
                int a = e.a.get();
                return s != 0 && e.st.validate(s) ? a : "inv";
            }
            case "stW" -> {
                long s = e.st.writeLock();
                e.a.incrementAndGet();
                e.st.unlockWrite(s);
                return "";
            }
            case "rwR" -> {
                e.rw.readLock().lock();
                int c = e.rw.getReadLockCount();
                e.rw.readLock().unlock();
                return c;
            }
            case "rwW" -> {
                boolean b = e.rw.writeLock().tryLock();
                if (b) e.rw.writeLock().unlock();
                return b;
            }
            case "abq=" -> {
                return e.abq.offer(1);
            }
            case "abq" -> {
                return e.abq.poll();
            }
            case "abqT" -> {
                return e.abq.poll(1, TimeUnit.MILLISECONDS);
            }
            case "ft=" -> {
                e.ft.run();
                return "";
            }
            case "ftX" -> {
                return e.ft.cancel(false);
            }
            case "ft" -> {
                return e.ft.isDone() + " " + e.ft.isCancelled();
            }
            case "tm=" -> {
                e.timer.schedule(
                        new TimerTask() {
                            public void run() {
                                e.a.addAndGet(100);
                            }
                        },
                        1);
                return "";
            }
            case "tmX" -> {
                e.timer.cancel();
                return "";
            }
            case "log=" -> {
                e.log.setLevel(java.util.logging.Level.OFF);
                return "";
            }
            case "log" -> {
                return e.log.isLoggable(java.util.logging.Level.INFO);
            }
            case "ueh=" -> {
                Thread.setDefaultUncaughtExceptionHandler((a, b) -> {});
                return "";
            }
            case "ueh" -> {
                return Thread.getDefaultUncaughtExceptionHandler() != null;
            }
            case "asr=" -> {
                return e.asr.compareAndSet(0, 1, 0, 1);
            }
            case "asr" -> {
                return e.asr.getStamp();
            }
            case "ltq=" -> {
                return e.ltq.tryTransfer(1);
            }
            case "ltq" -> {
                return e.ltq.poll();
            }
            case "ltqT" -> {
                return e.ltq.poll(1, TimeUnit.MILLISECONDS);
            }
            case "pbq=" -> {
                return e.pbq.add(1);
            }
            case "pbq" -> {
                return e.pbq.poll();
            }
            case "exT" -> {
                try {
                    return e.ex.exchange(1, 1, TimeUnit.MILLISECONDS);
                } catch (TimeoutException x) {
                    return "to";
                }
            }
            case "one" -> {
                e.one.execute(() -> e.a.addAndGet(7));
                return "";
            }
            case "oneX" -> {
                e.one.shutdown();
                return "";
            }
            case "one?" -> {
                return e.one.isTerminated();
            }
            case "a" -> {
                return e.a.get();
            }
            case "gmax=" -> {
                e.g.setMaxPriority(2);
                return "";
            }
            case "gmax" -> {
                return e.g.getMaxPriority();
            }
            case "setN" -> {
                e.ts[0].setName("nn");
                return "";
            }
            case "getN" -> {
                return e.ts[0].getName();
            }
            case "port" -> {
                try (var s = new java.net.ServerSocket(0)) {
                    return s.getLocalPort();
                }
            }
            case "park" -> {
                LockSupport.parkNanos(1000);
                return "";
            }
            case "unp" -> {
                LockSupport.unpark(e.ts[0]);
                return "";
            }
            case "notify" -> {
                synchronized (e.shared) {
                    e.shared.notifyAll();
                }
                return "";
            }
            case "waitT" -> {
                synchronized (e.shared) {
                    e.shared.wait(1);
                }
                return "";
            }
            case "holds" -> {
                return e.lock.getHoldCount();
            }
            case "secR" -> {
                return new java.security.SecureRandom().nextInt();
            }
            case "intern" -> {
                return ("a" + e.x).intern() == "a0";
            }
            case "hook" -> {
                try {
                    Runtime.getRuntime().addShutdownHook(e.idle);
                    return "y";
                } catch (IllegalArgumentException x) {
                    return "n";
                }
            }
            case "hookX" -> {
                return Runtime.getRuntime().removeShutdownHook(e.idle);
            }
            case "dump" -> {
                return java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount();
            }
            case "stdT" -> {
                return java.time.Instant.now();
            }
            default -> throw new IllegalArgumentException(name);
        }
    }

    public static String run(String program) throws Exception {
        Shared e = new Shared(program);
        String[] threads = program.split("\\|");
        String[] got = new String[threads.length];
        for (int i = 0; i < threads.length; i++) {
            int at = i;
            String[] calls = threads[i].split(",");
            // No collector of text that the threads would share, nor a call that touches anything: they hide what isn't
            // told.
            e.ts[i] = new Thread(
                    () -> {
                        String said = "";
                        for (String call : calls) {
                            Object r;
                            try {
                                r = call(call, e);
                            } catch (Throwable t) {
                                r = t.getClass().getSimpleName();
                            }
                            said = said + r + " ";
                        }
                        got[at] = said;
                    },
                    "T" + i);
        }
        for (int i = 0; i < threads.length; i++) {
            e.ts[i].start();
        }
        for (int i = 0; i < threads.length; i++) {
            e.ts[i].join();
        }
        return Arrays.toString(got);
    }
}
