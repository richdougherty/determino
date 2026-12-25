package nz.rd.determino.internal.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import nz.rd.determino.run.Search;

/**
 * A search's runs made on several worker threads ({@link Search#threads}), and counted in the order the
 * depth-first search makes them, whatever order they end in.
 *
 * <p>Each run has a place in that order: its path of child indices from the first run (the runs a run exposes are
 * its children, in the order the search makes them). Depth-first order is the order of those paths, a path before the
 * paths it begins. A run's children are known once it has been made, and they depend on nothing but the run, so the
 * tree is the one the sequential search walks. The workers take the earliest run waiting, by path, so they work just
 * ahead of the merge. The calling thread walks the tree depth first, waits for each run's result, and counts it
 * ({@link Explorer#merge}); it checks the limits and reports progress as the sequential search does, before each run it
 * counts.
 *
 * <p>A leaf that earlier ones show would be pruned ({@link Siblings}) isn't counted, as in the sequential search: the
 * walk says which, from the leaves it has counted. The workers guess, to spare themselves the run.
 */
final class ParallelSearch {
    private static final class Task {
        final int[] path;
        final Explorer.Child at;
        /** Set by the worker that made it, under the lock; read once {@link #done}. */
        Explorer.Made made;

        Throwable failed;
        List<Task> children = List.of();
        boolean done;
        /** Set by the merge, of a leaf that isn't to be made: it has been foretold to be pruned. */
        volatile boolean dropped;
        /**
         * For a leaf, what the workers go by to tell whether it would be pruned: the leaves made so far, in whatever
         * order. A guess, that spares them most of the runs the merge would drop; the merge goes by the leaves it has
         * counted ({@link Siblings.Leaf#among}), so that what is counted doesn't depend on which run ended first.
         */
        final Siblings guess;

        /** The next run, if it is to wait for this one: this one says what a step did that is asleep in it ({@link Explorer.Child#did}). */
        Task next;

        Task(int[] path, Explorer.Child at, Siblings guess) {
            this.path = path;
            this.at = at;
            this.guess = guess;
        }
    }

    private static final Comparator<Task> DEPTH_FIRST = (a, b) -> Arrays.compare(a.path, b.path);

    private final Explorer explorer;
    private final int threads;
    private final ReentrantLock lock = new ReentrantLock();
    /** Signalled when a run ends, and when the search halts. */
    private final Condition changed = lock.newCondition();
    /** Runs not yet started, earliest in depth-first order first. */
    private final PriorityQueue<Task> waiting = new PriorityQueue<>(DEPTH_FIRST);

    private boolean halted;

    ParallelSearch(Explorer explorer, int threads) {
        this.explorer = explorer;
        this.threads = threads;
    }

