package nz.rd.determino.interp.vm;

import java.util.function.Consumer;
import nz.rd.determino.interp.cpu.Late;
import nz.rd.determino.interp.cpu.Memory;

/** One method's activation. Each value has its dependency beside it (see {@link nz.rd.determino.interp.cpu.Memory}). */
final class Frame {
    final Klass.Method m;
    final Object[] locals;
    final long[] localDeps;
    final Object[] stack;
    final long[] stackDeps;
    int sp;
    /**
     * The first word of a long or double already read by the instruction at pc, where that read is two (jit.TwoWords),
     * and whether it is the high one.
     */
    Integer firstWord;
    boolean highFirst;
    /** The bytes of its thread's stack it takes (jit.StackUse). */
    long bytes;
    int pc;
    /** The instruction at pc - 1 is a call that has not returned: where an exception from it is looked up. */
    boolean inCall;
    /** The dependencies of what this instruction has popped so far: what its results depend on. */
    long dep;
    /** The object whose monitor this synchronized method holds. */
    Ref locked;
    /** If set, the returned value goes here and not to the caller's stack. */
    Consumer<Object> onReturn;
    /** What {@link #onReturn} will do something with, if that is an object: so that it is part of the machine's state. */
    Object onReturnHolds;
    /** If this frame is a class's initializer: the class. */
    Klass initializing;

    private final Memory mem;

    Frame(Klass.Method m, Memory mem) {
        this.m = m;
        this.mem = mem;
        this.locals = new Object[m.node.maxLocals];
        this.localDeps = new long[m.node.maxLocals];
        this.stack = new Object[m.node.maxStack + 2];
        this.stackDeps = new long[m.node.maxStack + 2];
    }

    /** A frame of no method, to work something out on: see Interp.pure. */
    Frame(Memory mem) {
        this.m = null;
        this.mem = mem;
        this.locals = new Object[0];
        this.localDeps = new long[0];
        this.stack = new Object[4];
        this.stackDeps = new long[4];
    }

    void push(Object v) {
        stackDeps[sp] = dep;
        stack[sp++] = v;
    }

    void push(Object v, long d) {
        stackDeps[sp] = d;
        stack[sp++] = v;
    }

    /** Pops a value to use it. */
    Object pop() {
        return Late.value(popRaw());
    }

    /** Pops a value to move it: a load's unfinished value stays one. */
    Object popRaw() {
        Object v = stack[--sp];
        dep = mem.join(dep, stackDeps[sp]);
        stack[sp] = null;
        return v;
    }

    int popInt() {
        return (Integer) pop();
    }

    long popLong() {
        return (Long) pop();
    }

    float popFloat() {
        return (Float) pop();
    }

    double popDouble() {
        return (Double) pop();
    }

    Object peek(int fromTop) {
        return Late.value(stack[sp - 1 - fromTop]);
    }

    Object peekRaw(int fromTop) {
        return stack[sp - 1 - fromTop];
    }
}
