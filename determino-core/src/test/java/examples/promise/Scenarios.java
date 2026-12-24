package examples.promise;

import java.util.ArrayList;
import java.util.List;

/**
 * Small concurrent programs against the toy promise. Each returns a summary whose correct value
 * is fixed; a planted bug (by name) changes some interleavings' outcomes.
 */
public final class Scenarios {
    private Scenarios() {}

    private static void start(Thread... threads) {
        for (Thread t : threads) {
            t.start();
        }
    }

    private static void join(Thread... threads) throws InterruptedException {
        for (Thread t : threads) {
            t.join();
        }
    }

    /** Two threads add callbacks while a third completes. Each callback must run exactly once. */
    public static String callbacksRaceCompletion(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(2);
        Tally tally = new Tally();
        DefaultPromise<Integer> p = new DefaultPromise<>();
        Thread a = new Thread(() -> p.onComplete(r -> tally.ran("a", r), pool));
        Thread b = new Thread(() -> p.onComplete(r -> tally.ran("b", r), pool));
        Thread c = new Thread(() -> p.tryComplete(new Try.Success<>(42)));
        start(a, b, c);
        join(a, b, c);
        return tally.settle(2) + " completed=" + p.isCompleted();
    }

    /** Two threads race to complete. Exactly one wins, and callbacks see the winner's value. */
    public static String racingCompleters(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(2);
        Tally tally = new Tally();
        DefaultPromise<Integer> p = new DefaultPromise<>();
        boolean[] won = new boolean[2];
        Thread one = new Thread(() -> won[0] = p.tryComplete(new Try.Success<>(1)));
        Thread two = new Thread(() -> won[1] = p.tryComplete(new Try.Success<>(2)));
        Thread cb = new Thread(() -> p.onComplete(r -> tally.ran("cb", r), pool));
        start(one, two, cb);
        join(one, two, cb);
        String winner = won[0] && !won[1] ? "1" : won[1] && !won[0] ? "2" : "both=" + won[0] + "/" + won[1];
        String settled = tally.settle(1);
        String expected = "cb=Success[value=" + winner + "]x1";
        return settled.equals(expected) ? "ok" : "winner=" + winner + " " + settled;
    }

    /** One thread completes; another polls isCompleted() and then reads value(). */
    public static String publication(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        DefaultPromise<String> p = new DefaultPromise<>();
        Thread completer = new Thread(() -> p.tryComplete(new Try.Success<>("hello")));
        String[] seen = new String[1];
        Thread poller = new Thread(() -> {
            while (!p.isCompleted()) {
                Thread.onSpinWait();
            }
            seen[0] = String.valueOf(p.value());
        });
        start(completer, poller);
        join(completer, poller);
        return seen[0];
    }

    /** Many Future(...)s on a small pool, all awaited. */
    public static String poolTasks(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(2);
        Tally tally = new Tally();
        for (int i = 0; i < 4; i++) {
            int n = i;
            DefaultPromise.future(() -> n * n, pool).onComplete(r -> tally.ran("f" + n, r), pool);
        }
        return tally.settle(4);
    }

    /**
     * flatMap returns a promise that another thread completes, while others add callbacks to both:
     * the inner promise gets linked to flatMap's result as all this happens.
     */
    public static String flatMapLinking(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(2);
        Tally tally = new Tally();
        DefaultPromise<Integer> inner = new DefaultPromise<>();
        DefaultPromise<Integer> outer = DefaultPromise.successful(1).flatMap(x -> inner, pool);
        Thread completer = new Thread(() -> inner.tryComplete(new Try.Success<>(7)));
        Thread onInner = new Thread(() -> inner.onComplete(r -> tally.ran("inner", r), pool));
        Thread onOuter = new Thread(() -> outer.onComplete(r -> tally.ran("outer", r), pool));
        start(onInner, onOuter, completer);
        join(onInner, onOuter, completer);
        return tally.settle(2) + " outer=" + outer.value() + " inner=" + inner.value();
    }

    /** The recursive flatMap loop that leaked before promise linking. */
    public static String flatMapLoop(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(2);
        Tally tally = new Tally();
        loop(20, pool).onComplete(r -> tally.ran("loop", r), pool);
        return tally.settle(1);
    }

    private static DefaultPromise<Integer> loop(int i, ExecutionContext ec) {
        if (i == 0) {
            return DefaultPromise.successful(0);
        }
        return DefaultPromise.future(() -> i, ec).flatMap(x -> loop(i - 1, ec), ec);
    }

    /**
     * Two flatMaps return the same inner promise, so it is linked twice: the second link follows
     * the first to its root and links that root onward. Meanwhile it is completed and everyone
     * gets callbacks.
     */
    public static String sharedInnerLinking(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(3);
        Tally tally = new Tally();
        DefaultPromise<Integer> inner = new DefaultPromise<>();
        DefaultPromise<Integer> one = DefaultPromise.successful(1).flatMap(x -> inner, pool);
        DefaultPromise<Integer> two = DefaultPromise.successful(2).flatMap(x -> inner, pool);
        Thread completer = new Thread(() -> inner.tryComplete(new Try.Success<>(7)));
        Thread a = new Thread(() -> {
            inner.onComplete(r -> tally.ran("inner", r), pool);
            one.onComplete(r -> tally.ran("one", r), pool);
        });
        Thread b = new Thread(() -> two.onComplete(r -> tally.ran("two", r), pool));
        start(a, b, completer);
        join(a, b, completer);
        return tally.settle(3) + " values=" + one.value() + "/" + two.value() + "/" + inner.value();
    }

