package nz.rd.determino.interp.jit;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.Memory.Barrier;
import nz.rd.determino.interp.cpu.Memory.LoadKind;
import nz.rd.determino.interp.cpu.Memory.StoreKind;

/**
 * What a monitor's entry and exit do to its lock word, by the state the monitor is in: the spec's
 * {@code spec/monitor-states.md} (its tables Entry and Exit; source rows corpus/hotspot-monitors HM7 to HM23), one
 * cell here for one cell there. Who may hold a monitor is the machine's business (vm.Machine); this is only what
 * the instruction that touches the lock word orders on the processor, which differs by state: on JDK 25 a nested
 * entry touches only the thread's own lock stack and orders nothing, on any processor; on JDK 21 under C2 the exit of
 * an inflated monitor is a plain store on x86-64.
 *
 * <p>Simplified against the page: the tables are C2's, used for every tier (the interpreter and C1 are stronger in
 * a few cells, HM9, HM13); AArch64 is with the atomic instructions (LSE); a monitor once inflated stays so; ARM32
 * and x86-32 take the 64-bit rows, unsourced. OpenJ9 and the sequential machine order everything at every entry and
 * exit. The weakest platform keeps Java's one rule: an unlock is before every later lock of the same monitor.
 */
public final class MonitorCode {
    /** The state of the monitor as its thread comes to it. */
    public enum State {
        /** Not inflated; the first entry, or the last exit. */
        THIN,
        /** Not inflated; the thread holds it already, and still will after an exit. */
        THIN_NESTED,
        /** Inflated (it was waited on or contended for); first entry or last exit, nobody queued. */
        INFLATED,
        INFLATED_NESTED,
        /** Contended, someone queued, or any other path through the runtime. */
        RUNTIME
    }

    /** What touches the lock word. */
    private enum Word { NOTHING, ATOMIC, FAILING_ATOMIC, STORE }

    /** One cell: a barrier before, the instruction on the word and the kinds of its load and store, a barrier after. */
    private record Cell(Barrier before, Word word, LoadKind load, StoreKind store, Barrier after) {}

    private static final Cell NOTHING = new Cell(null, Word.NOTHING, null, null, null);
    private static final Cell FULL = new Cell(null, Word.ATOMIC, LoadKind.ACQUIRE, StoreKind.RELEASE, Barrier.FULL);
    private static final Cell ACQUIRE_AND_RELEASE = new Cell(null, Word.ATOMIC, LoadKind.ACQUIRE, StoreKind.RELEASE, null);
    private static final Cell ACQUIRE = new Cell(null, Word.ATOMIC, LoadKind.ACQUIRE, StoreKind.PLAIN, null);
    private static final Cell RELEASE = new Cell(null, Word.ATOMIC, LoadKind.PLAIN, StoreKind.RELEASE, null);
    /** A compare-and-set that fails: its load, and no store. */
    private static final Cell FAILING_ACQUIRE = new Cell(null, Word.FAILING_ATOMIC, LoadKind.ACQUIRE, null, null);
    private static final Cell FAILING_FULL = new Cell(null, Word.FAILING_ATOMIC, LoadKind.ACQUIRE, null, Barrier.FULL);
    private static final Cell PLAIN_STORE = new Cell(null, Word.STORE, null, StoreKind.PLAIN, null);
    private static final Cell RELEASE_STORE = new Cell(null, Word.STORE, null, StoreKind.RELEASE, null);

    private final Platform p;
    private final Memory mem;

    public MonitorCode(Platform p, Memory mem) {
        this.p = p;
        this.mem = mem;
    }

