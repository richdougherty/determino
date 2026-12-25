package bugs;

import java.io.FileOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/**
 * Well-known faults of concurrent programs, each in one method with its mend: {@code mended} says which of the two it is, so the lines where
 * that word stands are all the difference. What may come out of each, and by which sentence of which document, stands in {@link PairsTest}.
 */
final class Pairs {
    private Pairs() {}

    interface Task {
        void run() throws Exception;
    }

    static Thread start(String name, Task task) {
        Thread t = new Thread(() -> {
            try {
                task.run();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, name);
        t.start();
        return t;
    }

    static int count;

    static synchronized void addOneLocked() {
        count++;
    }

    static String counter(boolean mended) throws Exception {
        Task twice = () -> {
            for (int i = 0; i < 2; i++) {
                if (mended) {
                    addOneLocked();
                } else {
                    count++;
                }
            }
        };
        Thread ann = start("Ann", twice);
        twice.run();
        ann.join();
        return "" + count;
    }

    static volatile int volatileCount;

    static String volatileCounter(boolean mended) throws Exception {
        AtomicInteger atomic = new AtomicInteger();
        Task once = () -> {
            if (mended) {
                atomic.incrementAndGet();
            } else {
                volatileCount++;
            }
        };
        Thread ann = start("Ann", once);
        once.run();
        ann.join();
        return "" + (mended ? atomic.get() : volatileCount);
    }

    /** One place for an item, and everybody who waits does so on the one monitor. */
    static final class Buffer {
        private Integer item;
        private final boolean looksAgain, wakesAll;

        Buffer(boolean looksAgain, boolean wakesAll) {
            this.looksAgain = looksAgain;
            this.wakesAll = wakesAll;
        }

        synchronized void put(int i) throws InterruptedException {
            while (item != null) {
                wait();
            }
            item = i;
            wake();
        }

        synchronized Integer take() throws InterruptedException {
            if (looksAgain) {
                while (item == null) {
                    wait();
                }
            } else if (item == null) {
                wait();
            }
            Integer i = item;
            item = null;
            wake();
            return i;
        }

        private void wake() {
            if (wakesAll) {
                notifyAll();
            } else {
                notify();
            }
        }
    }

    private static String through(Buffer b) throws Exception {
        Integer[] got = new Integer[2];
        Thread one = start("taker 1", () -> got[0] = b.take()), two = start("taker 2", () -> got[1] = b.take());
        Thread putter = start("putter", () -> b.put(1));
        b.put(2);
        putter.join();
        one.join();
        two.join();
        return got[0] == null || got[1] == null ? "took nothing" : "sum " + (got[0] + got[1]);
    }

    static String waitWithoutLoop(boolean mended) throws Exception {
        return through(new Buffer(mended, true));
    }

    static String notifyOne(boolean mended) throws Exception {
        return through(new Buffer(true, mended));
    }

    static final class Account {
        final int number;
        int money = 100;

        Account(int number) {
            this.number = number;
        }
    }

    static void transfer(Account from, Account to, int amount, boolean mended) {
        boolean swap = mended && from.number > to.number;
        synchronized (swap ? to : from) {
            synchronized (swap ? from : to) {
                from.money -= amount;
                to.money += amount;
            }
        }
    }

    static String lockOrder(boolean mended) throws Exception {
        Account a = new Account(1), b = new Account(2);
        Thread ann = start("Ann", () -> transfer(a, b, 10, mended));
        transfer(b, a, 20, mended);
        ann.join();
        return a.money + ", " + b.money;
    }

    static String getThenPut(boolean mended) throws Exception {
        ConcurrentHashMap<String, Integer> words = new ConcurrentHashMap<>(Map.of("word", 0));
        Task once = () -> {
            if (mended) {
                words.merge("word", 1, Integer::sum);
            } else {
                words.put("word", words.get("word") + 1);
            }
        };
        Thread ann = start("Ann", once);
        once.run();
        ann.join();
        return "" + words.get("word");
    }

    static Object only;

    static Object lazily() {
        if (only == null) {
            only = new Object();
        }
        return only;
    }

    static synchronized Object lazilyLocked() {
        return lazily();
    }

    static String lazyInit(boolean mended) throws Exception {
        Object[] got = new Object[1];
        Thread ann = start("Ann", () -> got[0] = mended ? lazilyLocked() : lazily());
        Object mine = mended ? lazilyLocked() : lazily();
        ann.join();
        return got[0] == mine ? "one" : "two";
    }

    static boolean done;

    static String missedSignal(boolean mended) throws Exception {
        Object lock = new Object();
        Thread ann = start("Ann", () -> {
            synchronized (lock) {
                done = true;
                lock.notifyAll();
            }
        });
        synchronized (lock) {
            if (mended) {
                while (!done) {
                    lock.wait();
                }
            } else {
                lock.wait();
            }
        }
        ann.join();
        return "went on";
    }

    static String signalOnOneCondition(boolean mended) throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Condition red = lock.newCondition(), green = mended ? lock.newCondition() : red;
        boolean[] is = new boolean[2];
        Thread waitsForRed = start("red", () -> {
            lock.lock();
            try {
                while (!is[0]) {
                    red.await();
                }
            } finally {
                lock.unlock();
            }
        });
        Thread waitsForGreen = start("green", () -> {
            lock.lock();
            try {
                while (!is[1]) {
                    green.await();
                }
                is[0] = true;
                red.signal();
            } finally {
                lock.unlock();
            }
        });
        lock.lock();
        try {
            is[1] = true;
            green.signal();
        } finally {
            lock.unlock();
        }
        waitsForRed.join();
        waitsForGreen.join();
        return "both went on";
    }

    /** Looks a value up under the read lock, and computes it once under the write lock if it isn't there. */
    static final class Cache {
        final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        final Map<String, String> map = new HashMap<>();
        int computed;

        String get(boolean letsGoFirst, boolean looksAgain) {
            lock.readLock().lock();
            String v = map.get("k");
            if (v == null && !letsGoFirst) {
                lock.writeLock().lock();
            }
            lock.readLock().unlock();
            if (v != null) {
                return v;
            }
            if (letsGoFirst) {
                lock.writeLock().lock();
            }
            try {
                v = looksAgain ? map.get("k") : null;
                if (v == null) {
                    computed++;
                    v = "K";
                    map.put("k", v);
                }
                return v;
            } finally {
                lock.writeLock().unlock();
            }
        }
    }

    static String readLockUpgraded(boolean mended) throws Exception {
        return new Cache().get(mended, true);
    }

    static String notLookedAgainUnderTheWriteLock(boolean mended) throws Exception {
        Cache c = new Cache();
        Thread ann = start("Ann", () -> c.get(true, mended));
        c.get(true, mended);
        ann.join();
        return "computed " + c.computed;
    }

    static String releasedWithoutAcquiring(boolean mended) throws Exception {
        Semaphore one = new Semaphore(1);
        AtomicInteger inside = new AtomicInteger(), most = new AtomicInteger();
        Task work = () -> {
            boolean got = one.tryAcquire();
            try {
                if (got) {
                    most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    inside.decrementAndGet();
                }
            } finally {
                if (got || !mended) {
                    one.release();
                }
            }
        };
        Thread ann = start("Ann", work), bob = start("Bob", work);
        work.run();
        ann.join();
        bob.join();
        return "at most " + most + " inside";
    }

    static int result;

    static String countedDownTooEarly(boolean mended) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        start("worker", () -> {
            if (!mended) {
                ready.countDown();
            }
            result = 42;
            if (mended) {
                ready.countDown();
            }
        });
        ready.await();
        return "" + result;
    }

