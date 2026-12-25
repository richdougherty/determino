package examples;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.ResourceBundle;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Exceptions that a class of the JDK makes by a constructor that only its own package may call. */
public final class PackagePrivateConstructors {
    private PackagePrivateConstructors() {}

    interface Body {
        Object run() throws Throwable;
    }

    static String of(Body b) {
        try {
            return String.valueOf(b.run());
        } catch (Throwable e) {
            return e + " / " + e.getCause();
        }
    }

    static CompletableFuture<Integer> cancelled() {
        CompletableFuture<Integer> f = new CompletableFuture<>();
        f.cancel(true);
        return f;
    }

    public static String get() {
        return of(() -> cancelled().get());
    }

    public static String getWithATimeout() {
        return of(() -> cancelled().get(1, TimeUnit.SECONDS));
    }

    public static String join() {
        return of(() -> cancelled().join());
    }

    public static String getNow() {
        return of(() -> cancelled().getNow(1));
    }

    public static String dependent() {
        return of(() -> cancelled().thenApply(x -> x).get());
    }

    public static String completedWithNoCause() {
        return of(() -> {
            CompletableFuture<Integer> f = new CompletableFuture<>();
            f.completeExceptionally(new CompletionException("none", null));
            return f.get();
        });
    }

    /** The thread waits in {@code get} when the future is cancelled, or comes after. */
    public static String waiting() throws InterruptedException {
        CompletableFuture<Integer> f = new CompletableFuture<>();
        CountDownLatch started = new CountDownLatch(1);
        String[] got = new String[1];
        Thread t = new Thread(() -> {
            started.countDown();
            got[0] = of(f::get);
        });
        t.start();
        started.await();
        f.cancel(true);
        t.join();
        return got[0];
    }

    public static String missingBundle() {
        return of(() -> ResourceBundle.getBundle("no.such.Bundle", java.util.Locale.US));
    }

    public static String primitiveInTheWay() {
        return of(() -> {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeInt(1);
            }
            return new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
        });
    }

    public static String noTasks() {
        return of(() -> {
            var pool = Executors.newFixedThreadPool(1);
            try {
                return pool.invokeAny(List.of(() -> {
                    throw new CancellationException("x");
                }));
            } finally {
                pool.shutdown();
            }
        });
    }
}
