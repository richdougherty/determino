package examples.release;

import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import sun.misc.Unsafe;

/**
 * Where a program handles an {@code OutOfMemoryError} or a {@code StackOverflowError}. Thrown by the host JVM, the
 * depth it ran out at or the allocation it refused is the host's doing, which no schedule could bring back: the run
 * ends {@code UNSUPPORTED} there. Made in the run (the program's own {@code new}, an injected fault, the run's
 * collector), it is the program's to handle, as on a JVM.
 */
public final class HostErrors {
    private HostErrors() {}

    /** Recursion until the host's stack gives: the program could act on the depth, which no schedule records. */
    public static final class HostRecursion {
        static int depth;

        static int down() {
            depth++;
            return down();
        }

        public static void main(String[] args) {
            try {
                down();
            } catch (StackOverflowError e) {
                System.out.println("overflowed at " + depth);
            }
        }
    }

    /** Recursion that uses a map and an Unsafe at each level, so that the stack gives inside of them. */
    public static final class RecursionThroughUnsafe {
        private static final Unsafe UNSAFE = unsafe();
        private static final long VALUE = offset();

        private volatile int value;
        private final ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();

        private static Unsafe unsafe() {
            try {
                Field f = Unsafe.class.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                return (Unsafe) f.get(null);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private static long offset() {
            try {
                return UNSAFE.objectFieldOffset(RecursionThroughUnsafe.class.getDeclaredField("value"));
            } catch (NoSuchFieldException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private void down(int n) {
            UNSAFE.getAndAddInt(this, VALUE, 1);
            map.get(n);
            down(n + 1);
        }

        public static void main(String[] args) {
            for (int i = 0; i < 5; i++) {
                try {
                    new RecursionThroughUnsafe().down(0);
                } catch (Throwable e) {
                    System.out.println(e.getClass().getName());
                }
            }
        }
    }

    /** Recursion that makes a reader, whose lock is the run's, at each level: determino walks the stack to make it. */
    public static final class RecursionThroughReaders {
        private static int down(int n) {
            return new java.io.StringReader("x").hashCode() + down(n + 1);
        }

        public static void main(String[] args) {
            try {
                down(0);
            } catch (Throwable e) {
                System.out.println(e.getClass().getName());
            }
        }
    }

    /** One allocation no heap holds, and one the JVM refuses by size: each the host's answer. */
    public static final class HostAllocation {
        public static void main(String[] args) throws Exception {
            try {
                long[] huge = new long[Long.parseLong(args[0]) == 0 ? Integer.MAX_VALUE - 8 : 1]; // 16 GiB: past the heap
                System.out.println("huge allocated " + huge.length);
            } catch (OutOfMemoryError e) {
                System.out.println("huge: " + e.getMessage());
            }
            try {
                int[] ints = new int[Integer.MAX_VALUE];
                System.out.println("int max allocated " + ints.length);
            } catch (OutOfMemoryError e) {
                System.out.println("int max: " + e.getMessage());
            }
        }
    }

    /** An allocation that succeeds is nobody's business: the run goes on. */
    public static final class BigEnoughAllocation {
        public static void main(String[] args) {
            byte[] big = new byte[Integer.parseInt(args[0])];
            big[0] = 7;
            System.out.println("allocated " + big.length + " and " + big[0]);
        }
    }

    /** The program's own errors, thrown and caught: its business, whatever their kind. */
    public static final class OwnErrors {
        static final class Mine extends OutOfMemoryError {
            Mine() {
                super("a subclass");
            }
        }

        public static void main(String[] args) {
            for (Error e : new Error[] {new OutOfMemoryError("mine"), new StackOverflowError("mine too"), new Mine()}) {
                try {
                    throw e;
                } catch (OutOfMemoryError | StackOverflowError caught) {
                    System.out.println("caught: " + caught.getMessage());
                }
            }
            try {
                throw new IllegalStateException(new OutOfMemoryError("as a cause"));
            } catch (IllegalStateException x) {
                System.out.println("cause: " + x.getCause().getMessage());
            }
        }
    }

    /** A handler that catches anything, around code the run makes fail: an injected error is the program's. */
    public static final class Injected {
        public static void main(String[] args) {
            try {
                work();
                byte[] small = new byte[10];
                System.out.println("nothing failed " + small.length);
            } catch (Throwable t) {
                System.out.println("caught " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }

        static void work() {
            System.out.println("in work");
        }
    }

    /** Under the run's own collector and a small heap: the OutOfMemoryError is the run's, for the program. */
    public static final class HeapFull {
        public static void main(String[] args) {
            try {
                byte[] big = new byte[1 << 20];
                System.out.println("allocated " + big.length);
            } catch (OutOfMemoryError e) {
                System.out.println("caught: " + e.getMessage());
            }
        }
    }

    /** A finally block is a handler of Throwable: the host's error is seen there too. */
    public static final class FinallyOnly {
        public static void main(String[] args) {
            try {
                for (;;) {
                    HostRecursion.down();
                }
            } finally {
                System.out.println("finally");
            }
        }
    }

    /** A handler for other things doesn't see it: the error escapes as it would, and the thread dies of it. */
    public static final class OtherHandlerOnly {
        public static void main(String[] args) {
            try {
                HostRecursion.down();
            } catch (RuntimeException e) {
                System.out.println("caught " + e);
            }
        }
    }

    /** The host's stack overflow, caught in a thread other than main: the program's to handle there too. */
    public static final class InAThread {
        public static void main(String[] args) throws Exception {
            Thread t = new Thread(() -> {
                try {
                    HostRecursion.down();
                } catch (StackOverflowError e) {
                    System.out.println("thread caught");
                }
            }, "deep");
            t.start();
            t.join();
            System.out.println("joined");
        }
    }
}