    private Cell enter(State s) {
        boolean jdk21 = p.jdk() < 25;
        if (p.vm() != Platform.Vm.HOTSPOT || s == State.RUNTIME) {
            return FULL;
        }
        return switch (p.arch()) {
            case SEQUENTIAL -> FULL;
            case WEAKEST -> s == State.THIN || s == State.INFLATED ? ACQUIRE : NOTHING;
            case X86_64, X86_32 -> switch (s) {
                case THIN, INFLATED -> FULL; // lock cmpxchg
                case THIN_NESTED -> jdk21 ? FAILING_FULL : NOTHING; // 21: the lock cmpxchg runs and fails (HM21); 25: the lock stack only (HM22)
                default -> FAILING_FULL; // HM23
            };
            case AARCH64, ARM32 -> switch (s) {
                case THIN, INFLATED -> jdk21 ? ACQUIRE_AND_RELEASE : ACQUIRE; // casal; 25: casa (HM7, HM8, HM14)
                case THIN_NESTED -> jdk21 ? FAILING_ACQUIRE : NOTHING;
                default -> FAILING_ACQUIRE;
            };
            case PPC64 -> switch (s) {
                // lwsync; ldarx/stdcx.; isync, and on 25 no lwsync for a monitor not inflated (HM7, HM8, HM14)
                case THIN -> new Cell(jdk21 ? Barrier.LWSYNC : null, Word.ATOMIC, LoadKind.PLAIN, StoreKind.PLAIN, Barrier.ISYNC);
                case INFLATED -> new Cell(Barrier.LWSYNC, Word.ATOMIC, LoadKind.PLAIN, StoreKind.PLAIN, Barrier.ISYNC);
                case THIN_NESTED -> NOTHING; // 21: a plain load; 25: the lock stack
                default -> new Cell(Barrier.LWSYNC, Word.FAILING_ATOMIC, LoadKind.PLAIN, null, Barrier.ISYNC);
            };
        };
    }

    private Cell exit(State s) {
        boolean jdk21 = p.jdk() < 25;
        if (p.vm() != Platform.Vm.HOTSPOT || s == State.RUNTIME) {
            return FULL;
        }
        if (s == State.THIN_NESTED || s == State.INFLATED_NESTED) {
            return p.arch() == Arch.SEQUENTIAL ? FULL : NOTHING; // HM21 to HM23
        }
        return switch (p.arch()) {
            case SEQUENTIAL -> FULL;
            case WEAKEST -> RELEASE_STORE;
            case X86_64, X86_32 -> s == State.THIN ? FULL // lock cmpxchg (HM11)
                    : jdk21 ? PLAIN_STORE // a plain store of the owner, nothing after it (HM17)
                    : FULL; // store; lock addl (HM18)
            case AARCH64, ARM32 -> s == State.THIN ? RELEASE // casl
                    : jdk21 ? RELEASE_STORE // stlr
                    : new Cell(null, Word.STORE, null, StoreKind.RELEASE, Barrier.FULL); // stlr; dmb ish
            case PPC64 -> s == State.THIN ? new Cell(Barrier.LWSYNC, Word.ATOMIC, LoadKind.PLAIN, StoreKind.PLAIN, null)
                    : new Cell(Barrier.LWSYNC, Word.STORE, null, StoreKind.PLAIN, jdk21 ? null : Barrier.FULL);
        };
    }

    /** The entry's instruction on the lock word; {@code to} gives the word's new value. */
    public void enter(int thread, Loc word, State state, UnaryOperator<Object> to) {
        run(enter(state), thread, word, to);
    }

    public void exit(int thread, Loc word, State state, UnaryOperator<Object> to) {
        run(exit(state), thread, word, to);
    }

    private void run(Cell c, int t, Loc word, UnaryOperator<Object> to) {
        if (c.before != null) {
            mem.barrier(t, c.before);
        }
        switch (c.word) {
            case NOTHING -> {}
            case ATOMIC -> mem.atomic(t, word, 0, 0, to, c.load, c.store);
            case FAILING_ATOMIC -> mem.atomic(t, word, 0, 0, old -> Memory.NO_WRITE, c.load, StoreKind.PLAIN);
            case STORE -> mem.store(t, word, to.apply(null), 0, 0, c.store);
        }
        if (c.after != null) {
            mem.barrier(t, c.after);
        }
    }
}
