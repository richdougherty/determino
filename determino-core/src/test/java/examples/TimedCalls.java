package examples;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.channels.Selector;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** A call with a timeout that nothing answers, beside a thread that sleeps longer: which are over when a third looks. */
final class TimedCalls {
    private TimedCalls() {}

    static String overWhenSeen(String call) throws Exception {
        String[] seen = {""};
        ReentrantLock held = new ReentrantLock();
        held.lock();
        try (ServerSocket server = new ServerSocket(5000);
                Socket client = new Socket("localhost", 5000);
                Socket served = server.accept();
                DatagramSocket udp = new DatagramSocket(5001);
                Selector selector = Selector.open()) {
            Thread sleeper = new Thread(() -> sleep());
            Thread caller = new Thread(() -> {
                try {
                    switch (call) {
                        case "park" -> LockSupport.parkNanos(1_000_000);
                        case "accept" -> {
                            server.setSoTimeout(1);
                            server.accept();
                        }
                        case "read" -> {
                            client.setSoTimeout(1);
                            client.getInputStream().read();
                        }
                        case "receive" -> {
                            udp.setSoTimeout(1);
                            udp.receive(new DatagramPacket(new byte[1], 1));
                        }
                        case "connect" -> {
                            try (Socket s = new Socket()) {
                                s.connect(new InetSocketAddress("240.0.0.1", 80), 1);
                            }
                        }
                        case "select" -> selector.select(1);
                        case "poll" -> new LinkedBlockingQueue<Integer>().poll(1, TimeUnit.MILLISECONDS);
                        case "offer" -> {
                            var full = new ArrayBlockingQueue<Integer>(1);
                            full.add(1);
                            full.offer(2, 1, TimeUnit.MILLISECONDS);
                        }
                        case "tryLock" -> held.tryLock(1, TimeUnit.MILLISECONDS);
                        case "await" -> new CountDownLatch(1).await(1, TimeUnit.MILLISECONDS);
                        case "get" -> new CompletableFuture<Integer>().get(1, TimeUnit.MILLISECONDS);
                        default -> throw new IllegalArgumentException(call);
                    }
                } catch (SocketTimeoutException | TimeoutException e) {
                    // As it should.
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread watcher = new Thread(() -> seen[0] = sleeper.isAlive() + " " + caller.isAlive());
            sleeper.start();
            caller.start();
            watcher.start();
            sleeper.join();
            caller.join();
            watcher.join();
        }
        return seen[0];
    }

    private static void sleep() {
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** A task due in 1 ms, by a scheduler or a future's own timeout, beside a sleep of 2 ms. */
    static String dueWhenSeen(String how) throws Exception {
        AtomicInteger order = new AtomicInteger();
        int[] at = new int[2];
        Thread sleeper = new Thread(() -> {
            sleep();
            at[0] = order.incrementAndGet();
        });
        sleeper.start();
        if (how.equals("schedule")) {
            try (var pool = new ScheduledThreadPoolExecutor(1)) {
                pool.schedule(() -> at[1] = order.incrementAndGet(), 1, TimeUnit.MILLISECONDS).get();
            }
        } else {
            try {
                new CompletableFuture<Integer>().orTimeout(1, TimeUnit.MILLISECONDS).join();
            } catch (CompletionException e) {
                at[1] = order.incrementAndGet();
            }
        }
        sleeper.join();
        return at[0] + " " + at[1];
    }
}
