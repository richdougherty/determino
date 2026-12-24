package examples.dcl;

/**
 * The JMM's final-field semantics (JLS 17.5): a constructor's writes to final fields freeze at its
 * end, and any later write of the reference — a plain store, no volatile, no lock — publishes
 * them. Two threads race to read; what each saw is returned.
 *
 * <ul>
 *   <li>RELY_FINAL: a helper with a final field, published through a plain static with no
 *       synchronisation on the read side. Relying on the final field is correct: the answer is
 *       always "42 42", even under the strictest settings. (The same shape as LazyInit's
 *       FINAL_FIELD, kept as the regression test for it.)
 *   <li>RELY_PLAIN_SIBLING: the same helper has a plain sibling field, set in the same
 *       constructor. The final-field guarantee does not extend to it: a racing reader may see 0.
 *       Final and plain, side by side.
 *   <li>RELY_DEEP: the referent of a final field is itself fully built (JLS 17.5.1: "versions of
 *       any object referenced by those final fields at least as up-to-date as at the freeze"), so
 *       reading through two hops is safe too — even the inner plain field.
 *   <li>ESCAPE: the constructor publishes {@code this} before writing the final field. The
 *       reference the reader holds predates the freeze, so the guarantee is void: the final field
 *       may be read at its default, 0 — even after the constructor has finished, which no
 *       real-never-stale treatment can show.
 *   <li>RELY_DEEP_CHAIN: the guarantee reaches everything reachable from the final field, plain
 *       hop after plain hop ({@code outer.mid.inner.g}).
 *   <li>RELY_SUPER: a subclass constructor publishes {@code this} after {@code super()} returned
 *       and before its own final is written. The superclass's final froze at the end of its own
 *       constructor, before the publication, so it is guaranteed (HotSpot's barrier is there too).
 *   <li>ESCAPE_EARLY: the reader picks up the escaped reference while the constructor is still
 *       running, and waits (on a plain flag) for it to finish before reading the final field. No
 *       happens-before, and the reference predates the freeze: 0 is allowed.
 * </ul>
 */
public final class FinalFields {
    public enum Variant { RELY_FINAL, RELY_PLAIN_SIBLING, RELY_DEEP, ESCAPE, RELY_DEEP_CHAIN, RELY_SUPER, ESCAPE_EARLY }

    static final class Both {
        final int f;
        int g;

        Both() {
            f = 42;
            g = 42;
        }
    }

    static final class Outer {
        final Inner inner;

        Outer() {
            inner = new Inner();
        }
    }

    static final class Inner {
        int g;

        Inner() {
            g = 42;
        }
    }

    static final class Escaping {
        static Escaping escaped;

        final int f;

        Escaping() {
            escaped = this; // this escapes before the final field is written
            f = 42;
        }
    }

    static final class Chain {
        final Mid mid;

        Chain() {
            mid = new Mid();
        }
    }

    static final class Mid {
        Inner inner;

        Mid() {
            inner = new Inner();
        }
    }

    static class Base {
        final int a;

        Base() {
            a = 42;
        }
    }

    static final class Sub extends Base {
        static Sub published;

        final int b;

        Sub() {
            super();
            published = this; // After Base's freeze, before Sub's.
            b = 42;
        }
    }

    static final class Early {
        static Early escaped;
        static boolean picked;
        static boolean done;

        final int f;

        Early() {
            escaped = this;
            for (int i = 0; i < 100 && !picked; i++) {
                Thread.onSpinWait(); // Let a reader pick the reference up while this still runs.
            }
            f = 42;
        }
    }

    private static final Object lock = new Object();
    private static Chain chain;
    private static Both both;
    private static Outer outer;

    private static String read(Variant v) {
        return switch (v) {
            case RELY_FINAL, RELY_PLAIN_SIBLING -> {
                Both b = both;
                if (b == null) {
                    synchronized (lock) {
                        b = both;
                        if (b == null) {
                            both = b = new Both();
                        }
                    }
                }
                yield String.valueOf(v == Variant.RELY_FINAL ? b.f : b.g);
            }
            case RELY_DEEP -> {
                Outer o = outer;
                if (o == null) {
                    synchronized (lock) {
                        o = outer;
                        if (o == null) {
                            outer = o = new Outer();
                        }
                    }
                }
                yield String.valueOf(o.inner.g);
            }
            case RELY_DEEP_CHAIN -> {
                Chain c = chain;
                if (c == null) {
                    synchronized (lock) {
                        c = chain;
                        if (c == null) {
                            chain = c = new Chain();
                        }
                    }
                }
                yield String.valueOf(c.mid.inner.g);
            }
            case RELY_SUPER -> {
                Sub sub = null;
                for (int i = 0; i < 100 && (sub = Sub.published) == null; i++) {
                    Thread.onSpinWait();
                }
                yield sub == null ? "null" : String.valueOf(sub.a);
            }
            case ESCAPE_EARLY -> {
                Early e = null;
                for (int i = 0; i < 100 && (e = Early.escaped) == null; i++) {
                    Thread.onSpinWait();
                }
                if (e == null) {
                    yield "null";
                }
                Early.picked = true;
                for (int i = 0; i < 100 && !Early.done; i++) {
                    Thread.onSpinWait(); // A plain flag: no happens-before when it is seen.
                }
                yield String.valueOf(e.f);
            }
            case ESCAPE -> {
                Escaping e = null;
                for (int i = 0; i < 100 && (e = Escaping.escaped) == null; i++) {
                    Thread.onSpinWait(); // Wait for the constructor to leak this.
                }
                yield e == null ? "null" : String.valueOf(e.f);
            }
        };
    }

    /** Two threads race to read; returns what each saw. */
    public static String race(String variant) throws InterruptedException {
        Variant v = Variant.valueOf(variant);
        String[] seen = new String[2];
        Thread writer = switch (v) {
            case ESCAPE -> new Thread(() -> new Escaping(), "writer");
            case RELY_SUPER -> new Thread(() -> new Sub(), "writer");
            case ESCAPE_EARLY -> new Thread(() -> {
                new Early();
                Early.done = true;
            }, "writer");
            default -> null;
        };
        Thread a = new Thread(() -> seen[0] = read(v), "a");
        Thread b = new Thread(() -> seen[1] = read(v), "b");
        if (writer != null) {
            writer.start();
        }
        a.start();
        b.start();
        if (writer != null) {
            writer.join();
        }
        a.join();
        b.join();
        return seen[0] + " " + seen[1];
    }
}
