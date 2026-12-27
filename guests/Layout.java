import jdk.internal.misc.Unsafe;

/** Where fields and elements are: what a program measures that wants to know a cache line from the next. */
public class Layout {
    static class A {
        byte a;
    }

    static class B extends A {
        long b;
        short c;
    }

    static class C extends B {
        Object o;
        int i;
        boolean z;
        char ch;
    }

    static class D extends C {
        double d;
        byte q, r;
        float f;
        // Said outside the JDK, it is not heeded.
        @jdk.internal.vm.annotation.Contended
        long alone;
    }

    static void of(Class<?> c, String... fields) {
        StringBuilder out = new StringBuilder(c.getName());
        for (String f : fields) {
            out.append(' ').append(f).append('=').append(Unsafe.getUnsafe().objectFieldOffset(c, f));
        }
        System.out.println(out);
    }

    public static void main(String[] args) throws Exception {
        of(A.class, "a");
        of(B.class, "b", "c");
        of(C.class, "o", "i", "z", "ch");
        of(D.class, "d", "q", "r", "f", "alone");
        of(String.class, "value", "coder", "hash", "hashIsZero");
        // HotSpot puts fields of its own into these.
        of(Class.class, "classRedefinedCount", "cachedConstructor", "classValueMap");
        of(ClassLoader.class, "parent", "defaultAssertionStatus");
        of(Thread.class, "eetop", "tid", "name", "interrupted", "threadLocalRandomSeed", "threadLocalRandomProbe");
        of(Class.forName("java.util.TimerThread"), "newTasksMayBeScheduled", "queue");
        // And these are kept away from others, each or in a group, or the whole of it.
        of(Class.forName("java.util.concurrent.atomic.Striped64$Cell"), "value");
        of(java.util.concurrent.ForkJoinPool.class, "runState", "container", "ctl", "parallelism");
        of(Class.forName("java.util.concurrent.SubmissionPublisher$BufferedSubscription"),
            "timeout", "head", "nextRetry", "demand", "waiting");
        of(java.util.concurrent.ConcurrentHashMap.class, "table", "baseCount", "sizeCtl", "keySet");
        of(Class.forName("java.lang.VirtualThread"), "state", "parkPermit", "carrierThread");
        Class<?>[] arrays = {boolean[].class, byte[].class, char[].class, short[].class, int[].class, float[].class,
            long[].class, double[].class, Object[].class, int[][].class};
        // It answers an int in one JDK and a long in another.
        var base = Unsafe.class.getMethod("arrayBaseOffset", Class.class);
        for (Class<?> c : arrays) {
            Unsafe u = Unsafe.getUnsafe();
            System.out.println(c.getName() + " from " + base.invoke(u, c) + " by " + u.arrayIndexScale(c));
        }
    }
}
