package examples.memory;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/** What an atomic's update function is given, when the value goes away and comes back while it updates. */
public class UpdateAgain {
    volatile int value;

    private static final AtomicIntegerFieldUpdater<UpdateAgain> VALUE =
            AtomicIntegerFieldUpdater.newUpdater(UpdateAgain.class, "value");

    private static String run(Runnable updates, Runnable away, StringBuilder given) throws InterruptedException {
        Thread u = new Thread(updates);
        Thread w = new Thread(away);
        u.start();
        w.start();
        u.join();
        w.join();
        return given.toString();
    }

    public static String atomic() throws InterruptedException {
        AtomicInteger a = new AtomicInteger();
        StringBuilder given = new StringBuilder();
        return run(
                () -> a.updateAndGet(v -> {
                    given.append(v);
                    return v + 5;
                }),
                () -> {
                    a.set(1);
                    a.set(0);
                },
                given);
    }

    public static String updater() throws InterruptedException {
        UpdateAgain a = new UpdateAgain();
        StringBuilder given = new StringBuilder();
        return run(
                () -> VALUE.updateAndGet(a, v -> {
                    given.append(v);
                    return v + 5;
                }),
                () -> {
                    a.value = 1;
                    a.value = 0;
                },
                given);
    }
}
