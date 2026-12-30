import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.locks.AbstractQueuedSynchronizer;

/** Where OpenJ9 has the fields of objects and the elements of arrays: each class of this one, some below classes that the JVM adds fields to. */
public class Places {
    static class Empty {}

    static class Short {
        byte a;
    }

    static class Mixed extends Short {
        Object o;
        double d;
        boolean z;
        long l;
        char c;
        Object p;
    }

    static class Below extends Mixed {
        Object o;
        int i;
    }

    static class Wide {
        long a;
        int b;
    }

    static class TwoWide extends Wide {
        long a;
        Object b;
    }

    static class OnlyObjects extends Empty {
        Object a, b, c;
    }

    static class MoreObjects extends OnlyObjects {
        Object a;
        volatile long b;
    }

    static class Finalized {
        int a;

        @Override
        protected void finalize() {
            a++;
        }
    }

    static class BelowFinalized extends Finalized {
        long b;
        int c;

        @Override
        protected void finalize() {
            super.finalize();
        }
    }

    static class NothingToFinalize {
        int a, b;

        @Override
        protected void finalize() {}
    }

    static class BelowNothing extends NothingToFinalize {
        int c;
    }

    static class OfThread extends Thread {
        int a;
        long b;
    }

    static class OfLoader extends ClassLoader {
        int a;
        long b;
    }

    static class OfReference extends java.lang.ref.WeakReference<Object> {
        int a;
        long b;

        OfReference() {
            super(null);
        }
    }

    static class OfSynchronizer extends AbstractQueuedSynchronizer {
        int a;
        long b;
    }

    static class OfTable extends java.util.Hashtable<Object, Object> {
        int a;
        long b;
    }

    enum OfEnum {
        ONE;

        int a;
        long b;
    }

    static sun.misc.Unsafe unsafe;

    static void tells(Class<?> c) {
        StringBuilder out = new StringBuilder(c.getName());
        for (Field f : c.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) {
                out.append(' ').append(f.getName()).append('=').append(unsafe.objectFieldOffset(f));
            }
        }
        System.out.println(out);
    }

    public static void main(String[] args) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        unsafe = (sun.misc.Unsafe) f.get(null);
        Class<?>[] all = {Empty.class, Short.class, Mixed.class, Below.class, Wide.class, TwoWide.class, OnlyObjects.class,
            MoreObjects.class, Finalized.class, BelowFinalized.class, NothingToFinalize.class, BelowNothing.class, OfThread.class,
            OfLoader.class, OfReference.class, OfSynchronizer.class, OfTable.class, OfEnum.class, String.class, StackTraceElement.class,
            java.util.HashMap.class, java.util.concurrent.ConcurrentHashMap.class, java.util.concurrent.ForkJoinPool.class,
            java.util.concurrent.locks.StampedLock.class, java.util.concurrent.Exchanger.class};
        for (Class<?> c : all) {
            tells(c);
        }
        for (String name : new String[] {"java.util.Hashtable$Entry", "java.util.concurrent.atomic.Striped64$Cell",
            "java.util.concurrent.atomic.Striped64", "java.util.concurrent.ConcurrentHashMap$CounterCell",
            "java.util.concurrent.ForkJoinPool$WorkQueue", "java.util.concurrent.SubmissionPublisher$BufferedSubscription"}) {
            tells(Class.forName(name));
        }
        for (Class<?> c : new Class<?>[] {boolean[].class, byte[].class, char[].class, short[].class, int[].class, float[].class,
            long[].class, double[].class, Object[].class, int[][].class}) {
            System.out.println(c.getName() + " from " + unsafe.arrayBaseOffset(c) + " by " + unsafe.arrayIndexScale(c));
        }
    }
}
