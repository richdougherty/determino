package examples.threads;

/**
 * An InheritableThreadLocal whose childValue makes an object of the program's: the JDK calls it from inside
 * Thread's constructor (the JSR-166 TCK's ThreadLocalTest.testGenericITL).
 */
public class InheritedValue {
    static final class Box {
        final int value;

        Box(int value) {
            this.value = value;
        }
    }

    static final InheritableThreadLocal<Box> ITL = new InheritableThreadLocal<>() {
        @Override
        protected Box initialValue() {
            return new Box(0);
        }

        @Override
        protected Box childValue(Box parent) {
            return new Box(parent.value + 1);
        }
    };

    public static String generations(int depth) throws InterruptedException {
        int[] seen = new int[depth];
        Thread first = new Generation(seen);
        first.start();
        first.join();
        return java.util.Arrays.toString(seen);
    }

    static final class Generation extends Thread {
        final int[] seen;

        Generation(int[] seen) {
            this.seen = seen;
        }

        @Override
        public void run() {
            int me = ITL.get().value;
            Thread child = null;
            if (me < seen.length - 1) {
                child = new Generation(seen);
                child.start();
            }
            seen[me] = me;
            if (child != null) {
                try {
                    child.join();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        }
    }
}
