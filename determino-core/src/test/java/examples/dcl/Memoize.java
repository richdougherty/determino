/*
 * Derived from Guava's com.google.common.base.Suppliers (https://github.com/google/guava),
 * Copyright (C) 2007 The Guava Authors, licensed under the Apache License 2.0. Modified.
 */
package examples.dcl;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Guava's {@code Suppliers.memoize} ({@code com.google.common.base.Suppliers}), ported faithfully
 * minus serialisation: double-checked locking whose fast-path flag is a {@code volatile boolean}
 * and whose cached value is a plain field — "a 2-field variant of Double Checked Locking", where
 * the value's visibility piggy-backs on the volatile. The delegate counts its calls and returns
 * the count, so the contract ("the delegate's get() is invoked at most once") is checkable: two
 * threads race on the first get(), and the answer is always "{@code 1 1 calls=1}".
 *
 * <ul>
 *   <li>FAITHFUL: Guava master's shape (since 2025 the lock is a private object; from 2007 to
 *       then it was {@code synchronized (this)}, same semantics). The delegate runs once, every
 *       reader sees its value: the volatile flag's release covers the plain value store.
 *   <li>RACY: the lazy single-check idiom — no lock. Both threads can see the flag unset and run
 *       the delegate, so it's called twice and the threads can hold different values. Fine for
 *       benignly-repeatable values ({@code String.hashCode}); a memoizing supplier's contract
 *       says otherwise.
 *   <li>FLAG_FIRST: the value store is swapped after the flag store. A fast-path reader acquires
 *       the flag's release, which doesn't cover the later value write, and reads the value's
 *       default: null. That is exactly why Guava's comment insists the value doesn't need to be
 *       volatile. Fails even on x86: the volatile store's drain publishes the flag while the
 *       value store is still in flight.
 *   <li>CACHE_ON_EXCEPTION: the flag is set even when the delegate throws, breaking the other
 *       half of the contract — "when the underlying delegate throws, this supplier keeps
 *       delegating until it returns valid data". The first caller sees the throw; the second is
 *       served the cached null forever. The delegate throws once, then works, like a flaky
 *       resource: correct is "{@code threw 2 calls=2}".
 * </ul>
 */
public final class Memoize {
    public enum Variant { FAITHFUL, RACY, FLAG_FIRST, CACHE_ON_EXCEPTION }

    interface Supplier<T> {
        T get();
    }

    @SuppressWarnings("unchecked")
    static <T> Supplier<T> memoize(Supplier<T> delegate) {
        // Guava returns a memoizing supplier as-is, so double memoization is harmless.
        return delegate instanceof MemoizingSupplier<?> ? (Supplier<T>) delegate : new MemoizingSupplier<>(delegate);
    }

    /** Counts its calls and returns the count; throws on its first call if asked to. */
    private static final class Counting implements Supplier<Integer> {
        final AtomicInteger calls = new AtomicInteger();
        final boolean throwsFirst;

        Counting(boolean throwsFirst) {
            this.throwsFirst = throwsFirst;
        }

        @Override
        public Integer get() {
            int n = calls.incrementAndGet();
            if (throwsFirst && n == 1) {
                throw new IllegalStateException("flaky");
            }
            return n;
        }
    }

    static final class MemoizingSupplier<T> implements Supplier<T> {
        private final Object lock = new Object();

        final Supplier<T> delegate;
        volatile boolean initialized;
        // "value" does not need to be volatile; visibility piggy-backs on the volatile read of
        // "initialized" (Guava's own comment, and the point of the exercise).
        T value;

        MemoizingSupplier(Supplier<T> delegate) {
            this.delegate = delegate;
        }

        @Override
        public T get() {
            // A 2-field variant of Double Checked Locking.
            if (!initialized) {
                synchronized (lock) {
                    if (!initialized) {
                        T t = delegate.get();
                        value = t;
                        initialized = true;
                        return t;
                    }
                }
            }
            // This is safe because we checked `initialized`.
            return value;
        }
    }

    /** The faithful get(), and the planted bugs in its shape. */
    @SuppressWarnings("unchecked")
    private static <T> T get(Supplier<T> s, Variant v) {
        if (v == Variant.FAITHFUL) {
            return s.get();
        }
        MemoizingSupplier<T> m = (MemoizingSupplier<T>) s;
        return switch (v) {
            case RACY -> {
                if (!m.initialized) { // Lazy single-check: no lock, no second chance.
                    T t = m.delegate.get();
                    m.value = t;
                    m.initialized = true;
                    yield t;
                }
                yield m.value;
            }
            case FLAG_FIRST -> {
                if (!m.initialized) {
                    synchronized (m.lock) {
                        if (!m.initialized) {
                            T t = m.delegate.get();
                            m.initialized = true; // Published first...
                            m.value = t;          // ...before the value it publishes.
                            yield t;
                        }
                    }
                }
                yield m.value;
            }
            case CACHE_ON_EXCEPTION -> {
                if (!m.initialized) {
                    synchronized (m.lock) {
                        if (!m.initialized) {
                            try {
                                T t = m.delegate.get();
                                m.value = t;
                                yield t;
                            } finally {
                                m.initialized = true; // Set even when the delegate threw.
                            }
                        }
                    }
                }
                yield m.value;
            }
            default -> m.get();
        };
    }

    /** Two threads race on the first get(); returns what each saw and how often the delegate ran. */
    public static String race(String variant) throws InterruptedException {
        Variant v = Variant.valueOf(variant);
        Counting delegate = new Counting(v == Variant.CACHE_ON_EXCEPTION);
        Supplier<Integer> s = memoize(delegate);
        String[] seen = new String[2];
        Thread a = new Thread(() -> seen[0] = read(s, v), "a");
        Thread b;
        if (v == Variant.CACHE_ON_EXCEPTION) {
            // The exception contract is sequential: one caller takes the throw, the next must
            // still get a fresh attempt.
            a.start();
            a.join();
            b = new Thread(() -> seen[1] = read(s, v), "b");
        } else {
            b = new Thread(() -> seen[1] = read(s, v), "b");
            a.start();
            b.start();
            a.join();
        }
        b.join();
        return seen[0] + " " + seen[1] + " calls=" + delegate.calls.get();
    }

    private static String read(Supplier<Integer> s, Variant v) {
        try {
            return String.valueOf(get(s, v));
        } catch (IllegalStateException e) {
            return "threw";
        }
    }
}