    /** Makes and counts the runs, into {@link #explorer}'s tallies. */
    void run() {
        Task first = new Task(new int[0], Explorer.Child.FIRST, null);
        waiting.add(first);
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread w = new Thread(this::work, "determino-search-" + i);
            w.setDaemon(true);
            workers.add(w);
            w.start();
        }
        Deque<Task> walk = new ArrayDeque<>();
        walk.push(first);
        try {
            walk(walk);
        } finally {
            halt();
            joinAll(workers);
        }
        if (!walk.isEmpty() && explorer.underRunLimit()) {
            // Stopped by time or an interrupt: what was made by then counts too, in depth-first order.
            while (!walk.isEmpty() && explorer.underRunLimit()) {
                Task t = walk.pop();
                if (!foretold(t) && t.done && (t.made != null || t.failed != null)) {
                    count(t, walk);
                }
            }
        }
    }

    /** Counts the runs in depth-first order, as they are made, until every one is counted or a limit stops it. */
    private void walk(Deque<Task> walk) {
        while (!walk.isEmpty()) {
            Task t = walk.peek();
            boolean foretold = foretold(t);
            if (foretold && !explorer.checksForesight()) {
                walk.pop();
                continue;
            }
            if (!foretold && (explorer.limitBeforeRun() != null || interrupted())) {
                return; // Seen here too: with the next run made already, nothing waits below.
            }
            boolean done;
            lock.lock();
            try {
                while (!t.done) {
                    long wake = explorer.nextCheck();
                    if (wake == Long.MAX_VALUE) {
                        changed.await();
                    } else {
                        long left = wake - System.nanoTime();
                        if (left <= 0) {
                            break;
                        }
                        changed.awaitNanos(left);
                    }
                }
                done = t.done; // Under the lock: with it come its run and children.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                explorer.stop("an interrupt");
                return;
            } finally {
                lock.unlock();
            }
            if (done) {
                walk.pop();
                if (t.made == null && t.failed == null) {
                    t.made = explorer.make(t.at); // The workers' guess was that it would be dropped.
                    if (interrupted()) {
                        return; // The run was given up, not found to be like another.
                    }
                }
                if (foretold && t.made != null) {
                    Explorer.checkForetold(t.at, t.made);
                    explorer.note(t.at, t.made);
                    continue;
                }
                count(t, walk);
            }
        }
    }

    /** Whether the search's thread has been interrupted, which stops the search. It stays interrupted. */
    private boolean interrupted() {
        if (!Thread.currentThread().isInterrupted()) {
            return false;
        }
        explorer.stop("an interrupt");
        return true;
    }

    /** Whether {@code t}, next in the walk, is a run that the ones counted before it show would be pruned. */
    private static boolean foretold(Task t) {
        if (!t.at.foretold()) {
            return false;
        }
        t.dropped = true;
        EngineStats.FORETOLD.increment();
        return true;
    }

    /** Counts a run that has been made, and puts the runs it exposes next in the walk; rethrows what making it threw. */
    private void count(Task t, Deque<Task> walk) {
        if (t.failed instanceof RuntimeException e) {
            throw e;
        }
        if (t.failed instanceof Error e) {
            throw e;
        }
        if (t.failed != null) {
            throw new IllegalStateException(t.failed);
        }
        explorer.merge(t.made);
        explorer.note(t.at, t.made);
        if (t.at.leaf() != null) {
            t.at.leaf().among().made(t.at.leaf(), t.made.did());
        }
        t.made = null;
        for (int i = t.children.size() - 1; i >= 0; i--) {
            walk.push(t.children.get(i));
        }
        t.children = List.of(); // Else the first run's task, held throughout, would hold all the others.
    }

    /** A worker: makes the earliest run waiting, until the search halts. */
    private void work() {
        while (true) {
            Task t;
            lock.lock();
            try {
                while (waiting.isEmpty() && !halted) {
                    changed.await();
                }
                if (halted) {
                    return;
                }
                t = waiting.poll();
            } catch (InterruptedException e) {
                return;
            } finally {
                lock.unlock();
            }
            Explorer.Made made = null;
            Throwable failed = null;
            try {
                if (!t.dropped && !guessedPruned(t)) {
                    made = explorer.toWait(explorer.make(t.at));
                }
            } catch (Throwable x) {
                failed = x;
            }
            List<Task> children = new ArrayList<>();
            List<Task> ready = new ArrayList<>();
            if (made != null) {
                if (t.guess != null) {
                    synchronized (t.guess) {
                        t.guess.made(t.at.leaf(), made.did());
                    }
                }
                Siblings guess = null;
                for (int i = 0; i < made.children().size(); i++) {
                    int[] path = Arrays.copyOf(t.path, t.path.length + 1);
                    path[t.path.length] = i;
                    Explorer.Child child = made.children().get(i);
                    if (child.leaf() != null && guess == null) {
                        guess = child.leaf().among().again();
                    }
                    Task task = new Task(path, child, child.leaf() == null ? null : guess);
                    Task before = i == 0 ? null : children.get(i - 1);
                    if (before != null
                            && before.at.did() != null
                            && child.did() != null
                            && before.at.cut() == child.cut()) {
                        before.next = task; // From the same choice, where that one's agent may be asleep.
                    } else {
                        ready.add(task);
                    }
                    children.add(task);
                }
            }
            lock.lock();
            try {
                t.made = made;
                t.failed = failed;
                t.children = children;
                t.done = true;
                if (t.next != null) {
                    ready.add(t.next);
                    t.next = null;
                }
                if (!halted) {
                    waiting.addAll(ready);
                }
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private boolean guessedPruned(Task t) {
        if (explorer.checksForesight()) {
            return false;
        }
        if (t.guess == null) {
            return t.at.atOnce();
        }
        synchronized (t.guess) {
            return t.at.foretold(t.guess);
        }
    }

    private void halt() {
        lock.lock();
        try {
            halted = true;
            waiting.clear();
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Waits for every worker to finish the run it is making, so that none is left running when the search returns. */
    private static void joinAll(List<Thread> workers) {
        boolean interrupted = false;
        for (Thread w : workers) {
            while (true) {
                try {
                    w.join();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
