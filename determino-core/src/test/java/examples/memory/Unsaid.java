package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicReference;

/** Small programs in each of which a step once did more to memory than it said, or something else. */
public class Unsaid {
    static void go(Runnable... parts) {
        Thread[] threads = new Thread[parts.length];
        for (int i = 0; i < parts.length; i++) {
            threads[i] = new Thread(parts[i]);
        }
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    static class Shared {
        int x, y, sink, a = -1, b = -1, c = -1;
        volatile int v, w;
        volatile Final leakedFinal;
        volatile Plain leakedPlain;
        Named named;
    }

    static class Final {
        final int i;

        Final(Shared s) {
            s.leakedFinal = this;
            s.x = 1;
            i = 1;
        }
    }

    static class Plain {
        int i;

        Plain(Shared s) {
            s.leakedPlain = this;
            s.x = 1;
            i = 1;
        }
    }

    /** A final field read through a reference that its constructor let out, then what the constructor wrote before it. */
    public static String leakedFinal() {
        Shared s = new Shared();
        go(() -> new Final(s), () -> {
            Final f = s.leakedFinal;
            if (f != null) {
                int i = f.i;
                int x = s.x;
                s.a = i;
                s.b = x;
            }
        });
        return s.a + " " + s.b;
    }

    /** The same with a field that isn't final. */
    public static String leakedPlain() {
        Shared s = new Shared();
        go(() -> new Plain(s), () -> {
            Plain f = s.leakedPlain;
            if (f != null) {
                int i = f.i;
                int x = s.x;
                s.a = i;
                s.b = x;
            }
        });
        return s.a + " " + s.b;
    }

    /** Message passing over three threads, in order only by the full barriers that two unrelated volatile loads take. */
    public static String barriersOfLoads() {
        Shared s = new Shared();
        go(
                () -> {
                    s.x = 1;
                    int unused = s.v;
                },
                () -> {
                    int a = s.x;
                    s.y = 1;
                    s.a = a;
                },
                () -> {
                    int c = s.y;
                    int unused = s.w;
                    int b = s.x;
                    s.b = b;
                    s.c = c;
                });
        return s.a + " " + s.c + " " + s.b;
    }

    /** Two references to equal boxes, one put over the other. */
    @SuppressWarnings("removal")
    public static String equalBoxes() {
        AtomicReference<Integer> r = new AtomicReference<>();
        go(() -> r.setPlain(new Integer(1000)), () -> r.setPlain(new Integer(1000)));
        return "" + r.compareAndSet(r.get(), null);
    }

    static class Named {
        final int i;

        Named(int i) {
            this.i = i;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Named; // Any two are.
        }

        @Override
        public int hashCode() {
            return 0;
        }

        @Override
        public String toString() {
            throw new UnsupportedOperationException("nobody asked for its name");
        }
    }

    /** Reads in a loop, which a compiler may take out of it, of a reference to objects equal to each other. */
    public static String hoistedReference() {
        Shared s = new Shared();
        Named second = new Named(2);
        s.named = new Named(1);
        go(
                () -> {
                    for (int k = 0; k < 2; k++) {
                        int x = s.x;
                        s.a = x * 10 + s.named.i;
                    }
                },
                () -> {
                    s.named = second;
                    s.x = 1;
                });
        return "" + s.a;
    }

    static final VarHandle X, ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(Updated.class, "x", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static class Updated {
        int x, one = Integer.getInteger("nothing", 1); // Not a constant to the compiler.
        final int[] elements = new int[1];
        int y, a, b;
    }

    /** A read-modify-write, then a store; the reader's two loads are in the other order. */
    public static String fieldSwapped() {
        Updated s = new Updated();
        int one = s.one;
        go(
                () -> {
                    X.getAndSet(s, 1);
                    s.y = one;
                },
                () -> {
                    int y = s.y;
                    int x = s.x;
                    s.a = y;
                    s.b = x;
                });
        return s.a + " " + s.b;
    }

    public static String elementSwapped() {
        Updated s = new Updated();
        int one = s.one;
        int[] elements = s.elements;
        go(
                () -> {
                    ELEMENT.compareAndSet(elements, 0, 0, 1);
                    s.y = one;
                },
                () -> {
                    int y = s.y;
                    int x = elements[0];
                    s.a = y;
                    s.b = x;
                });
        return s.a + " " + s.b;
    }

    public static String unsafeSwapped() throws ReflectiveOperationException {
        java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
        long offset = unsafe.objectFieldOffset(Updated.class.getDeclaredField("x"));
        Updated s = new Updated();
        int one = s.one;
        go(
                () -> {
                    unsafe.compareAndSwapInt(s, offset, 0, 1);
                    s.y = one;
                },
                () -> {
                    int y = s.y;
                    int x = s.x;
                    s.a = y;
                    s.b = x;
                });
        return s.a + " " + s.b;
    }
}
