package examples;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * Publishing a plain field through an atomic flag, with each access mode. Release/acquire (and
 * stronger) publishes; plain and opaque don't.
 */
public class AtomicModes {
    static int data;

    /**
     * @param store set, lazySet, setRelease, setOpaque, setPlain, or a read-modify-write from 0 to 1 by its name
     * @param load get, getAcquire, getOpaque or getPlain */
    public static int publish(String store, String load) throws InterruptedException {
        AtomicInteger flag = new AtomicInteger();
        Thread writer = new Thread(() -> {
            data = 42;
            switch (store) {
                case "set" -> flag.set(1);
                case "lazySet" -> flag.lazySet(1);
                case "setRelease" -> flag.setRelease(1);
                case "setOpaque" -> flag.setOpaque(1);
                case "getAndIncrement" -> flag.getAndIncrement();
                case "weakCompareAndSetRelease" -> flag.weakCompareAndSetRelease(0, 1);
                case "compareAndExchangeRelease" -> flag.compareAndExchangeRelease(0, 1);
                case "compareAndExchangeAcquire" -> flag.compareAndExchangeAcquire(0, 1);
                case "weakCompareAndSetPlain" -> flag.weakCompareAndSetPlain(0, 1);
                default -> flag.setPlain(1);
            }
        });
        writer.start();
        while (load(flag, load) == 0) {
            Thread.onSpinWait();
        }
        int seen = data;
        writer.join();
        return seen;
    }

    private static int load(AtomicInteger flag, String load) {
        return switch (load) {
            case "get" -> flag.get();
            case "getAcquire" -> flag.getAcquire();
            case "getOpaque" -> flag.getOpaque();
            default -> flag.getPlain();
        };
    }

    /**
     * A release sequence: the writer's release store is followed by another thread's plain RMW.
     * A reader that acquires the RMW's value still synchronises with the writer.
     */
    public static int releaseSequence() throws InterruptedException {
        AtomicInteger flag = new AtomicInteger();
        Thread writer = new Thread(() -> {
            data = 42;
            flag.setRelease(1);
        });
        Thread bumper = new Thread(() -> {
            while (!flag.weakCompareAndSetPlain(1, 2)) {
                Thread.onSpinWait();
            }
        });
        writer.start();
        bumper.start();
        while (flag.getAcquire() != 2) {
            Thread.onSpinWait();
        }
        int seen = data;
        writer.join();
        bumper.join();
        return seen;
    }

    static final class Box {
        volatile int state;
    }

    private static final AtomicIntegerFieldUpdater<Box> STATE = AtomicIntegerFieldUpdater.newUpdater(Box.class, "state");

    /** An updater writes a volatile field that the reader reads directly: one location, so it publishes. */
    public static int updaterAndField() throws InterruptedException {
        Box box = new Box();
        Thread writer = new Thread(() -> {
            data = 42;
            STATE.set(box, 1);
        });
        writer.start();
        while (box.state == 0) {
            Thread.onSpinWait();
        }
        int seen = data;
        writer.join();
        return seen;
    }

    /** Lost updates are impossible with getAndIncrement, however the threads interleave. */
    public static int counter() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Runnable work = () -> {
            for (int i = 0; i < 20; i++) {
                n.getAndIncrement();
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        return n.get();
    }
}
