package nz.rd.determino.internal.sandbox;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.internal.engine.Ctx;

/**
 * The run's names for memory outside the heap. The host's allocator puts a block elsewhere in each run, and a search
 * compares the steps of one run with another's: a place goes by the thread that first used it and how many that thread
 * had used, as an object does ({@link Names}), never by its address. A name is for eight bytes, aligned, as the
 * allocator aligns every block: so a place has the same number in its eight bytes wherever the block is.
 */
final class OffHeapNames {
    /** By address over 8: {@code @thread#n}. */
    private final TreeMap<Long, String> words = new TreeMap<>();
    /** The blocks allocated, by address; one given back stays until another is in its place. */
    private final Map<Long, Long> sizes = new HashMap<>();
    /** How many words each thread has named. */
    private final Map<String, Integer> named = new HashMap<>();

    /** The name of the eight bytes from {@code word * 8}. */
    String word(Ctx ctx, long word) {
        String name = words.get(word);
        if (name == null) {
            name = "@" + ctx.id() + "#" + named.merge(ctx.id(), 1, Integer::sum);
            words.put(word, name);
        }
        return name;
    }

    /** The name of the place at {@code address}: its eight bytes', and where in them. */
    String place(Ctx ctx, long address) {
        String word = word(ctx, address >> 3);
        long in = address & 7;
        return in == 0 ? word : word + "+" + in;
    }

    /** The size of the block at {@code address}, if the run allocated it; 0 for no block, -1 if it isn't known. */
    long size(long address) {
        return address == 0 ? 0 : sizes.getOrDefault(address, -1L);
    }

    /** A new block: what was there before, and its writes, has nothing to do with it. */
    void allocated(long address, long bytes) {
        sizes.put(address, bytes);
        words.subMap(address >> 3, true, address + Math.max(bytes, 1) - 1 >> 3, true).clear();
    }
}
