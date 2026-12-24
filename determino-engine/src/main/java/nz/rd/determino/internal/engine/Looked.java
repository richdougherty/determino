package nz.rd.determino.internal.engine;

import java.util.Arrays;

/**
 * What a thread's steps have looked at ({@link SpinDetector}): a few dozen targets at most, each once, in the order first
 * looked at. Each step asks whether its targets are here, for each loop it is in, so each target's hash is kept beside it
 * and only a target of the same hash is compared: most are strings much alike, which take long to tell apart.
 */
final class Looked {
    private Object[] targets = new Object[8];
    private int[] hashes = new int[8];
    private int size;
    /** What was looked at past what is kept ({@link #beyond}), as a number: that of two turns differs if they did. */
    private long rest;
    /** Its size at the last {@link #mark}, and {@link #rest}. */
    private int marked;

    private long markedRest;

    Looked() {}

    /** A copy of {@code other} as it is now. */
    Looked(Looked other) {
        set(other);
    }

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    Object get(int i) {
        return targets[i];
    }

    void clear() {
        Arrays.fill(targets, 0, size, null); // Not kept alive.
        size = 0;
        marked = 0;
        rest = 0;
        markedRest = 0;
    }

    /** Where {@link #back} goes back to. */
    void mark() {
        marked = size;
        markedRest = rest;
    }

    /** Takes out what was added since the last {@link #mark}. */
    void back() {
        Arrays.fill(targets, marked, size, null);
        size = marked;
        rest = markedRest;
    }

    /** From now on holds what {@code other} does, in its order. */
    void set(Looked other) {
        clear();
        if (targets.length < other.size) {
            targets = new Object[other.targets.length];
            hashes = new int[other.targets.length];
        }
        System.arraycopy(other.targets, 0, targets, 0, other.size);
        System.arraycopy(other.hashes, 0, hashes, 0, other.size);
        size = other.size;
        rest = other.rest;
    }

    /** Adds {@code target} if it isn't here. */
    void add(Object target) {
        int hash = target.hashCode();
        if (has(target, hash)) {
            return;
        }
        if (size == targets.length) {
            targets = Arrays.copyOf(targets, 2 * size);
            hashes = Arrays.copyOf(hashes, 2 * size);
        }
        targets[size] = target;
        hashes[size++] = hash;
    }

    /** Notes that {@code target} was looked at too, but doesn't keep it: only {@link #same} asks. */
    void beyond(Object target) {
        long h = (target.hashCode() + 1L) * 0x9E3779B97F4A7C15L;
        rest += h ^ h >>> 32; // A sum, as the order doesn't count.
    }

    /** Newest first: a step mostly touches again what the steps just before it did. */
    private boolean has(Object target, int hash) {
        for (int i = size - 1; i >= 0; i--) {
            if (hashes[i] == hash && (targets[i] == target || targets[i].equals(target))) {
                return true;
            }
        }
        return false;
    }

    /** Whether it holds the same targets as {@code other}, in any order. */
    boolean same(Looked other) {
        if (size != other.size || rest != other.rest) {
            return false;
        }
        for (int i = 0; i < other.size; i++) {
            if (!has(other.targets[i], other.hashes[i])) {
                return false;
            }
        }
        return true;
    }
}
