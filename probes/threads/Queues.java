// flags: ; seconds: 120; arguments: monitor | notifyAll | notify | lock | signalAll | overtake | priorities
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Who gets a lock next? Five threads, 0 to 4, come one after another, each blocked before the next one comes. The parts:
 * <ul>
 * <li>monitor: blocked at a monitor, which is then let go; the order in which they get it
 * <li>notifyAll, notify: in Object.wait, then one notifyAll, or five notify while the monitor is held
 * <li>lock, signalAll: the same with a ReentrantLock that isn't fair, and its Condition
 * <li>overtake: one thread waits for a lock whose owner lets go and locks again at once; which of them has it first?
 * <li>priorities: two threads that only count, with priorities 10 and 1; how much does each get? Says something on one processor only
 * </ul>
 */
public class Queues {
    private static final int THREADS = 5;

    private interface Body {
        void run(int me) throws Exception;
    }

    private interface Round {
        void run(List<Integer> order) throws Exception;
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "monitor" -> orders(args[0], order -> {
                Object monitor = new Object();
                List<Thread> threads;
                synchronized (monitor) {
                    threads = comeInTurn(Thread.State.BLOCKED, me -> {
                        synchronized (monitor) {
                            order.add(me);
                        }
                    });
                }
                join(threads);
            });
            case "notifyAll", "notify" -> orders(args[0], order -> {
                Object monitor = new Object();
                List<Thread> threads = comeInTurn(Thread.State.WAITING, me -> {
                    synchronized (monitor) {
                        monitor.wait();
                        order.add(me);
                    }
                });
                synchronized (monitor) {
                    if (args[0].equals("notifyAll")) {
                        monitor.notifyAll();
                    } else {
                        for (int i = 0; i < THREADS; i++) {
                            monitor.notify();
                        }
                    }
                }
                join(threads);
            });
            case "lock" -> orders(args[0], order -> {
                ReentrantLock lock = new ReentrantLock();
                lock.lock();
                List<Thread> threads = comeInTurn(Thread.State.WAITING, me -> {
                    lock.lock();
                    order.add(me);
                    lock.unlock();
                });
                lock.unlock();
                join(threads);
            });
            case "signalAll" -> orders(args[0], order -> {
                ReentrantLock lock = new ReentrantLock();
                Condition condition = lock.newCondition();
                List<Thread> threads = comeInTurn(Thread.State.WAITING, me -> {
                    lock.lock();
                    condition.await();
                    order.add(me);
                    lock.unlock();
                });
                lock.lock();
                condition.signalAll();
                lock.unlock();
                join(threads);
            });
            case "overtake" -> {
                overtakeAtMonitor(2000);
                overtakeAtLock(2000);
            }
            case "priorities" -> priorities();
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static void orders(String part, Round round) throws Exception {
        int rounds = 200;
        Map<String, Integer> orders = new HashMap<>();
        for (int k = 0; k < rounds; k++) {
            List<Integer> order = Collections.synchronizedList(new ArrayList<>());
            round.run(order);
            orders.merge(order.toString(), 1, Integer::sum);
        }
        var most = orders.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(4).toList();
        System.out.println(part + ": " + orders.size() + " orders in " + rounds + " rounds, most often " + most);
    }

    private static List<Thread> comeInTurn(Thread.State blocked, Body body) throws Exception {
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            int me = i;
            threads.add(waiting(blocked, () -> {
                try {
                    body.run(me);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }));
        }
        return threads;
    }

    /** Starts a thread and returns when it waits; the millisecond more lets it get from that state into its queue. */
    private static Thread waiting(Thread.State blocked, Runnable body) throws Exception {
        Thread t = new Thread(body);
        t.start();
        while (t.getState() != blocked) {
            Thread.sleep(0, 100_000);
        }
        Thread.sleep(1);
        return t;
    }

    private static void join(List<Thread> threads) throws Exception {
        for (Thread t : threads) {
            t.join();
        }
    }

    private static void overtakeAtMonitor(int rounds) throws Exception {
        int waiterFirst = 0;
        for (int k = 0; k < rounds; k++) {
            Object monitor = new Object();
            boolean[] had = new boolean[1];
            Thread waiter;
            synchronized (monitor) {
                waiter = waiting(Thread.State.BLOCKED, () -> {
                    synchronized (monitor) {
                        had[0] = true;
                    }
                });
            }
            synchronized (monitor) {
                waiterFirst += had[0] ? 1 : 0;
            }
            waiter.join();
        }
        System.out.println("overtake, monitor: the waiting thread was first in " + waiterFirst + " of " + rounds);
    }

    private static void overtakeAtLock(int rounds) throws Exception {
        int waiterFirst = 0;
        for (int k = 0; k < rounds; k++) {
            ReentrantLock lock = new ReentrantLock();
            boolean[] had = new boolean[1];
            lock.lock();
            Thread waiter = waiting(Thread.State.WAITING, () -> {
                lock.lock();
                had[0] = true;
                lock.unlock();
            });
            lock.unlock();
            lock.lock();
            waiterFirst += had[0] ? 1 : 0;
            lock.unlock();
            waiter.join();
        }
        System.out.println("overtake, ReentrantLock: the waiting thread was first in " + waiterFirst + " of " + rounds);
    }

    private static volatile boolean end;

    private static void priorities() throws Exception {
        int[] priorities = {Thread.MAX_PRIORITY, Thread.MIN_PRIORITY};
        long[] counted = new long[2];
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            int me = i;
            Thread t = new Thread(() -> {
                long n = 0;
                while (!end) {
                    n++;
                }
                counted[me] = n;
            });
            t.setPriority(priorities[i]);
            threads.add(t);
        }
        for (Thread t : threads) {
            t.start();
        }
        Thread.sleep(4000);
        end = true;
        join(threads);
        System.out.printf("priorities: the thread with priority 10 got %.1f %% of what both counted%n", 100.0 * counted[0] / (counted[0] + counted[1]));
    }
}
