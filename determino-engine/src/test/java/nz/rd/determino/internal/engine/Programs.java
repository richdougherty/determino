package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.internal.engine.toy.Toy.Mutex;
import nz.rd.determino.internal.engine.toy.Toy.Var;

/** Toy programs for the engine tests. Each builds its own state, so one value serves many runs. */
public final class Programs {
    private Programs() {}

    public interface MemoryMaker {
        Toy.Memory make();
    }

    /** Two threads each add one to a counter, {@code n} times, without a lock. */
    public static Body racyCounter(int n) {
        return main -> {
            Toy.Memory m = Toy.sc();
            Var count = new Var("count");
            Body adder = t -> {
                for (int i = 0; i < n; i++) {
                    int seen = m.read(t, count, "Counter.add:read");
                    m.write(t, count, seen + 1, "Counter.add:write");
                }
            };
            Ctx a = main.spawn("a", adder), b = main.spawn("b", adder);
            Toy.join(main, a);
            Toy.join(main, b);
            main.emit("count=" + count.value);
        };
    }

    /** Store buffering: x = 1; r1 = y || y = 1; r2 = x. "0 0" needs both stores still buffered at both reads. */
    public static Body storeBuffering(MemoryMaker memory, boolean fenced) {
        return main -> {
            Toy.Memory m = memory.make();
            Var x = new Var("x"), y = new Var("y");
            int[] r = new int[2];
            Ctx a = main.spawn("a", t -> {
                m.write(t, x, 1, "SB.a:store");
                if (fenced) {
                    m.fence(t);
                }
                r[0] = m.read(t, y, "SB.a:load");
            });
            Ctx b = main.spawn("b", t -> {
                m.write(t, y, 1, "SB.b:store");
                if (fenced) {
                    m.fence(t);
                }
                r[1] = m.read(t, x, "SB.b:load");
            });
            Toy.join(main, a);
            Toy.join(main, b);
            main.emit(r[0] + " " + r[1]);
        };
    }

    /** A lease that times out against a release: the waiter gives up after {@code timeout}; the holder works for {@code work}. */
    public static Body leaseTimeout(long work, long timeout) {
        return main -> {
            Mutex lease = new Mutex("lease");
            lease.lock(main);
            Ctx waiter = main.spawn("waiter", t -> {
                boolean got = lease.tryLock(t, timeout);
                t.emit(got ? "leased" : "timed out");
            });
            Ctx holder = main.spawn("holder", t -> {
                Toy.sleep(t, work);
                t.step(Op.local("about to release").at("Pool.release:before"));
                // Hand-over: main locked it, the holder releases it (a toy: ownership isn't checked).
                lease.unlock(t, "Pool.release:unlock");
            });
            Toy.join(main, waiter);
            Toy.join(main, holder);
        };
    }

    /** A spinner polling a flag that a sleeper sets after {@code nanos}: ends only if time passes for the spinner. */
    public static Body spinForSleeper(long nanos) {
        return main -> {
            Toy.Memory m = Toy.sc();
            Var done = new Var("done");
            Ctx sleeper = main.spawn("sleeper", t -> {
                Toy.sleep(t, nanos);
                m.write(t, done, 1, null);
            });
            int spins = 0;
            while (m.read(main, done, null) == 0) {
                spins++;
            }
            main.emit("spun, then saw done at " + main.now() / 1_000_000 + " ms");
        };
    }

    /**
     * {@code spinners} threads each wait for a flag in a loop that only looks ({@code while (flag == 0) {}}), and a
     * writer, started last, sets it. Ends only if the writer gets to run.
     */
    public static Body spinnersAndWriter(int spinners) {
        return main -> {
            Toy.Memory m = Toy.sc();
            Var flag = new Var("flag");
            List<Ctx> all = new ArrayList<>();
            for (int i = 0; i < spinners; i++) {
                all.add(main.spawn("spinner" + i, t -> {
                    while (m.read(t, flag, null) == 0) {
                        t.loop("the loop");
                    }
                }));
            }
            all.add(main.spawn("writer", t -> m.write(t, flag, 1, null)));
            for (Ctx t : all) {
                Toy.join(main, t);
            }
            main.emit("done");
        };
    }

    /** {@code threads} threads, each parked forever on a lock main holds; main ends. For measuring teardown. */
    public static Body parkedAtEnd(int threads) {
        return main -> {
            Mutex held = new Mutex("held");
            held.lock(main);
            for (int i = 0; i < threads; i++) {
                main.spawn("parked" + i, t -> held.lock(t));
            }
            main.emit("main done");
        };
    }

    // ---- random small programs, for checking reduction against plain search ----

    private record Insn(int kind, int var, int value) {}

    /**
     * A random program: {@code threads} threads of {@code length} instructions over {@code vars} shared variables and
     * one lock (read into a register, write a constant, write register + 1, a locked increment). Its output is the
     * final memory and every register.
     */
    public static Body random(long seed, int threads, int length, int vars, MemoryMaker memory) {
        SplittableRandom r = new SplittableRandom(seed);
        List<List<Insn>> code = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            List<Insn> insns = new ArrayList<>();
            for (int i = 0; i < length; i++) {
                insns.add(new Insn(r.nextInt(4), r.nextInt(vars), 1 + r.nextInt(3)));
            }
            code.add(insns);
        }
        return main -> {
            Toy.Memory m = memory.make();
            Var[] v = new Var[vars];
            for (int i = 0; i < vars; i++) {
                v[i] = new Var("v" + i);
            }
            Mutex lock = new Mutex("lock");
            int[] reg = new int[threads];
            List<Ctx> ts = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int me = t;
                ts.add(main.spawn("t" + t, c -> {
                    for (Insn in : code.get(me)) {
                        switch (in.kind()) {
                            case 0 -> reg[me] = m.read(c, v[in.var()], null);
                            case 1 -> m.write(c, v[in.var()], in.value(), null);
                            case 2 -> m.write(c, v[in.var()], reg[me] + 1, null);
                            default -> {
                                lock.lock(c);
                                int seen = m.read(c, v[in.var()], null);
                                m.write(c, v[in.var()], seen + in.value(), null);
                                m.fence(c);
                                lock.unlock(c, null);
                            }
                        }
                    }
                    m.fence(c); // A thread's stores have reached memory by the time it has ended.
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
}
