package nz.rd.determino.world;

import java.util.List;

/** A place where a thread stops, before it does what is there. Classes are named with their package or without. */
public record Point(List<String> words) {
    public Point {
        words = List.copyOf(words);
    }

    /** The first instruction of {@code Class.method}; of one of several with a descriptor, {@code Class.method(I)V}. If that has no code, as in
     * an interface, the first instruction of whatever implements it. */
    public static Point method(String name) {
        return new Point(List.of("method", name));
    }

    /** The first instruction of a source line, in {@code Class} or {@code Class.method}. */
    public static Point line(String where, int line) {
        return new Point(List.of("line", where, Integer.toString(line)));
    }

    /** The instruction of {@code Class.method} that is so many bytes into it, as {@code javap -c} numbers them. */
    public static Point instruction(String where, int at) {
        return new Point(List.of("instruction", where, Integer.toString(at)));
    }

    /** A step on {@code Class.field} of any object, or on an object of {@code Class} as a lock. */
    public static Point place(String name) {
        return place(name, "");
    }

    /** The same, if it is of this kind: load, store, swap, lock, try lock, unlock, wait, notify and so on. */
    public static Point place(String name, String kind) {
        return new Point(List.of("place", name, kind));
    }

    public static Point load(String field) {
        return place(field, "load");
    }

    public static Point store(String field) {
        return place(field, "store");
    }

    /** The making of an object of this class, or of an array, {@code Node[]}. {@link EmulatedThread#fail} lets that fail. */
    public static Point creates(String className) {
        return new Point(List.of("new", className));
    }

    /** A step whose description, as {@link EmulatedThread#stands} gives it, has this text. */
    public static Point text(String text) {
        return new Point(List.of("text", text));
    }

    /** The very beginning of a thread, whichever. */
    public static Point begins() {
        return new Point(List.of("begins", ""));
    }

    /** The same of a thread of this name. */
    public static Point begins(String name) {
        return new Point(List.of("begins", name));
    }

    /** A machine has just written this text to its console, on this run. Of one machine: {@link Machine#says}. */
    public static Point says(String text) {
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
