package examples.dcl;

/**
 * Lazy initialisation, the usual ways, right and wrong. Two threads each call {@code get()} and
 * read the value; the right answer is always "42 42".
 *
 * <ul>
 *   <li>BROKEN: classic double-checked locking without volatile. A reader can see the reference
 *       before the constructor's write: "0".
 *   <li>VOLATILE: the fix (Java 5+).
 *   <li>VOLATILE_LOCAL: the fix, reading the volatile once into a local (Effective Java, item 83).
 *   <li>SYNCHRONIZED: just lock every time.
 *   <li>HOLDER: the initialisation-on-demand holder idiom: class initialisation does the locking.
 *   <li>FINAL_FIELD: no volatile, but the helper's state is final, so the JMM's final field
 *       semantics make the racy publication safe.
 *   <li>PUBLISH_EARLY: volatile, but the reference is published before the object is set up:
 *       broken by interleaving alone, no weak memory needed.
 *   <li>DOUBLE_READ: no volatile and a final field (so no half-built helper), but get() reads the
 *       field twice: the JMM lets the second plain read see an older value (null) than the
 *       first. Only found when plain reads needn't be coherent.
 * </ul>
 */
public final class LazyInit {
    public enum Variant { BROKEN, VOLATILE, VOLATILE_LOCAL, SYNCHRONIZED, HOLDER, FINAL_FIELD, PUBLISH_EARLY, DOUBLE_READ }

    static final class Helper {
        int value;

        Helper() {
            value = 42;
        }

        Helper(boolean uninitialised) {}
    }

    static final class FinalHelper {
        final int value;

        FinalHelper() {
            value = 42;
        }
    }

    private static final Object lock = new Object();
    private static Helper plain;
    private static volatile Helper vol;
    private static FinalHelper finalPlain;

    private static final class Holder {
        static final Helper INSTANCE = new Helper();
    }

    static int get(Variant variant) {
        return switch (variant) {
            case BROKEN -> {
                if (plain == null) {
                    synchronized (lock) {
                        if (plain == null) {
                            plain = new Helper();
                        }
                    }
                }
                yield plain.value;
            }
            case VOLATILE -> {
                if (vol == null) {
                    synchronized (lock) {
                        if (vol == null) {
                            vol = new Helper();
                        }
                    }
                }
                yield vol.value;
            }
            case VOLATILE_LOCAL -> {
                Helper h = vol;
                if (h == null) {
                    synchronized (lock) {
                        h = vol;
                        if (h == null) {
                            vol = h = new Helper();
                        }
                    }
                }
                yield h.value;
            }
            case SYNCHRONIZED -> {
                synchronized (lock) {
                    if (plain == null) {
                        plain = new Helper();
                    }
                    yield plain.value;
                }
            }
            case HOLDER -> Holder.INSTANCE.value;
            case FINAL_FIELD -> {
                FinalHelper h = finalPlain;
                if (h == null) {
                    synchronized (lock) {
                        h = finalPlain;
                        if (h == null) {
                            finalPlain = h = new FinalHelper();
                        }
                    }
                }
                yield h.value;
            }
            case PUBLISH_EARLY -> {
                Helper h = vol;
                if (h == null) {
                    synchronized (lock) {
                        h = vol;
                        if (h == null) {
                            vol = h = new Helper(true); // Published...
                            h.value = 42;                // ...then set up.
                        }
                    }
                }
                yield h.value;
            }
            case DOUBLE_READ -> {
                if (finalPlain == null) {
                    synchronized (lock) {
                        if (finalPlain == null) {
                            finalPlain = new FinalHelper();
                        }
                    }
                }
                yield finalPlain.value; // A second read of the field: may see null.
            }
        };
    }

    /** Two threads race to get(); returns what each saw. */
    public static String race(String variant) throws InterruptedException {
        Variant v = Variant.valueOf(variant);
        String[] seen = new String[2];
        Thread a = new Thread(() -> seen[0] = read(v), "a");
        Thread b = new Thread(() -> seen[1] = read(v), "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0] + " " + seen[1];
    }

    private static String read(Variant v) {
        try {
            return String.valueOf(get(v));
        } catch (NullPointerException e) {
            return "NPE";
        }
    }
}
