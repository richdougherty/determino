import java.util.concurrent.*;
import java.util.function.*;
public class Tasks {
    static final ScopedValue<String> USER = ScopedValue.newInstance();
    static int slow(int n) throws InterruptedException { Thread.sleep(n * 10); return n; }
    public static void main(String[] args) throws Exception {
        ScopedValue.where(USER, "ann").run(() -> {
            System.out.println(USER.get());
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                Supplier<Integer> a = scope.fork(() -> slow(3));
                Supplier<String> b = scope.fork(() -> USER.get() + "!");
                scope.join().throwIfFailed();
                System.out.println(a.get() + " " + b.get());
            } catch (Exception e) { System.out.println(e); }
        });
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<Integer>()) {
            scope.fork(() -> slow(1));
            scope.fork(() -> slow(500));
            System.out.println(scope.join().result());
        }
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            var bad = scope.fork(() -> { throw new IllegalStateException("no"); });
            var other = scope.fork(() -> slow(500));
            scope.join();
            System.out.println(bad.state() + " " + other.state() + " " + scope.exception().get());
            try { scope.throwIfFailed(); } catch (ExecutionException e) { System.out.println(e.getCause()); }
        }
        var left = new StructuredTaskScope<Integer>();
        left.fork(() -> 1);
        try { left.close(); } catch (IllegalStateException e) { System.out.println(e.getMessage()); }
        try { USER.get(); } catch (Exception e) { System.out.println(e); }
        ScopedValue.where(USER, "a").run(() -> ScopedValue.where(USER, "b").run(() -> System.out.println(USER.get())));
        Thread t = Thread.ofVirtual().start(() -> System.out.println(USER.isBound()));
        t.join();
    }
}
