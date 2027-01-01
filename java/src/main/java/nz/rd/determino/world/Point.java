package nz.rd.determino.world;

import java.util.List;

/** A place where a thread stops before it does what is there. Name classes with or without their package. */
public record Point(List<String> words) {
    public Point {
        words = List.copyOf(words);
    }

    /**
     * The first instruction of {@code Class.method}, or of a specific method with a descriptor such as
     * {@code Class.method(I)V}. If it has no code, as in an interface, this is the first instruction of whatever
     * implements it.
     */
    public static Point method(String name) {
        return new Point(List.of("method", name));
    }

    /**
     * The first instruction of {@code Class.method}, but only when the method that called it is {@code calledFrom}, as in
     * {@code method("Connection.commit", "Pool.close")}.
     */
    public static Point method(String name, String calledFrom) {
        return new Point(List.of("method", name, "from", calledFrom));
    }

    /**
     * A return from {@code Class.method}, before the method's call ends. The value that it returns is the last of the
     * innermost call's {@link Call#operands}. A call that ends with an exception does not return.
     */
    public static Point returns(String name) {
        return new Point(List.of("returns", name));
    }

    /**
     * A {@code throw} of any exception, before it is thrown. The exception is the last of the innermost call's
     * {@link Call#operands}.
     */
    public static Point throwsException() {
        return new Point(List.of("throws"));
    }

    /** A {@code throw} of an exception of this class or of a subclass, before it is thrown. */
    public static Point throwsException(String className) {
        return new Point(List.of("throws", className));
    }

    /** A read from a TCP connection, before the thread reads. */
    public static Point readsSocket() {
        return new Point(List.of("socket", "read", ""));
    }

    /** A read from a TCP connection that has this port at either end, before the thread reads. */
    public static Point readsSocket(int port) {
        return new Point(List.of("socket", "read", Integer.toString(port)));
    }

    /** A write to a TCP connection, before the thread writes. */
    public static Point writesSocket() {
        return new Point(List.of("socket", "write", ""));
    }

    /** A write to a TCP connection that has this port at either end, before the thread writes. */
    public static Point writesSocket(int port) {
        return new Point(List.of("socket", "write", Integer.toString(port)));
    }

    /**
     * A system call that changes a file, before it is made: a write, sync, resize, creation, rename, link, or removal of a file whose
     * path begins with this. An empty path means any file.
     */
    public static Point changesFile(String path) {
        return new Point(List.of("file", path));
    }

    /** The first instruction of a method when the thread has at least this many calls on its stack. */
    public static Point stackDepth(int calls) {
        return new Point(List.of("stack", "depth", Integer.toString(calls)));
    }

    /** An allocation of native memory, or a mapping of a file, before it is made. */
    public static Point allocatesMemory() {
        return new Point(List.of("allocates", "memory", ""));
    }

    /** A free of the block at this address, or its unmapping, before it is done: see {@link AbstractProcess#nativeBlocks}. */
    public static Point freesMemory(long address) {
        return new Point(List.of("frees", "memory", Long.toString(address)));
    }

    /** A load, store, swap, free, or write by a system call that touches the block at this address, before it is done. */
    public static Point usesMemory(long address) {
        return new Point(List.of("uses", "memory", Long.toString(address)));
    }

    /** A thread cannot continue on its own: it waits for a lock, a notification, another thread, a system call, or a time. */
    public static Point blocks() {
        return new Point(List.of("blocks"));
    }

    /** A thread waits for a monitor or a lock of this class, such as {@code ReentrantLock}. */
    public static Point blocks(String name) {
        return new Point(List.of("blocks", name));
    }

    /** The first instruction of a source line, in {@code Class} or {@code Class.method}. */
    public static Point line(String where, int line) {
        return new Point(List.of("line", where, Integer.toString(line)));
    }

    /** The instruction in {@code Class.method} at the given byte offset, as {@code javap -c} numbers instructions. */
    public static Point instruction(String where, int at) {
        return new Point(List.of("instruction", where, Integer.toString(at)));
    }

    /** A step on {@code Class.field} of any object, or on an object of {@code Class} as a lock. */
    public static Point place(String name) {
        return place(name, "");
    }

    /**
     * A step on {@code Class.field} of any object, or on an object of {@code Class} as a lock, of this kind: load,
     * store, swap, lock, try lock, unlock, wait, notify, and so on.
     */
    public static Point place(String name, String kind) {
        return new Point(List.of("place", name, kind));
    }

    public static Point load(String field) {
        return place(field, "load");
    }

    public static Point store(String field) {
        return place(field, "store");
    }

    /**
     * The creation of an object of this class, or of an array such as {@code Node[]}. {@link EmulatedThread#fail} lets
     * it fail.
     */
    public static Point creates(String className) {
        return new Point(List.of("new", className));
    }

    /** A step whose description, as {@link EmulatedThread#nextStep} gives it, has this text. */
    public static Point text(String text) {
        return new Point(List.of("text", text));
    }

    /** The beginning of any thread. */
    public static Point begins() {
        return new Point(List.of("begins", ""));
    }

    /** The beginning of a thread with this name. */
    public static Point begins(String name) {
        return new Point(List.of("begins", name));
    }

    /** Before {@code LockSupport.park} of the thread with this name, or of any thread if it is empty. Includes those of {@code java.util.concurrent}. */
    public static Point parks(String name) {
        return new Point(List.of("parks", name));
    }

    /** Before {@code LockSupport.unpark} of the thread with this name, or of any thread if it is empty. Includes those of {@code java.util.concurrent}. */
    public static Point unparks(String name) {
        return new Point(List.of("unparks", name));
    }

    /** Before {@code Thread.interrupt} of the thread with this name, or of any thread if it is empty. */
    public static Point interrupts(String name) {
        return new Point(List.of("interrupts", name));
    }

    /** Before {@code Thread.start} of the thread with this name, or of any thread if it is empty. */
    public static Point starts(String name) {
        return new Point(List.of("starts", name));
    }

    /** A machine has just written this text to its console on this run. For one machine, see {@link Machine#outputs}. */
    public static Point outputs(String text) {
        return new Point(List.of("says", "", text));
    }

    /** The thread is gone; of any thread, one that ends on this run. */
    public static Point ends() {
        return new Point(List.of("ends"));
    }

    @Override
    public String toString() {
        return words.get(0) + "(" + String.join(", ", words.subList(1, words.size())) + ")";
    }
}
