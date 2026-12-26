import java.util.concurrent.StructuredTaskScope;

/** Scoped values, which the JVM finds on the stack, and structured concurrency: both are previews in Java 21. */
public class Scoped {
    static final ScopedValue<String> NAME = ScopedValue.newInstance();
    static final ScopedValue<Integer> COUNT = ScopedValue.newInstance();

    static String both() {
        return NAME.orElse("none") + " " + (COUNT.isBound() ? COUNT.get() : -1);
    }

    static void say() {
        System.out.println(both());
    }

    public static void main(String[] args) throws Exception {
        say();
        ScopedValue.where(NAME, "one").run(() -> {
            say();
            ScopedValue.where(NAME, "two").where(COUNT, 5).run(Scoped::say);
            say();
        });
        System.out.println(ScopedValue.where(COUNT, 7).call(Scoped::both));
        Thread.ofVirtual().start(() -> {
            say();
            ScopedValue.where(NAME, "virtual").run(() -> {
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                say();
            });
        }).join();
        String forked = ScopedValue.where(NAME, "outer").call(() -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                var x = scope.fork(Scoped::both);
                var y = scope.fork(() -> ScopedValue.where(COUNT, 3).call(Scoped::both));
                scope.join().throwIfFailed();
                return x.get() + ", " + y.get();
            }
        });
        System.out.println(forked);
        try {
            ScopedValue.where(NAME, "gone").run(() -> {
                throw new IllegalStateException("thrown");
            });
        } catch (IllegalStateException e) {
            System.out.println(e.getMessage() + " " + both());
        }
    }
}
