package nz.rd.determino.interp.jit;

import nz.rd.determino.interp.Platform;

/**
 * How much of a thread's stack a JVM's code uses: the bytes a thread's stack has, and the bytes one method's frame
 * takes in the tier it runs in. The machine adds the frames up and throws StackOverflowError when a call would pass
 * the limit, so how deep a program gets is a property of the platform and the same in every run.
 *
 * <p>EVERY NUMBER HERE IS A PLACEHOLDER, to be measured or read from source; none is sourced. What is known, of
 * plain JDK 21 on x86-64 Linux with a 1 MB stack: a method that only calls itself goes about 45,000 deep in its
 * first run and about 59,000 in the next. The C2 numbers below were chosen to give about the second (59,392);
 * that fit is one point and makes nothing measured. The first can't be given at all: it is a run whose frames
 * change tier on the way, and a platform here has one tier for every frame.
 *
 * <p>Simple on purpose: a method that has a model in place of its body (a native, an intrinsic) takes nothing; a
 * compiled frame does not grow by what is inlined into it or shrink by what is kept in registers beyond the fixed
 * guess below; OpenJ9 is given HotSpot's numbers.
 */
public final class StackUse {
    private final int word;
    private final Platform.Tier tier;
    private final long defaultBytes;

    private StackUse(int word, Platform.Tier tier, long defaultBytes) {
        this.word = word;
        this.tier = tier;
        this.defaultBytes = defaultBytes;
    }

    public static StackUse of(Platform p) {
        boolean narrow = p.arch() == Platform.Arch.X86_32 || p.arch() == Platform.Arch.ARM32;
        long kb = switch (p.arch()) {
            case X86_64, SEQUENTIAL, WEAKEST -> 1024; // the known case: 1 MB
            case AARCH64, PPC64 -> 2048; // placeholder, from memory
            case X86_32, ARM32 -> 320; // placeholder, from memory
        };
        return new StackUse(narrow ? 4 : 8, p.tier(), kb * 1024);
    }

    /**
     * The bytes frames may fill on a thread asked for with {@code requested} bytes of stack (Thread's stackSize; 0: the
     * platform's default): the stack less what the JVM keeps back at its end, in which it makes the error.
     */
    public long limit(long requested) {
        long stack = requested <= 0 ? defaultBytes : Math.max(requested, SMALLEST);
        return stack - KEPT_BACK;
    }

    /** The bytes a frame of a method with these many local variables and operand stack slots takes. */
    public long frameBytes(int maxLocals, int maxStack) {
        return (long) word * switch (tier) {
            case INTERPRETER -> INTERPRETER_FIXED_WORDS + maxLocals + maxStack;
            case C1 -> C1_FIXED_WORDS + maxLocals + maxStack;
            case C2 -> C2_FIXED_WORDS;
        };
    }

    // Placeholders, all of them.
    /** Kept back at the stack's end (guard and shadow pages). 24 pages of 4 KB: with C2's 16 bytes it gives the known 59,000. */
    private static final long KEPT_BACK = 24 * 4096;
    /** A request for less stack than this gets this. */
    private static final long SMALLEST = 2 * KEPT_BACK;
    /** An interpreter frame's fixed part (return address, saved registers, method, pointers to its locals and stack), in words. */
    private static final int INTERPRETER_FIXED_WORDS = 12;
    /** A C1 frame's fixed part; its locals and stack are taken as one slot each. */
    private static final int C1_FIXED_WORDS = 4;
    /** A C2 frame: the return address and the saved frame pointer; locals taken as living in registers. */
    private static final int C2_FIXED_WORDS = 2;
}
