package nz.rd.determino.race;

/** What rewritten instructions call under {@link RaceAgent}: wait for this event's turn; say it has happened. */
public final class Gate {
    private Gate() {}

    private static final Object LOCK = new Object();
    private static Race.Progress progress;
    /** Set under {@link #LOCK}; read without it, as a fast path, once steering is over. */
    private static volatile boolean over;

    private static final ThreadLocal<Integer> TAKING = new ThreadLocal<>();
    private static final long PATIENCE = nz.rd.determino.internal.engine.SystemProperties.number(
            nz.rd.determino.internal.engine.SystemProperties.INTERNAL_RACE_PATIENCE, 5000);

    static void start(Race race) {
        progress = new Race.Progress(race.events());
    }

    /** @param mask the events the instruction that follows can be */
    public static void before(int mask) {
        if (over) {
            return;
        }
        synchronized (LOCK) {
            Thread me = Thread.currentThread();
            String role = progress.role(me, e -> (mask & 1 << progress.events.indexOf(e)) != 0);
            int mine = role == null ? -1 : progress.next(role);
            if (mine < 0 || (mask & 1 << mine) == 0) {
                return;
            }
            long deadline = System.currentTimeMillis() + PATIENCE;
            while (!over && progress.done != mine) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    over = true;
                    System.err.println("[race] given up: " + role + " (" + me.getName() + ") waited " + PATIENCE
                            + " ms to " + progress.events.get(mine) + ", but this hasn't happened: "
                            + progress.events.get(progress.done));
                    LOCK.notifyAll();
                    return;
                }
                try {
                    LOCK.wait(left);
                } catch (InterruptedException ie) {
                    me.interrupt(); // The program's own interrupt: let it have it, and stop steering.
                    over = true;
                    System.err.println("[race] given up: " + role + " (" + me.getName() + ") was interrupted as it waited to "
                            + progress.events.get(mine));
                    LOCK.notifyAll();
                    return;
                }
            }
            if (!over) {
                TAKING.set(mine);
            }
        }
    }

    public static void after() {
        Integer taking = TAKING.get();
        if (taking == null) {
            return;
        }
        TAKING.remove();
        synchronized (LOCK) {
            progress.done = taking + 1;
            if (progress.done == progress.events.size()) {
                over = true;
                System.err.println("[race] every event happened, in order: " + progress.roles.size() + " threads, "
                        + progress.done + " events");
            }
            LOCK.notifyAll();
        }
    }
}
