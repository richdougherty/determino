package nz.rd.determino.internal.engine.toy;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * What toy programs are written with: shared variables under a memory model, a mutex, sleeping, joining. Each is a
 * few lines on {@link Ctx#step} and {@link Ctx#await}: the engine has no notion of any of them.
 */
public final class Toy {
    private Toy() {}

    public static final class Var {
        final String name;
        public int value;

        public Var(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** Which values reads see. */
    public interface Memory {
        int read(Ctx ctx, Var v, String site);

        void write(Ctx ctx, Var v, int value, String site);

        /** Returns once this thread's earlier writes are visible to everyone. */
        default void fence(Ctx ctx) {}
    }

    /** Sequential consistency. */
    public static Memory sc() {
        return new Memory() {
            @Override
            public int read(Ctx ctx, Var v, String site) {
                ctx.step(Op.use("read", v.name).at(site));
                return v.value;
            }

            @Override
            public void write(Ctx ctx, Var v, int value, String site) {
                ctx.step(Op.change("write", v.name).at(site));
                v.value = value;
            }
        };
    }

    /**
     * x86-TSO. A write goes into its thread's store buffer; the buffer is an agent, whose step lets the oldest
     * write reach memory. Usually it steps at once (it is eager), so the usual run is sequentially consistent, and
     * "the store stays buffered while a thread goes on" is a departure like any preemption.
     */
    public static Memory tso() {
        return new Memory() {
            private final Map<String, Buffer> buffers = new HashMap<>();

            private Buffer buffer(Ctx ctx) {
                return buffers.computeIfAbsent(ctx.id(), id -> {
                    Buffer b = new Buffer(ctx.name());
                    ctx.engine().add(b);
                    return b;
                });
            }

            @Override
            public int read(Ctx ctx, Var v, String site) {
                ctx.step(Op.use("read", v.name).at(site));
                Buffer b = buffers.get(ctx.id());
                if (b != null) {
                    for (var it = b.stores.descendingIterator(); it.hasNext(); ) {
                        Store s = it.next();
                        if (s.var == v) {
                            return s.value;
                        }
                    }
                }
                return v.value;
            }

            @Override
            public void write(Ctx ctx, Var v, int value, String site) {
                // Not memory yet, but it declares the variable all the same: when this step is taken decides when its
                // buffer's step can be. An op has to cover what the agents its step sets going will touch.
                // And it changes its buffer, as the buffer's own step does: a store that joins one already left behind
                // is left behind with it, so it matters which of the two comes first.
                Buffer b = buffer(ctx);
                ctx.step(Op.change("store", v.name).at(site).changing(b.queue));
                b.stores.add(new Store(v, value));
            }

            @Override
            public void fence(Ctx ctx) {
                // The thread drains its own buffer, a step a store: it is the processor that does it, and a thread at
                // a fence is not a thread waiting for someone else.
                Buffer b = buffers.get(ctx.id());
                while (b != null && !b.stores.isEmpty()) {
                    ctx.stepFor(b);
                }
            }
        };
    }

    private record Store(Var var, int value) {}

    private static final class Buffer extends Engine.Internal {
        final ArrayDeque<Store> stores = new ArrayDeque<>();
        final Op.Unsaid queue;

        Buffer(String thread) {
            super("buffer of " + thread, Engine.Rank.EAGER);
            queue = new Op.Unsaid("buffer of " + thread);
        }

        @Override
        protected Op pending() {
            return Op.change("store reaches memory:", stores.peek().var.name).changing(queue);
        }

        @Override
        protected boolean enabled() {
            return !stores.isEmpty();
        }

        @Override
        protected void step(Engine.Spi engine) {
            Store s = stores.poll();
            s.var.value = s.value;
        }
    }

    public static final class Mutex {
        final String name;
        Ctx owner;

        public Mutex(String name) {
            this.name = name;
        }

        public void lock(Ctx ctx) {
            ctx.await(Op.change("lock", name), () -> owner == null, Engine.NEVER);
            owner = ctx;
        }

        /** False, at once, if it is held. */
        public boolean tryLock(Ctx ctx) {
            ctx.step(Op.change("try to lock", name));
            if (owner != null) {
                ctx.unchanged();
                return false;
            }
            owner = ctx;
            return true;
        }

        /** False if {@code nanos} passed first. */
        public boolean tryLock(Ctx ctx, long nanos) {
            ctx.step(Op.use("read the time", Op.TIME));
            boolean got = ctx.await(Op.change("lock", name).using(Op.TIME), () -> owner == null, ctx.now() + nanos);
            if (got) {
                owner = ctx;
            }
            return got;
        }

        public void unlock(Ctx ctx, String site) {
            ctx.step(Op.change("unlock", name).at(site));
            owner = null;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    public static void sleep(Ctx ctx, long nanos) {
        ctx.step(Op.use("read the time", Op.TIME));
        ctx.await(Op.use("wake", Op.TIME), () -> false, ctx.now() + nanos);
    }

    public static void join(Ctx ctx, Ctx other) {
        ctx.await(Op.use("join", "thread " + other.id()), () -> ctx.ended(other), Engine.NEVER);
    }

    /** A step that can fail: a resolve choice, not an agent. */
    public static boolean fails(Ctx ctx, String what, double probability) {
        return ctx.choose(what, List.of("succeeds", "fails"), probability) == 1;
    }
}
