package examples.machine;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** A future on the JDK's common pool: a thread the run didn't start, unless the package is inside. */
public class CompletableFutureAsync {
    public static void main(String[] args) throws Exception {
        CompletableFuture<Integer> cf = CompletableFuture.supplyAsync(() -> 7).thenApply(x -> x * 2);
        System.out.println("cf=" + cf.get(1, TimeUnit.SECONDS));
    }
}