    static String taskWaitsForTaskOfItsOwnPool(boolean mended) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(mended ? 2 : 1);
        Future<String> outer = pool.submit(() -> pool.submit(() -> "inner").get());
        String s = outer.get();
        pool.shutdown();
        return s;
    }

    static String shutDownTooEarly(boolean mended) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        AtomicInteger ran = new AtomicInteger();
        boolean[] refused = new boolean[1];
        Thread ann = start("Ann", () -> {
            try {
                pool.execute(ran::incrementAndGet);
            } catch (RejectedExecutionException e) {
                refused[0] = true;
            }
        });
        if (mended) {
            ann.join();
        }
        pool.shutdown();
        ann.join();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        return refused[0] ? "refused" : "ran " + ran;
    }

    static String shutDownNow(boolean mended) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        AtomicInteger ran = new AtomicInteger();
        pool.execute(ran::incrementAndGet);
        pool.execute(ran::incrementAndGet);
        if (mended) {
            pool.shutdown();
        } else {
            pool.shutdownNow();
        }
        pool.awaitTermination(1, TimeUnit.MINUTES);
        return "ran " + ran;
    }

    record Node(String value, Node next) {}

    static String pop(AtomicReference<Node> head, boolean mended) {
        while (true) {
            Node h = head.get();
            if (h == null) {
                return "nothing";
            }
            if (mended) {
                if (head.compareAndSet(h, h.next)) {
                    return h.value;
                }
            } else if (head.get() == h) {
                head.set(h.next);
                return h.value;
            }
        }
    }

    static String checkedThenSet(boolean mended) throws Exception {
        AtomicReference<Node> head = new AtomicReference<>(new Node("a", new Node("b", null)));
        String[] got = new String[1];
        Thread ann = start("Ann", () -> got[0] = pop(head, mended));
        String mine = pop(head, mended);
        ann.join();
        return mine.equals(got[0]) ? "both took " + mine : "one each";
    }

    static int x, y;

    static String optimisticReadNotValidated(boolean mended) throws Exception {
        StampedLock lock = new StampedLock();
        Thread mover = start("mover", () -> {
            long stamp = lock.writeLock();
            x++;
            y++;
            lock.unlockWrite(stamp);
        });
        long stamp = lock.tryOptimisticRead();
        int seenX = x, seenY = y;
        if (mended && !lock.validate(stamp)) {
            stamp = lock.readLock();
            seenX = x;
            seenY = y;
            lock.unlockRead(stamp);
        }
        mover.join();
        return seenX == seenY ? "a point" : "torn";
    }

    static String interruptSwallowed(boolean mended) throws Exception {
        Thread worker = start("worker", () -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    if (mended) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        });
        worker.interrupt();
        worker.join();
        return "stopped";
    }

    static String keptLockedAfterAnException(boolean mended) throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Thread ann = start("Ann", () -> {
            try {
                lock.lock();
                try {
                    Integer.parseInt("no number");
                    if (!mended) {
                        lock.unlock();
                    }
                } finally {
                    if (mended) {
                        lock.unlock();
                    }
                }
            } catch (NumberFormatException e) {
                // the caller goes on without the number
            }
        });
        lock.lock();
        lock.unlock();
        ann.join();
        return "went on";
    }

    static String askedThenTaken(boolean mended) throws Exception {
        List<String> tickets = Collections.synchronizedList(new ArrayList<>(List.of("the last ticket")));
        Task buy = () -> {
            if (mended) {
                synchronized (tickets) {
                    if (!tickets.isEmpty()) {
                        tickets.remove(0);
                    }
                }
            } else if (!tickets.isEmpty()) {
                tickets.remove(0);
            }
        };
        String[] said = {"fine"};
        Thread ann = start("Ann", () -> {
            try {
                buy.run();
            } catch (IndexOutOfBoundsException e) {
                said[0] = "sold twice";
            }
        });
        try {
            buy.run();
        } catch (IndexOutOfBoundsException e) {
            said[0] = "sold twice";
        }
        ann.join();
        return said[0];
    }

    static boolean stop;
    static volatile boolean volatileStop;

    static String stopFlag(boolean mended) throws Exception {
        Thread worker = start("worker", () -> {
            while (mended ? !volatileStop : !stop) {}
        });
        if (mended) {
            volatileStop = true;
        } else {
            stop = true;
        }
        worker.join();
        return "stopped";
    }

    static int data;
    static boolean ready;
    static volatile boolean volatileReady;

    static String flagBeforeData(boolean mended) throws Exception {
        Thread writer = start("writer", () -> {
            data = 42;
            if (mended) {
                volatileReady = true;
            } else {
                ready = true;
            }
        });
        String seen = (mended ? volatileReady : ready) ? "ready, " + data : "not ready";
        writer.join();
        return seen;
    }

    static String oneRead(boolean mended) throws Exception {
        ServerSocket server = new ServerSocket(7779);
        Thread ann = start("Ann", () -> {
            try (Socket c = server.accept()) {
                c.getOutputStream().write("hello".getBytes());
            }
        });
        String got;
        try (Socket c = new Socket("127.0.0.1", 7779)) {
            byte[] bytes = new byte[5];
            int n = mended ? c.getInputStream().readNBytes(bytes, 0, 5) : c.getInputStream().read(bytes);
            got = new String(bytes, 0, n);
        }
        ann.join();
        return got;
    }

    static void save(boolean mended) throws IOException {
        Path next = Path.of("saved.new");
        try (FileOutputStream out = new FileOutputStream(next.toFile())) {
            out.write('A');
            if (mended) {
                out.getFD().sync();
            }
        }
        Files.move(next, Path.of("saved"), StandardCopyOption.ATOMIC_MOVE);
    }

    static String savedWithoutSync() throws IOException {
        save(false);
        return "saved";
    }

    static String savedWithSync() throws IOException {
        save(true);
        return "saved";
    }

    /** Run by the machine when the power is back after a failure, in a world with {@code crash}. */
    static String recover() throws IOException {
        Path file = Path.of("saved");
        return !Files.exists(file) ? "not saved yet" : Files.size(file) == 0 ? "an empty file" : "saved";
    }
}
