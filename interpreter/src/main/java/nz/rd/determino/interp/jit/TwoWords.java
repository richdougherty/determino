package nz.rd.determino.interp.jit;

import static nz.rd.determino.interp.jit.Wide.Type.DOUBLE;
import static nz.rd.determino.interp.jit.Wide.Where.FIELD;
import static nz.rd.determino.interp.jit.Wide.Words.EITHER_ORDER;
import static nz.rd.determino.interp.jit.Wide.Words.HIGH_THEN_LOW;
import static nz.rd.determino.interp.jit.Wide.Words.LOW_THEN_HIGH;
import static nz.rd.determino.interp.jit.Wide.Words.WHOLE;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.Wide.Words;
import nz.rd.determino.interp.sched.Chooser;

/**
 * A 32-bit JVM's code: as the code it wraps, but some accesses of a long or a double are two accesses, one for each
 * 32-bit word, so that another thread can see one word of a write and not yet the other (the language allows it for
 * what is not volatile, JLS 17.7). Which accesses, and which word first, is one table for each processor
 * ({@link #X86_32}, {@link #ARM32}), written from a reading of HotSpot's two 32-bit ports (jdk21u and jdk-25+36,
 * read from source, nothing run; to be corpus/hotspot-32bit/notes.md L1 to L33 and spec/hotspot-ports.md). The
 * quoted comments in the tables are that reading's words. {@link #JAVA} is the language's own rule, for the
 * weakest platform.
 *
 * <p>Where the facts leave something open, the simple form taken here:
 * <ul>
 * <li>"high first when the base or index register is the low half's register" (C1, both processors) needs the
 * compiler's choice of registers, which nothing here has: such an access is low then high like the rest. On x86-32
 * that hides the outcomes of a high-first read; on ARM32 the processor model orders the two stores no way anyway.
 * <li>A constant stored high first (x86-32 C1) needs knowing that the value is a constant: here only a value pushed
 * by the instruction just before ({@link Wide}). Whether a volatile constant store in C1 is also two immediate
 * stores was not in the facts: it is whole here.
 * <li>"a volatile long site that C1 has to patch takes the plain path; whether it can run as two stores wasn't
 * read": whole here.
 * <li>ARM32's volatile long is whole here though it rests on one multi-word instruction
 * (ldmia/stmia, or a VFP move in C2) and not on ldrexd/strexd or a lock, and the ARMv7 manual does not promise such
 * an instruction to be atomic. So "never torn" for a volatile long on ARM32 is this model's word, not the
 * processor's.
 * <li>ARM32's interpreter moves a double field "as a long" on its slow path only; which accesses take the slow path
 * was not read, so every interpreter access of a plain double field may be two words.
 * </ul>
 *
 * <p>Not here: Unsafe and VarHandle accesses of a long or double are whole; OpenJ9 has no 32-bit table and is
 * refused; and everything else about the two processors is still their 64-bit relative's table (for ARM32 that is
 * too strong: ARMv7 needs storage in which a store need not reach all other processors at once, as POWER does, and
 * its barriers are dmb and dmb st only).
 */
final class TwoWords extends AccessCode {
    /** A processor's table: how one access of a long or double reaches memory. */
    interface Table {
        Words words(Wide access);
    }

    /** x86-32, HotSpot of JDK 21 only ("the port's files are absent at jdk-25+36": Platform refuses that). */
    static Table X86_32(Tier tier) {
        return a -> {
            boolean plain = a.mode() == Mode.PLAIN;
            if (a.type() == DOUBLE) {
                // "double: one move (SSE2 or x87) everywhere, plain or volatile; except C1's constant double, two
                // immediate stores high first."
                return tier == Tier.C1 && plain && a.constant() ? HIGH_THEN_LOW : WHOLE;
            }
            if (!plain) {
                // "volatile long: one SSE2 move (movsd/movdbl) or x87 fild/fistp when no SSE2, in all three; a locked
                // add after a write."
                return WHOLE;
            }
            return switch (tier) {
                // "Interpreter: a long FIELD, plain or volatile, is moved WHOLE through the x87 stack (fild, fistp),
                // read and write. A long[] ELEMENT is two 32-bit moves, low then high."
                case INTERPRETER -> a.where() == FIELD ? WHOLE : LOW_THEN_HIGH;
                // "C1: plain long, field or element, is two moves, low then high (high first when the base or index
                // register is the low half's register). A CONSTANT long or double stored is two immediate stores,
                // HIGH word first."
                case C1 -> a.constant() ? HIGH_THEN_LOW : LOW_THEN_HIGH;
                // "C2: plain long is two moves, low then high; constants go through registers."
                case C2 -> LOW_THEN_HIGH;
            };
        };
    }

    /** ARM32, HotSpot of JDK 21 and 25 alike. "Elements: as fields on ARM32." */
    static Table ARM32(Tier tier) {
        return a -> {
            if (a.mode() != Mode.PLAIN) {
                // "C1: ... volatile is one ldmia/stmia." "C2: ... volatile is ldmia/stmia or through a VFP register
                // (fldd/fstd)." Interpreter: "one ldmia/stmia ... plain or volatile". "keep volatile whole with a note."
                return WHOLE;
            }
            if (a.type() == DOUBLE) {
                // "double: one VFP instruction, except the interpreter's slow field path, which moves it as a long."
                return tier == Tier.INTERPRETER && a.where() == FIELD ? EITHER_ORDER : WHOLE;
            }
            return switch (tier) {
                // "Interpreter: one ldmia/stmia of the register pair for every long, field or element"; "make the plain
                // ones two accesses with ... EITHER order for ldrd/strd and ldmia/stmia".
                case INTERPRETER -> EITHER_ORDER;
                // "C1: plain is two ldr/str, low then high (high first when the base register is the low half's)."
                case C1 -> LOW_THEN_HIGH;
                // "C2: plain is one ldrd/strd, with a fallback of two instructions low then high": the fallback's
                // order is one of the two that ldrd/strd may take.
                case C2 -> EITHER_ORDER;
            };
        };
    }

    /** No JVM (JLS 17.7): a long or double that is not volatile may be read and written as two halves, in no order given. */
    static final Table JAVA = a -> a.mode() == Mode.PLAIN ? EITHER_ORDER : WHOLE;

    private final AccessCode whole;
    private final Table table;
    private final Chooser chooser;

    TwoWords(AccessCode whole, Table table, Chooser chooser) {
        super(whole.mem);
        this.whole = whole;
        this.table = table;
        this.chooser = chooser;
    }

    @Override
    public boolean splitsWide() {
        return true;
    }

    @Override
    public Words words(Wide access) {
        return table.words(access);
    }

    @Override
    public boolean highFirst(Words words) {
        return words == EITHER_ORDER ? chooser.choose("which word of two first", 2) == 1 : words == HIGH_THEN_LOW;
    }

    @Override
    public Object read(int t, Loc loc, long va, Mode mode) {
        return whole.read(t, loc, va, mode);
    }

    @Override
    public void write(int t, Loc loc, Object v, long va, long vd, Mode mode) {
        whole.write(t, loc, v, va, vd, mode);
    }

    @Override
    public Object update(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        return whole.update(t, loc, va, vd, update, mode);
    }

    @Override
    public Object swap(int t, Loc loc, long va, long vd, UnaryOperator<Object> update, Mode mode) {
        return whole.swap(t, loc, va, vd, update, mode);
    }

    @Override
    public void fence(int t, Fence fence) {
        whole.fence(t, fence);
    }

    @Override
    public void finalFieldsSet(int t) {
        whole.finalFieldsSet(t);
    }
}
