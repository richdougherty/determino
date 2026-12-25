package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.internal.engine.toy.Toy.Mutex;
import nz.rd.determino.internal.engine.toy.Toy.Var;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Spins;

/**
 * What {@link ReductionCampaign} leaves out: random programs whose steps turn out in several ways (a stale read, a plain
 * choice), whose threads start threads, daemons among them, and end the run by throwing, in any mixture with stores left in
 * buffers, locks, sleeps and spins. For each program the search with nothing left out, the usual one, and the usual one on
 * four threads are to agree, and each outcome's schedule is to replay to that outcome.
 *
 * <p>Run: {@code java -cp target/classes:target/test-classes nz.rd.determino.internal.engine.MixedProgramsCampaign [programs]
 * [maxBound] [first seed]}.
 */
final class MixedProgramsCampaign {
    private MixedProgramsCampaign() {}

    enum Kind { READ, WRITE, INCREMENT, STALE, CHOOSE, LOCK, UNLOCK, AWAIT, SPAWN, DAEMON, JOIN, PRINT, TIMED_LOCK, SLEEP, TIME, SPIN, LOOP, THROW, LOCAL }

    /** @param then for a thread started here, what it does */
    record Insn(Kind kind, int a, int b, List<Insn> then) {
        @Override
        public String toString() {
            return kind + " " + a + "," + b + (then.isEmpty() ? "" : " " + then);
        }
    }

    record Program(boolean tso, boolean busy, List<List<Insn>> threads) {}

