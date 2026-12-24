package examples.spin.lib;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * A one-slot mailbox, as a library writes one: {@link #take} spins until the slot is filled, with no spin hint, and
 * keeps a count of its empty looks for its statistics ({@link #misses}), which nothing reads while it waits.
 */
public final class Ring<E> {
    private final AtomicReferenceArray<E> slots = new AtomicReferenceArray<>(1);
    private long misses;

    public void offer(E e) {
        slots.set(0, e);
    }

    public E take() {
        E e;
        while ((e = slots.get(0)) == null) {
            misses++;
        }
        return e;
    }

    public long misses() {
        return misses;
    }
}
