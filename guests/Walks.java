import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/** What StackWalker and the traces of other threads tell. */
public class Walks {
    static int deep(int n) {
        return n == 0 ? StackWalker.getInstance().walk(s -> (int) s.count()) : deep(n - 1) + 0;
    }

    static List<String> frames(int n) {
        if (n > 0) {
            return frames(n - 1);
        }
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(s -> s
            .map(f -> f.getDeclaringClass() + "." + f.getMethodName() + f.getDescriptor() + f.getMethodType() + " "
                + f.getByteCodeIndex() + " " + f.getLineNumber() + " " + f.getFileName() + " " + f.isNativeMethod())
            .toList());
    }

    static Class<?> caller() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass();
    }

    public static void reflected() {
        StackWalker.getInstance().forEach(System.out::println);
        System.out.println(caller());
        StackWalker.getInstance(Set.of(StackWalker.Option.SHOW_REFLECT_FRAMES)).forEach(System.out::println);
        new Throwable("by reflection").printStackTrace(System.out);
    }

    public static void main(String[] args) throws Exception {
        for (int n : new int[] {0, 3, 4, 5, 20, 100}) {
            System.out.println(n + " " + deep(n));
        }
        frames(8).forEach(System.out::println);
        System.out.println(caller());
        List<Object> first = StackWalker.getInstance().walk(s -> s.limit(1).map(f -> (Object) f).toList());
        System.out.println(first);
        List<String> hidden = StackWalker.getInstance(StackWalker.Option.SHOW_HIDDEN_FRAMES)
            .walk(s -> s.map(f -> f.getMethodName()).toList());
        System.out.println(hidden);
        try {
            StackWalker.getInstance().getCallerClass();
        } catch (UnsupportedOperationException e) {
            System.out.println(e.getMessage());
        }
        Walks.class.getMethod("reflected").invoke(null);

        CountDownLatch latch = new CountDownLatch(1);
        Thread waits = new Thread(() -> {
            try {
                latch.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }, "waits");
        System.out.println(Arrays.toString(waits.getStackTrace()));
        waits.start();
        while (waits.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        for (StackTraceElement e : waits.getStackTrace()) {
            System.out.println(e);
        }
        var all = Thread.getAllStackTraces();
        System.out.println(all.get(waits)[0].getMethodName() + " " + all.get(Thread.currentThread())[0].getMethodName());
        latch.countDown();
        waits.join();
        System.out.println(waits.getStackTrace().length + " " + Thread.getAllStackTraces().containsKey(waits));
    }
}
