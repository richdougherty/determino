package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.internal.engine.toy.Toy.Mutex;
import nz.rd.determino.internal.engine.toy.Toy.Var;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * A wider search for a program on which {@link Reduction#NEEDED_DEPARTURES} loses an outcome under a
 * bound: random programs with several locks (locked and unlocked by different threads, so threads block and
 * are released in any pattern), timed lock attempts, sleeps, and waits for a variable to hold a value.
 * {@code main} prints one line per shape and bound, and the first programs that lose an outcome.
 *
 * <p>Run: {@code java -cp target/classes:target/test-classes nz.rd.determino.internal.engine.ReductionCampaign [programs] [maxBound] [recent|oldest] [agents|machine|spin|sleep|all:buffers|all:buffers3|all:clock|all:clock2|all:spin|all:spin2] [minBound]}.
 * With {@code recent}, under the usual order the engine had first (most recently run first), for which the
 * reduction is not sound: that run prints the counterexamples.
 */
final class ReductionCampaign {
    private ReductionCampaign() {}

    record Insn(int kind, int a, int b) {}

    /** @param kinds the instructions to draw from, one entry a chance; null for the first campaign's mix */
    record Shape(int threads, int length, int vars, int locks, boolean tso, boolean time, int[] kinds, String name, List<Insn> alphabet) {
        Shape(int threads, int length, int vars, int locks, boolean tso, boolean time) {
            this(threads, length, vars, locks, tso, time, null, null, null);
        }

        Shape(String name, int threads, int length, int vars, int locks, boolean tso, int... kinds) {
            this(threads, length, vars, locks, tso, true, kinds, name, null);
        }

        /** Every program of {@code threads} threads of {@code length} instructions over {@code alphabet}: program n is n's digits. */
        Shape(String name, int threads, int length, boolean tso, Insn... alphabet) {
            this(threads, length, 2, 2, tso, true, null, name, List.of(alphabet));
        }

        int all() {
            return (int) Math.pow(alphabet.size(), threads * length);
        }
    }

    static final int READ = 0, WRITE = 1, INCREMENT = 2, LOCK = 3, UNLOCK = 4, AWAIT = 5, LOCAL = 6, TIMED_LOCK = 7, SLEEP = 8,
            SPIN = 9, LOOP = 10, SPIN_LOCK = 11, LONG_SLEEP = 12, TIME = 13;

    static List<List<Insn>> code(long seed, Shape s) {
        List<List<Insn>> code = new ArrayList<>();
        if (s.alphabet() != null) {
            long n = seed;
            for (int t = 0; t < s.threads(); t++) {
                List<Insn> insns = new ArrayList<>();
                for (int i = 0; i < s.length(); i++) {
                    insns.add(s.alphabet().get((int) (n % s.alphabet().size())));
                    n /= s.alphabet().size();
                }
                code.add(insns);
            }
            return code;
        }
        SplittableRandom r = new SplittableRandom(seed);
        for (int t = 0; t < s.threads(); t++) {
            List<Insn> insns = new ArrayList<>();
            for (int i = 0; i < s.length(); i++) {
                // No locks: mostly stores, so that under TSO buffers hold several and threads run on past them.
                int kind = s.kinds() != null ? s.kinds()[r.nextInt(s.kinds().length)]
                        : s.locks() == 0 ? new int[] {0, 1, 1, 2, 2, 6, 9, 8, 5}[r.nextInt(s.time() ? 9 : 7)] : r.nextInt(s.time() ? 9 : 7);
                insns.add(new Insn(kind, r.nextInt(kind == 3 || kind == 4 || kind == 7 || kind == SPIN_LOCK ? s.locks() : s.vars()), 1 + r.nextInt(2)));
            }
            code.add(insns);
        }
        return code;
    }

    static Body program(List<List<Insn>> code, Shape s) {
        return main -> {
            Toy.Memory m = s.tso() ? Toy.tso() : Toy.sc();
            Var[] v = new Var[s.vars()];
            for (int i = 0; i < v.length; i++) {
                v[i] = new Var("v" + i);
            }
            Mutex[] lock = new Mutex[s.locks()];
            for (int i = 0; i < lock.length; i++) {
                lock[i] = new Mutex("l" + i);
            }
            int[] reg = new int[code.size()];
            List<Ctx> ts = new ArrayList<>();
            for (int t = 0; t < code.size(); t++) {
                int me = t;
                ts.add(main.spawn("t" + t, c -> {
                    for (Insn in : code.get(me)) {
                        switch (in.kind()) {
                            case 0 -> reg[me] = m.read(c, v[in.a()], null);
                            case 1 -> m.write(c, v[in.a()], in.b(), null);
                            case 2 -> m.write(c, v[in.a()], reg[me] + 1, null);
                            case 3 -> lock[in.a()].lock(c);
                            case 4 -> {
                                m.fence(c);
                                lock[in.a()].unlock(c, null); // Whoever holds it: a release by another thread, as a semaphore's.
                            }
                            case 5 -> {
                                // Wait for memory to hold a value: blocks until some other thread's write lands.
                                Var x = v[in.a()];
                                int want = in.b();
                                c.await(Op.use("await", x.toString()), () -> x.value == want, Engine.NEVER);
                            }
                            case 6 -> c.step(Op.local("local"));
                            case 7 -> reg[me] = lock[in.a()].tryLock(c, in.b() * 1000L) ? 7 : 8;
                            case 9 -> {
                                // Spin a few times for a value, as a lock spins before it parks.
                                for (int i = 0; i < 3 && (reg[me] = m.read(c, v[in.a()], null)) != in.b(); i++) {
                                    c.pause(Op.local("spin"));
                                }
                            }
                            case LOOP -> {
                                // The same with no hint: only the loop's back-edge says it is a loop.
                                String site = "t" + me + "." + code.get(me).indexOf(in);
                                for (int i = 0; i < 4 && (reg[me] = m.read(c, v[in.a()], null)) != in.b(); i++) {
                                    c.loop(site);
                                }
                            }
                            case SPIN_LOCK -> {
                                // A spin lock with no hint, given up after a few tries.
                                String site = "t" + me + "." + code.get(me).indexOf(in);
                                reg[me] = 8;
                                for (int i = 0; i < 4; i++) {
                                    if (lock[in.a()].tryLock(c)) {
                                        reg[me] = 7;
                                        break;
                                    }
                                    c.loop(site);
                                }
                            }
                            case LONG_SLEEP -> Toy.sleep(c, in.b() * 700_000L); // One shorter, one longer than the clock's longest pause.
                            case TIME -> {
                                c.step(Op.use("read the time", Op.TIME));
                                reg[me] = (int) (c.now() / 1000 % 5);
                            }
                            default -> Toy.sleep(c, in.b() * 1000L);
                        }
                    }
                    m.fence(c);
                }));
            }
            for (Ctx t : ts) {
                Toy.join(main, t);
            }
            StringBuilder sb = new StringBuilder();
            for (Var x : v) {
                sb.append(m.read(main, x, null)).append(' ');
            }
            sb.append('|');
            for (int x : reg) {
                sb.append(' ').append(x);
            }
            main.emit(sb.toString());
        };
    }

    static String show(List<List<Insn>> code) {
        String[] names = {"r=v%d", "v%d=%d", "v%d=r+1", "lock l%d", "unlock l%d", "await v%d==%d", "local", "r=tryLock l%d %dus", "sleep %2$dus", "spin for v%d==%d",
            "loop for v%d==%d", "r=spinLock l%d", "sleep %2$d x 700us", "r=time"};
        StringBuilder sb = new StringBuilder();
        for (List<Insn> t : code) {
            sb.append("\n    ");
            for (Insn in : t) {
                sb.append(String.format(names[in.kind()], in.a(), in.b())).append("; ");
            }
        }
        return sb.toString();
    }

    /** {@code -Dbusy=true}: with the clock as a departure (time may pass while something could run), not only when all is idle. */
    private static final boolean BUSY = Boolean.getBoolean("busy");

    private record Tally(boolean tooBig, long plainRuns, long runs, boolean lost, boolean extra, String shown) {}

    /** The shapes of a mode: the first campaign's ({@code ""} or {@code default}), {@code agents}, {@code handovers}, {@code machine}, {@code spin}. */
    static Shape[] shapes(String mode) {
        Shape[] shapes = {
            new Shape(3, 3, 2, 2, false, false), new Shape(4, 2, 2, 2, false, false), new Shape(4, 3, 1, 2, false, false),
            new Shape(3, 3, 2, 2, true, false), new Shape(4, 2, 2, 1, true, false),
            new Shape(3, 3, 2, 2, false, true), new Shape(4, 2, 1, 2, false, true), new Shape(3, 2, 2, 1, true, true),
        };
        if (mode.equals("agents")) {
            // Aimed at the machine's own agents, which the argument for the reduction doesn't cover: store buffers with several stores, ticks.
            shapes = new Shape[] {
                new Shape(2, 4, 2, 0, true, false), new Shape(3, 3, 2, 0, true, false), new Shape(3, 3, 1, 0, true, true),
                new Shape(2, 4, 2, 0, true, true), new Shape(3, 2, 2, 0, false, true), new Shape(3, 3, 2, 0, false, false),
            };
        }
        if (mode.equals("handovers")) {
            shapes = new Shape[] {
                new Shape("buffers: four threads that wait for each other", 4, 2, 3, 0, true, WRITE, WRITE, READ, READ, AWAIT, INCREMENT),
                new Shape("buffers: four threads, three steps", 4, 3, 3, 0, true, WRITE, WRITE, READ, READ, AWAIT),
            };
        }
        if (mode.equals("machine")) {
            // Each aimed at one way a machine's agent meets the rule.
            shapes = new Shape[] {
                // Several stores in one buffer, and threads that run on past them and read.
                new Shape("buffers: stores and reads", 2, 5, 2, 0, true, WRITE, WRITE, INCREMENT, INCREMENT, READ, READ, LOCAL),
                new Shape("buffers: three threads, one variable", 3, 3, 1, 0, true, WRITE, INCREMENT, INCREMENT, READ, LOCAL),
                new Shape("buffers and waits for a value", 3, 3, 2, 1, true, WRITE, WRITE, INCREMENT, READ, AWAIT, LOCK, UNLOCK),
                // A store left in its buffer while other threads take turns: threads that block and are let go on by others.
                new Shape("buffers: four threads that wait for each other", 4, 2, 3, 0, true, WRITE, WRITE, READ, READ, AWAIT, INCREMENT),
                new Shape("buffers: four threads, three steps", 4, 3, 3, 0, true, WRITE, WRITE, READ, READ, AWAIT),
                // Ticks between timed waits of different lengths, some past the clock's longest pause, and threads that read the time.
                new Shape("clock: sleeps of four lengths", 3, 3, 1, 1, false, SLEEP, SLEEP, LONG_SLEEP, TIME, WRITE, INCREMENT, READ),
                new Shape("clock: timed locks and sleeps", 3, 3, 1, 2, false, TIMED_LOCK, TIMED_LOCK, SLEEP, LONG_SLEEP, LOCK, UNLOCK, INCREMENT, TIME),
                new Shape("clock: four threads", 4, 2, 1, 1, false, SLEEP, LONG_SLEEP, TIMED_LOCK, TIME, UNLOCK, INCREMENT),
                new Shape("clock and buffers", 3, 3, 2, 1, true, SLEEP, LONG_SLEEP, TIMED_LOCK, TIME, WRITE, INCREMENT, READ, UNLOCK),
            };
        }
        if (mode.equals("spin")) {
            // Threads that stand aside: spin hints, loops with no hint, spin locks; alone, with buffers, with the clock.
            shapes = new Shape[] {
                new Shape("spin hints", 3, 3, 2, 0, false, SPIN, SPIN, WRITE, INCREMENT, READ, LOCAL),
                new Shape("loops with no hint", 3, 3, 2, 0, false, LOOP, LOOP, WRITE, INCREMENT, READ, LOCAL),
                new Shape("loops, four threads", 4, 2, 1, 0, false, LOOP, SPIN, WRITE, INCREMENT),
                new Shape("spin locks", 3, 3, 1, 2, false, SPIN_LOCK, SPIN_LOCK, UNLOCK, LOCK, INCREMENT, LOOP),
                new Shape("spinning over buffers", 3, 3, 2, 0, true, LOOP, SPIN, WRITE, WRITE, INCREMENT, READ),
                new Shape("spinning and the clock", 3, 3, 1, 1, false, LOOP, SPIN, SPIN_LOCK, SLEEP, LONG_SLEEP, TIME, TIMED_LOCK, UNLOCK, INCREMENT),
                new Shape("spinning, buffers and the clock", 3, 3, 2, 1, true, LOOP, SPIN, SLEEP, TIME, TIMED_LOCK, UNLOCK, WRITE, INCREMENT, AWAIT),
            };
        }
        return shapes;
    }

    public static void main(String[] args) throws Exception {
        int programs = args.length > 0 ? Integer.parseInt(args[0]) : 300;
        int maxBound = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        boolean oldest = args.length < 3 || !args[2].equals("recent");
        String mode = args.length > 3 ? args[3] : "";
        int cap = 60_000;
        Shape[] shapes = shapes(mode);
        boolean unbounded = false;
        if (mode.startsWith("all")) {
            // Not a sample: every small program over a few instructions, each set aimed at one kind of agent.
            Insn r0 = new Insn(READ, 0, 0), r1 = new Insn(READ, 1, 0), w0 = new Insn(WRITE, 0, 1), w1 = new Insn(WRITE, 1, 1),
                    i0 = new Insn(INCREMENT, 0, 0), i1 = new Insn(INCREMENT, 1, 0), sleep1 = new Insn(SLEEP, 0, 1), sleep2 = new Insn(SLEEP, 0, 2),
                    time = new Insn(TIME, 0, 0), timed = new Insn(TIMED_LOCK, 0, 1), unlock = new Insn(UNLOCK, 0, 0),
                    loop = new Insn(LOOP, 0, 1), spin = new Insn(SPIN, 0, 1), longSleep = new Insn(LONG_SLEEP, 0, 2);
            shapes = switch (mode) {
                case "all:buffers" -> new Shape[] {new Shape("every program: store buffers", 2, 3, true, r0, r1, w0, w1, i0, i1)};
                case "all:buffers3" -> new Shape[] {new Shape("every program: three store buffers", 3, 2, true, r0, r1, w0, w1, i0, i1)};
                case "all:clock" -> new Shape[] {new Shape("every program: the clock", 3, 2, false, sleep1, sleep2, time, timed, unlock, i0)};
                case "all:clock2" -> new Shape[] {new Shape("every program: the clock, two threads", 2, 3, false, sleep1, sleep2, longSleep, time, timed, i0)};
                case "all:spin" -> new Shape[] {new Shape("every program: spinning", 3, 2, false, loop, spin, w0, i0, r0, sleep1)};
                case "all:spin2" -> new Shape[] {new Shape("every program: spinning over buffers", 2, 3, true, loop, spin, w0, i0, r0, w1)};
                default -> throw new IllegalArgumentException(mode);
            };
        }
        Reduction rule = Reduction.NEEDED_DEPARTURES;
        if (mode.equals("sleep")) {
            // Sleep sets, which are for a search with no bound: small programs, every run.
            rule = Reduction.SLEEP_SETS;
            maxBound = 1;
            unbounded = true;
            shapes = new Shape[] {
                new Shape(2, 3, 2, 1, false, true),
                new Shape(2, 2, 2, 1, true, false), new Shape(2, 3, 2, 0, false, false), new Shape(2, 3, 1, 0, false, true),
            };
        }
        int minBound = args.length > 4 ? Integer.parseInt(args[4]) : 1;
        System.out.println("usual order: " + (oldest ? "the running thread, then the oldest" : "most recently run"));
        System.out.println("time: " + (BUSY ? "may pass while something could run (the clock is a departure)" : "passes only when nothing can step"));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
        int programBounds = 0, losing = 0;
        for (Shape s : shapes) {
            for (int b = minBound; b <= maxBound; b++) {
                int bound = unbounded ? Integer.MAX_VALUE : b;
                Reduction r = rule;
                List<java.util.concurrent.Future<Tally>> tallies = new ArrayList<>();
                for (int seed = 0, n = s.alphabet() != null ? s.all() : programs; seed < n; seed++) {
                    int sd = seed;
                    tallies.add(pool.submit(() -> {
                        List<List<Insn>> code = code(sd, s);
                        Body p = program(code, s);
                        SearchResult plain = BUSY ? Explorer.of(p).bound(bound).reduction(Reduction.NONE).maxRuns(cap).configure(c -> c.busyTime(true)).run()
                                : Explorer.of(p).bound(bound).reduction(Reduction.NONE).maxRuns(cap).oldestFirst(oldest).run();
                        if (!plain.complete()) {
                            return new Tally(true, 0, 0, false, false, null);
                        }
                        SearchResult reduced = BUSY ? Explorer.of(p).bound(bound).reduction(r).configure(c -> c.busyTime(true)).run()
                                : Explorer.of(p).bound(bound).reduction(r).oldestFirst(oldest).run();
                        TreeSet<String> missing = new TreeSet<>(plain.outcomes().keySet());
                        missing.removeAll(reduced.outcomes().keySet());
                        StringBuilder shown = null;
                        if (!missing.isEmpty()) {
                            shown = new StringBuilder("  LOST " + (s.name() == null ? s.toString() : s.name()) + " bound " + bound + " seed " + sd + show(code));
                            for (String o : missing) {
                                shown.append("\n    ").append(o).append(" by ").append(plain.schedules().get(o));
                            }
                        }
                        return new Tally(false, plain.runs(), reduced.runs(), !missing.isEmpty(),
                                !plain.outcomes().keySet().containsAll(reduced.outcomes().keySet()), shown == null ? null : shown.toString());
                    }));
                }
                long plainRuns = 0, runs = 0;
                int lost = 0, extra = 0, done = 0, tooBig = 0, shown = 0;
                for (java.util.concurrent.Future<Tally> f : tallies) {
                    Tally t = f.get();
                    if (t.tooBig()) {
                        tooBig++;
                        continue;
                    }
                    done++;
                    plainRuns += t.plainRuns();
                    runs += t.runs();
                    lost += t.lost() ? 1 : 0;
                    extra += t.extra() ? 1 : 0;
                    if (t.shown() != null && shown++ < 3) {
                        System.out.println(t.shown());
                    }
                }
                programBounds += done;
                losing += lost;
                String what = s.name() != null ? s.name() + " (" + s.threads() + " threads x " + s.length() + (s.tso() ? ", TSO" : "") + ")"
                        : String.format("%d threads x %d, %d vars, %d locks%s%s", s.threads(), s.length(), s.vars(), s.locks(), s.tso() ? ", TSO" : "", s.time() ? ", time" : "");
                System.out.println(String.format("%s, %s: %d programs (%d too big), plain %d runs; %s %d (%.1fx) loses in %d, adds in %d",
                        what, unbounded ? "no bound" : "bound " + b, done, tooBig, plainRuns, r == Reduction.SLEEP_SETS ? "sleep sets" : "needed departures",
                        runs, plainRuns / (double) Math.max(1, runs), lost, extra));
            }
        }
        pool.shutdown();
        System.out.println("in all: " + programBounds + " program-bounds, " + losing + " lose an outcome");
    }
}
