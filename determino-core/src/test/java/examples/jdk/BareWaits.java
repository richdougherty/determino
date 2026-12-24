package examples.jdk;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/** Threads that wait for another by asking a collection or a lock again and again, with no hint that they wait. */
public final class BareWaits {
    private BareWaits() {}

    private static int waited(Runnable waits, Runnable does) throws InterruptedException {
        Thread a = new Thread(waits), b = new Thread(does);
        a.start();
        b.start();
        a.join();
        b.join();
        return 1;
    }

    public static int run(String how) throws InterruptedException {
        switch (how) {
            case "tryLock" -> {
                Lock l = new ReentrantLock();
                Runnable r = () -> {
                    while (!l.tryLock()) {}
                    l.unlock();
                };
                return waited(r, r);
            }
            case "tryAcquire" -> {
                Semaphore s = new Semaphore(0);
                return waited(
                        () -> {
                            while (!s.tryAcquire()) {}
                        },
                        s::release);
            }
            case "poll" -> {
                ConcurrentLinkedQueue<Integer> q = new ConcurrentLinkedQueue<>();
                return waited(
                        () -> {
                            Integer got;
                            do {
                                got = q.poll();
                            } while (got == null);
                        },
                        () -> q.add(1));
            }
            case "pollFirst" -> {
                ConcurrentLinkedDeque<Integer> q = new ConcurrentLinkedDeque<>();
                return waited(
                        () -> {
                            while (q.pollFirst() == null) {}
                        },
                        () -> q.add(1));
            }
            case "isEmpty" -> {
                BlockingQueue<Integer> q = new LinkedBlockingQueue<>();
                return waited(
                        () -> {
                            while (q.isEmpty()) {}
                        },
                        () -> q.add(1));
            }
            case "containsKey" -> {
                ConcurrentHashMap<String, Integer> m = new ConcurrentHashMap<>();
                return waited(
                        () -> {
                            while (!m.containsKey("a") || m.get("a") < 2) {}
                        },
                        () -> {
                            m.put("a", 1);
                            m.put("a", 2);
                        });
            }
            case "getCount" -> {
                CountDownLatch l = new CountDownLatch(2);
                return waited(
                        () -> {
                            while (l.getCount() > 0) {}
                        },
                        () -> {
                            l.countDown();
                            l.countDown();
                        });
            }
            case "isDone" -> {
                FutureTask<Integer> f = new FutureTask<>(() -> 1);
                return waited(
                        () -> {
                            while (!f.isDone()) {}
                        },
                        f);
            }
            case "sum" -> {
                LongAdder n = new LongAdder();
                return waited(
                        () -> {
                            while (n.sum() < 1) {}
                        },
                        n::increment);
            }
            case "two queues" -> { // Neither waits for ever: what one finds is what the other has put.
                ConcurrentLinkedQueue<Integer> there = new ConcurrentLinkedQueue<>(), back = new ConcurrentLinkedQueue<>();
                return waited(
                        () -> {
                            there.add(1);
                            while (back.poll() == null) {}
                            there.add(2);
                        },
                        () -> {
                            while (there.poll() == null) {}
                            back.add(1);
                            while (there.poll() == null) {}
                        });
            }
            default -> throw new IllegalArgumentException(how);
        }
    }

    /** Loops round the same calls that aren't waiting: each turn takes something. */
    public static int works() throws InterruptedException {
        ConcurrentLinkedQueue<Integer> q = new ConcurrentLinkedQueue<>();
        for (int i = 0; i < 200; i++) {
            q.add(1);
        }
        int[] taken = new int[2];
        waited(() -> taken[0] = drained(q), () -> taken[1] = drained(q));
        return taken[0] + taken[1];
    }

    private static int drained(ConcurrentLinkedQueue<Integer> q) {
        int n = 0;
        while (q.poll() != null) {
            n++;
        }
        return n;
    }
}