    // ---- scenarios with named threads and a one-worker pool, for driving by hand ----

    /** "adder" adds a callback while "completer" completes. */
    public static String drivenCallback(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(1);
        Tally tally = new Tally();
        DefaultPromise<Integer> p = new DefaultPromise<>();
        Thread adder = new Thread(() -> p.onComplete(r -> tally.ran("cb", r), pool), "adder");
        Thread completer = new Thread(() -> p.tryComplete(new Try.Success<>(42)), "completer");
        start(adder, completer);
        join(adder, completer);
        return (tally.settle(1) + " completed=" + p.isCompleted()).trim();
    }

    /**
     * flatMap's function returns {@code inner}, which "worker-0" then links to {@code outer},
     * while "adder" adds a callback to inner and "completer" completes it.
     */
    public static String drivenLinking(String bug) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool pool = new ToyPool(1);
        Tally tally = new Tally();
        DefaultPromise<Integer> inner = new DefaultPromise<>();
        DefaultPromise<Integer> outer = DefaultPromise.successful(1).flatMap(x -> inner, pool);
        Thread adder = new Thread(() -> inner.onComplete(r -> tally.ran("inner", r), pool), "adder");
        Thread completer = new Thread(() -> inner.tryComplete(new Try.Success<>(7)), "completer");
        start(adder, completer);
        join(adder, completer);
        String innerState = inner.stateKind(); // Before value() compresses it.
        outer.onComplete(r -> tally.ran("outer", r), pool);
        return (tally.settle(2) + " innerState=" + innerState + " outer=" + outer.value()).trim();
    }

    /**
     * A chain A -> B -> C built by two flatMaps (A is linked to B, B to C; C is the root), then
     * raced in one of three ways:
     * <ul>
     *   <li>"callbacks": "r1" and "r2" add callbacks to A (each compressing A's link) while
     *       "completer" completes A;
     *   <li>"relink": "r1" adds a callback to A while "relinker" makes C itself the inner promise of
     *       a third flatMap, D (and adds a callback to D), so "worker-0" links C -> D: the root moves;
     *   <li>"values": A is completed, then "v1" and "v2" both read A's value (each unlinking A).
     * </ul>
     * Returns what the callbacks saw, then where each promise's state ended up.
     */
    public static String drivenChain(String bug, String mode) throws InterruptedException {
        Bug.active = Bug.valueOf(bug);
        ToyPool chainPool = new ToyPool(1, "chain");
        ToyPool pool = new ToyPool(1);
        Tally tally = new Tally();
        DefaultPromise<Integer> a = new DefaultPromise<>();
        DefaultPromise<Integer> b = DefaultPromise.successful(0).flatMap(x -> a, chainPool);
        DefaultPromise<Integer> c = DefaultPromise.successful(0).flatMap(x -> b, chainPool);
        while (a.linkedTo() != b || b.linkedTo() != c) {
            Thread.sleep(1); // Until chain-0 has done both links.
        }
        List<DefaultPromise<Integer>> named = new ArrayList<>(List.of(a, b, c));
        List<Thread> threads = new ArrayList<>();
        switch (mode) {
            case "callbacks" -> {
                threads.add(new Thread(() -> a.onComplete(r -> tally.ran("r1", r), pool), "r1"));
                threads.add(new Thread(() -> a.onComplete(r -> tally.ran("r2", r), pool), "r2"));
                threads.add(new Thread(() -> a.tryComplete(new Try.Success<>(7)), "completer"));
            }
            case "relink" -> {
                threads.add(new Thread(() -> a.onComplete(r -> tally.ran("r1", r), pool), "r1"));
                threads.add(new Thread(() -> {
                    DefaultPromise<Integer> d = DefaultPromise.successful(0).flatMap(x -> c, pool);
                    synchronized (named) {
                        named.add(d);
                    }
                    d.onComplete(r -> tally.ran("d", r), pool);
                }, "relinker"));
                threads.add(new Thread(() -> a.tryComplete(new Try.Success<>(7)), "completer"));
            }
            default -> {
                a.tryComplete(new Try.Success<>(7));
                threads.add(new Thread(() -> tally.ran("v1", a.value()), "v1"));
                threads.add(new Thread(() -> tally.ran("v2", a.value()), "v2"));
            }
        }
        start(threads.toArray(Thread[]::new));
        join(threads.toArray(Thread[]::new));
        String seen = tally.settle(mode.equals("relink") ? 2 : threads.size() - 1);
        StringBuilder states = new StringBuilder();
        synchronized (named) {
            for (int i = 0; i < named.size(); i++) {
                DefaultPromise<Integer> p = named.get(i);
                states.append(' ').append((char) ('A' + i)).append('=').append(p.stateKind());
                if (p.linkedTo() != null) {
                    states.append("->").append((char) ('A' + named.indexOf(p.linkedTo())));
                }
            }
        }
        return seen + states;
    }
}