    static Program program(long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        // A few kinds each, so that they meet: with all of them, a small program has no two steps about the same thing.
        Kind[] all = Kind.values();
        Kind[] some = new Kind[4 + r.nextInt(4)];
        for (int i = 0; i < some.length; i++) {
            some[i] = all[r.nextInt(all.length)];
        }
        some[0] = Kind.READ;
        some[1] = r.nextBoolean() ? Kind.WRITE : Kind.INCREMENT;
        int threads = 1 + r.nextInt(3);
        List<List<Insn>> code = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            code.add(insns(r, some, threads == 3 ? 2 : 3, 1));
        }
        return new Program(r.nextInt(3) == 0, r.nextInt(3) == 0, code);
    }

    private static List<Insn> insns(SplittableRandom r, Kind[] some, int length, int depth) {
        List<Insn> out = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            Kind k = some[r.nextInt(some.length)];
            boolean starts = k == Kind.SPAWN || k == Kind.DAEMON;
            if (starts && depth == 0) {
                k = Kind.WRITE;
                starts = false;
            }
            out.add(new Insn(k, r.nextInt(2), 1 + r.nextInt(2), starts ? insns(r, some, 1 + r.nextInt(2), depth - 1) : List.of()));
        }
        return out;
    }

    /** The state of one run. */
    private static final class State {
        final Toy.Memory m;
        final Var[] v = {new Var("v0"), new Var("v1")};
        final List<List<Integer>> versions = List.of(new ArrayList<>(List.of(0)), new ArrayList<>(List.of(0)));
        final Mutex[] lock = {new Mutex("l0"), new Mutex("l1")};

        State(boolean tso) {
            m = tso ? Toy.tso() : Toy.sc();
        }
    }

    static Body body(Program p) {
        return main -> {
            State s = new State(p.tso());
            List<Ctx> ts = new ArrayList<>();
            for (List<Insn> code : p.threads()) {
                ts.add(main.spawn(null, c -> run(c, code, s)));
            }
            run(main, p.threads().get(0), s);
            for (Ctx t : ts) {
                Toy.join(main, t);
            }
            print(main, s.m.read(main, s.v[0], null) + "," + s.m.read(main, s.v[1], null));
        };
    }

    private static void print(Ctx c, String text) {
        c.step(Op.change("print", "out"));
        c.emit(text);
    }

    private static void run(Ctx c, List<Insn> code, State s) {
        int reg = 0;
        List<Ctx> started = new ArrayList<>();
        int at = 0;
        for (Insn in : code) {
            String site = c.id() + ":" + at++;
            Var x = s.v[in.a()];
            switch (in.kind()) {
                case READ -> reg = s.m.read(c, x, site);
                case WRITE -> s.m.write(c, x, in.b(), site);
                case INCREMENT -> s.m.write(c, x, reg + 1, site);
                case STALE -> {
                    // A variable of its own that keeps its versions: a write by this step, or a read of any of them.
                    List<Integer> versions = s.versions.get(in.a());
                    if (in.b() == 1) {
                        c.step(Op.change("add a version", "w" + in.a()).at(site));
                        versions.add(versions.size());
                    } else {
                        c.step(Op.use("read a version", "w" + in.a()).at(site));
                        List<String> options = new ArrayList<>();
                        for (int i = versions.size() - 1; i >= 0; i--) {
                            options.add("" + versions.get(i));
                        }
                        reg = Integer.parseInt(options.get(options.size() == 1 ? 0 : c.choose("version", options, 0.5)));
                    }
                }
                case CHOOSE -> reg = c.choose("choose", List.of("0", "1", "2"), 0.5);
                case LOCK -> s.lock[in.a()].lock(c);
                case UNLOCK -> {
                    s.m.fence(c);
                    s.lock[in.a()].unlock(c, site);
                }
                case AWAIT -> c.await(Op.use("await", x.toString()), () -> x.value == in.b(), Engine.NEVER);
                case SPAWN, DAEMON -> started.add(c.spawn(null, t -> run(t, in.then(), s), in.kind() == Kind.DAEMON));
                case JOIN -> {
                    if (!started.isEmpty()) {
                        Toy.join(c, started.remove(0));
                    }
                }
                case PRINT -> print(c, c.id() + "=" + reg);
                case TIMED_LOCK -> reg = s.lock[in.a()].tryLock(c, in.b() * 1000L) ? 7 : 8;
                case SLEEP -> Toy.sleep(c, in.b() * 1000L);
                case TIME -> {
                    c.step(Op.use("read the time", Op.TIME));
                    reg = (int) (c.now() / 1000 % 5);
                }
                case SPIN -> {
                    for (int i = 0; i < 3 && (reg = s.m.read(c, x, site)) != in.b(); i++) {
                        c.pause(Op.local("spin"));
                    }
                }
                case LOOP -> {
                    for (int i = 0; i < 4 && (reg = s.m.read(c, x, site)) != in.b(); i++) {
                        c.loop(site);
                    }
                }
                case THROW -> {
                    if (reg != 0) {
                        throw new IllegalStateException("reg=" + reg);
                    }
                }
                case LOCAL -> c.step(Op.local("local"));
            }
        }
        s.m.fence(c);
        print(c, c.id() + ":" + reg);
    }

    private static Explorer.Setup search(Program p, int bound, Reduction r) {
        return Explorer.of(body(p)).bound(bound).reduction(r).spins(Spins.EVERY).configure(c -> p.busy() ? c.busyTime(true) : c);
    }

    /** What is wrong with the searches of {@code p}, or null; "" if there are too many runs to say. */
    static String wrong(Program p, int bound, int cap) {
        boolean unbounded = bound == Integer.MAX_VALUE;
        SearchResult plain = search(p, bound, Reduction.NONE).maxRuns(cap).run();
        if (!plain.complete()) {
            return "";
        }
        Reduction rule = unbounded ? Reduction.SLEEP_SETS : Reduction.NEEDED_DEPARTURES;
        SearchResult reduced = search(p, bound, rule).run();
        StringBuilder wrong = new StringBuilder();
        TreeSet<String> lost = new TreeSet<>(plain.outcomes().keySet());
        lost.removeAll(reduced.outcomes().keySet());
        for (String o : lost) {
            wrong.append("\n  LOST ").append(o).append(" by ").append(plain.schedules().get(o));
        }
        if (!plain.outcomes().keySet().containsAll(reduced.outcomes().keySet())) {
            wrong.append("\n  INVENTED ").append(reduced.outcomes().keySet());
        }
        SearchResult parallel = search(p, bound, rule).threads(4).run();
        if (!List.copyOf(parallel.outcomes().keySet()).equals(List.copyOf(reduced.outcomes().keySet()))
                || parallel.runs() != reduced.runs()
                || !parallel.schedules().equals(reduced.schedules())) {
            wrong.append("\n  IN PARALLEL ").append(parallel.runs()).append(" runs, not ").append(reduced.runs())
                    .append(": ").append(parallel.outcomes().keySet()).append(" not ").append(reduced.outcomes().keySet());
        }
        for (Outcome o : reduced.outcomes().values()) {
            for (boolean text : new boolean[] {false, true}) {
                var schedule = text ? nz.rd.determino.run.Schedule.parse(o.schedule().text()) : o.schedule();
                Config c = new Config(Oracle.replay(schedule, false));
                Outcome again = Engine.run(body(p), p.busy() ? c.busyTime(true) : c);
                if (!again.label().equals(o.label()) || again.traceHash() != o.traceHash()) {
                    wrong.append("\n  REPLAYED ").append(o.label()).append(" as ").append(again).append(": ").append(o.schedule());
                }
            }
        }
        return wrong.isEmpty() ? null : wrong.toString();
    }

    public static void main(String[] args) throws Exception {
        int programs = args.length > 0 ? Integer.parseInt(args[0]) : 2_000;
        int maxBound = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        long first = args.length > 2 ? Long.parseLong(args[2]) : 0;
        ExecutorService pool = Executors.newFixedThreadPool(3);
        for (int b = 1; b <= maxBound + 1; b++) {
            int bound = b > maxBound ? Integer.MAX_VALUE : b;
            List<Future<String>> all = new ArrayList<>();
            for (long seed = first; seed < first + programs; seed++) {
                Program p = program(seed);
                all.add(pool.submit(() -> wrong(p, bound, 15_000)));
            }
            int tooBig = 0, wrong = 0;
            for (int i = 0; i < all.size(); i++) {
                String w;
                try {
                    w = all.get(i).get();
                } catch (java.util.concurrent.ExecutionException e) {
                    w = "\n  THREW " + e.getCause();
                }
                if (w != null && w.isEmpty()) {
                    tooBig++;
                } else if (w != null && wrong++ < 5) {
                    System.out.println("bound " + bound + ", seed " + (first + i) + ": " + program(first + i) + w);
                }
            }
            System.out.println("bound " + bound + ": " + programs + " programs, " + tooBig + " too big, " + wrong + " wrong");
        }
        pool.shutdown();
    }
}
