package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Vector;

/** Elements of a shared array read or written by a call into the JDK: each does what a plain load or store of the element would. */
public final class ArrayCalls {
    private ArrayCalls() {}

    private static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    private static final VarHandle OBJECTS = MethodHandles.arrayElementVarHandle(Object[].class);

    private interface Store {
        void to(int[] a, int i);
    }

    private static void run(Runnable a, Runnable b) throws InterruptedException {
        Thread t = new Thread(a), u = new Thread(b);
        t.start();
        u.start();
        t.join();
        u.join();
    }

    /** x = 1 and a fence, then y = 1 by the call; the other reads y, acquiring, and x: never 1 0. */
    private static String handedOver(Store store) throws InterruptedException {
        int[] a = new int[2], r = new int[2];
        run(
                () -> {
                    a[0] = 1;
                    VarHandle.releaseFence();
                    store.to(a, 1);
                },
                () -> {
                    r[0] = (int) INTS.getAcquire(a, 1);
                    r[1] = a[0];
                });
        return r[0] + " " + r[1];
    }

    public static String handedOverByAStore() throws InterruptedException {
        return handedOver((a, i) -> a[i] = 1);
    }

    public static String handedOverByFill() throws InterruptedException {
        return handedOver((a, i) -> Arrays.fill(a, i, i + 1, 1));
    }

    /** With no fence between them: 1 0 on a machine that may make the stores the other way round. */
    public static String filledWithNoFence() throws InterruptedException {
        int[] a = new int[2], r = new int[2];
        run(
                () -> {
                    a[0] = 1;
                    Arrays.fill(a, 1, 2, 1);
                },
                () -> {
                    r[0] = (int) INTS.getAcquire(a, 1);
                    r[1] = a[0];
                });
        return r[0] + " " + r[1];
    }

    /** With the fence, and a plain load of the element: 1 0 where the loads may be made the other way round. */
    public static String filledAndReadPlainly() throws InterruptedException {
        int[] a = new int[2], r = new int[2];
        run(
                () -> {
                    a[0] = 1;
                    VarHandle.releaseFence();
                    Arrays.fill(a, 1, 2, 1);
                },
                () -> {
                    r[0] = a[1];
                    r[1] = a[0];
                });
        return r[0] + " " + r[1];
    }

    /** One fills an element beside the other's: whether it then sees the other's store is as before the call, r[0] of 0 or 1. */
    public static String besideAnothersStore() throws InterruptedException {
        int[] a = new int[2], r = new int[3];
        run(
                () -> {
                    a[0] = 1;
                    INTS.setVolatile(r, 2, 1);
                },
                () -> {
                    Arrays.fill(a, 1, 2, 1);
                    r[0] = a[0];
                });
        return r[0] + " " + a[1];
    }

    /** Each fills one element; the second hands its own over after a fence, and the place of the first's call says nothing of it. */
    public static String filledByTwo() throws InterruptedException {
        int[] a = new int[3], r = new int[2];
        Thread first = new Thread(() -> Arrays.fill(a, 2, 3, 1));
        first.start();
        run(
                () -> {
                    a[0] = 1;
                    VarHandle.releaseFence();
                    Arrays.fill(a, 1, 2, 1);
                },
                () -> {
                    r[0] = (int) INTS.getAcquire(a, 1);
                    r[1] = a[0];
                });
        first.join();
        return r[0] + " " + r[1] + " " + a[2];
    }

    /** Longer than what a step names element by element. */
    public static String handedOverByALongFill() throws InterruptedException {
        int[] x = new int[1];
        int[] a = new int[100], r = new int[2];
        run(
                () -> {
                    x[0] = 1;
                    VarHandle.releaseFence();
                    Arrays.fill(a, 1);
                },
                () -> {
                    r[0] = (int) INTS.getAcquire(a, 99);
                    r[1] = x[0];
                });
        return r[0] + " " + r[1];
    }

    public static String handedOverByABuffer() throws InterruptedException {
        return handedOver((a, i) -> IntBuffer.wrap(a).put(i, 1));
    }

    public static String handedOverByASort() throws InterruptedException {
        int[] x = new int[1];
        int[] a = {1, 0}, r = new int[2];
        run(
                () -> {
                    x[0] = 1;
                    VarHandle.releaseFence();
                    Arrays.sort(a);
                },
                () -> {
                    r[0] = (int) INTS.getAcquire(a, 1);
                    r[1] = x[0];
                });
        return r[0] + " " + r[1];
    }

    public static String handedOverByToArray() throws InterruptedException {
        int[] x = new int[1], r = new int[2];
        Object[] a = new Object[1];
        List<Object> one = new Vector<>(List.of(1));
        run(
                () -> {
                    x[0] = 1;
                    VarHandle.releaseFence();
                    one.toArray(a);
                },
                () -> {
                    r[0] = OBJECTS.getAcquire(a, 0) == null ? 0 : 1;
                    r[1] = x[0];
                });
        return r[0] + " " + r[1];
    }

    /** x = 1, volatile; a full fence; y = 2 by the call, and y = 1, volatile; a release fence; x = 2, volatile: never 1 1 at the end. */
    public static String placedByFill() throws InterruptedException {
        int[] a = new int[2];
        run(
                () -> {
                    INTS.setVolatile(a, 0, 1);
                    VarHandle.fullFence();
                    Arrays.fill(a, 1, 2, 2);
                },
                () -> {
                    INTS.setVolatile(a, 1, 1);
                    VarHandle.releaseFence();
                    INTS.setVolatile(a, 0, 2);
                });
        return a[0] + " " + a[1];
    }

    private interface Load {
        int from(int[] a, int i);
    }

    /** Each stores to its element, by one call, and loads the other's, by another: 0 0 but under SEQUENTIAL. */
    private static String storeThenLoad(Store store, Load load) throws InterruptedException {
        int[] a = new int[2], r = new int[2];
        run(
                () -> {
                    store.to(a, 0);
                    r[0] = load.from(a, 1);
                },
                () -> {
                    store.to(a, 1);
                    r[1] = load.from(a, 0);
                });
        return r[0] + " " + r[1];
    }

    public static String loadedAsItIs() throws InterruptedException {
        return storeThenLoad((a, i) -> a[i] = 1, (a, i) -> a[i]);
    }

    /** An allocation in between is no fence. */
    public static String loadedAfterAnAllocation() throws InterruptedException {
        return storeThenLoad((a, i) -> a[i] = 1, (a, i) -> {
            int[] c = new int[1];
            return a[i] + c.length - 1;
        });
    }

    private static final class Used {
        static final int NOTHING = Integer.parseInt("0");

        static int same(int v) {
            return v + NOTHING;
        }
    }

    /** Nor is a call to a class that was initialised long ago. */
    public static String loadedAfterUsingAClass() throws InterruptedException {
        Used.same(0);
        return storeThenLoad((a, i) -> a[i] = 1, (a, i) -> {
            int nothing = Used.same(0);
            return a[i] + nothing;
        });
    }
}
