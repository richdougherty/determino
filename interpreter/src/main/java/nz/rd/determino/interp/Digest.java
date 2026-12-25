package nz.rd.determino.interp;

import nz.rd.determino.interp.cpu.Late;

/**
 * A machine's state as 128 bits, for a search that does not go on from a state it has been in before.
 *
 * <p>Each layer feeds what its state is ({@link State}). The two halves are mixed apart with different multipliers,
 * so the result behaves as 128 random bits: among a billion states the chance that any two share a digest is about
 * 10^-21. A collision would make the search take a new state for a seen one and leave its futures out; nothing guards
 * against that but this number.
 *
 * <p>What has no order of its own (the objects of a heap, the entries of a hash table) is fed as a sum of digests,
 * each made apart ({@link #apart}, {@link #addUnordered}).
 *
 * <p><b>The same telling, as lines.</b> A digest made by {@link #listing} also keeps each thing it is fed as a line
 * of text, {@code path/name = value}: {@link #in} and {@link #out} say where in the state the telling is,
 * {@link #named} names the next value, and a value with no name is numbered within its place. The lines, sorted
 * ({@link #lines}), are the whole state as a reader can compare it: two states with one digest have the same lines,
 * and where two states differ a line differs. Names change no digest.
 */
public final class Digest {
    /** How things that are not plain values are fed: objects by their names, and so on. */
    public interface Names {
        void name(Object o, Digest into);
    }

    /** A finished digest. */
    public record Key(long a, long b) {}

    private final Names names;
    private long a = 0x243F6A8885A308D3L;
    private long b = 0x13198A2E03707344L;
    private long sumA;
    private long sumB;
    /** The telling as lines, or null where only the digest is wanted. */
    private java.util.List<String> lines;
    private final java.util.ArrayDeque<String> places = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<int[]> counts = new java.util.ArrayDeque<>();
    private String path = "";
    private int[] count = new int[1];
    private String name;
    private boolean quiet; // inside one value that is fed as several numbers: one line, not many

    public Digest(Names names) {
        this.names = names;
    }

    /** A digest that also keeps what it is fed as lines. */
    public static Digest listing(Names names) {
        Digest d = new Digest(names);
        d.lines = new java.util.ArrayList<>();
        return d;
    }

    /** Whether lines are kept: for a caller that would make a name only for them. */
    public boolean listing() {
        return lines != null;
    }

    /** What follows, until {@link #out}, is told of this part of the state. */
    public Digest in(String kind, Object which) {
        if (lines != null) {
            places.push(path);
            counts.push(count);
            path = path + kind + (which == null ? "" : " " + which) + "/";
            count = new int[1];
        }
        return this;
    }

    public Digest in(String kind) {
        return in(kind, null);
    }

    public Digest out() {
        if (lines != null) {
            path = places.pop();
            count = counts.pop();
        }
        return this;
    }

    /** The name of the next value fed. */
    public Digest named(String name) {
        this.name = name;
        return this;
    }

    /** The lines, sorted: the state as text. */
    public java.util.List<String> lines() {
        java.util.List<String> sorted = new java.util.ArrayList<>(lines);
        java.util.Collections.sort(sorted);
        return sorted;
    }

    private void line(Object text) {
        if (lines != null && !quiet) {
            lines.add(path + (name != null ? name : "#" + count[0]++) + " = " + text);
        }
        name = null;
    }

    /** One value that is fed as several numbers, told as one line. */
    public Digest said(Object text, long... numbers) {
        line(text);
        for (long x : numbers) {
            mix(x);
        }
        return this;
    }

    /** One value that is fed as a number and letters, told as one line. */
    public Digest said(Object text, long number, CharSequence letters) {
        line(text);
        return quietly(() -> mix(number).add(letters));
    }

    public Digest add(long x) {
        line(x);
        return mix(x);
    }

    private Digest mix(long x) {
        a = (a ^ x) * 0x9E3779B97F4A7C15L;
        a ^= a >>> 29;
        b = (Long.rotateLeft(b, 23) + x) * 0xBF58476D1CE4E5B9L;
        b ^= b >>> 32;
        return this;
    }

    public Digest add(boolean x) {
        line(x);
        return mix(x ? 1 : 2);
    }

    public Digest add(CharSequence s) {
        line(s == null ? "none" : "\"" + s + "\"");
        if (s == null) {
            return mix(-1);
        }
        mix(s.length());
        for (int i = 0; i < s.length(); i++) {
            mix(s.charAt(i));
        }
        return this;
    }

    public Digest add(byte[] bytes) {
        line(bytes == null ? "none" : lines == null ? "" : java.util.HexFormat.of().formatHex(bytes));
        if (bytes == null) {
            return mix(-1);
        }
        mix(bytes.length);
        for (byte x : bytes) {
            mix(x);
        }
        return this;
    }

    /** A value of the program's, or anything the {@link Names} know. */
    public Digest value(Object v) {
        if (v == null) {
            return said("null", 1);
        } else if (v instanceof Integer i) {
            return said(i, 2, i);
        } else if (v instanceof Long l) {
            return said(l + "L", 3, l);
        } else if (v instanceof Float f) {
            return said(f + "f", 4, Float.floatToRawIntBits(f));
        } else if (v instanceof Double x) {
            return said(x + "d", 5, Double.doubleToRawLongBits(x));
        } else if (v instanceof CharSequence s) {
            line("\"" + s + "\"");
            return quietly(() -> mix(6).add(s));
        } else if (v instanceof Boolean x) {
            line(x);
            return quietly(() -> mix(7).add(x));
        } else if (v instanceof Late l) {
            line(lines == null ? "" : "not yet known: " + l);
            return quietly(() -> {
                mix(8);
                l.state(this);
            });
        }
        names.name(v, this);
        return this;
    }

    private Digest quietly(Runnable feed) {
        boolean was = quiet;
        quiet = true;
        feed.run();
        quiet = was;
        return this;
    }

    /** A digest of its own with the same names, to be added by {@link #addUnordered}; its lines are of this place. */
    public Digest apart() {
        Digest part = new Digest(names);
        if (lines != null) {
            part.lines = new java.util.ArrayList<>();
            part.path = path;
        }
        return part;
    }

    public Digest addUnordered(Digest part) {
        if (lines != null && part.lines != null) {
            lines.addAll(part.lines);
        }
        Key k = part.key();
        sumA += k.a;
        sumB += k.b;
        return this;
    }

    public Key key() {
        Digest end = new Digest(names);
        end.a = a;
        end.b = b;
        end.add(sumA).add(sumB).add(sumA ^ sumB);
        return new Key(end.a, end.b);
    }
}
