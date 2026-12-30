import java.util.concurrent.CountDownLatch;

/**
 * Two threads that each initialize a class and then need the other's: neither goes on. With the argument `monitor` one
 * has a monitor instead that the other's initializer wants.
 */
public class Initializers {
    static final CountDownLatch leftBegun = new CountDownLatch(1), rightBegun = new CountDownLatch(1);
    static final Object monitor = new Object();

    static void meet(CountDownLatch own, CountDownLatch other) {
        own.countDown();
        try {
            other.await();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static class Left {
        static int value;

        static {
            meet(leftBegun, rightBegun);
            value = Right.value + 1;
        }
    }

    static class Right {
        static int value;

        static {
            meet(rightBegun, leftBegun);
            value = Left.value + 1;
        }
    }

    static class Wants {
        static int value;

        static {
            meet(leftBegun, rightBegun);
            synchronized (monitor) {
                value = 1;
            }
        }
    }

    public static void main(String[] args) {
        boolean withMonitor = args.length > 0;
        new Thread(() -> System.out.println(withMonitor ? Wants.value : Left.value), "left").start();
        new Thread(() -> {
            if (withMonitor) {
                synchronized (monitor) {
                    meet(rightBegun, leftBegun);
                    System.out.println(Wants.value);
                }
            } else {
                System.out.println(Right.value);
            }
        }, "right").start();
    }
}
