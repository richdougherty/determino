package examples.jdk;
import java.util.List;
import java.util.concurrent.*; import java.util.concurrent.atomic.*;
public class ExecutorsAndFutures {
    public static void main(String[] a) throws Exception {
        ExecutorService ex = Executors.newFixedThreadPool(2); StringBuilder sb = new StringBuilder();
        Future<Integer> f = ex.submit(() -> { Thread.sleep(20); return 21; });
        sb.append("get=").append(f.get(1, TimeUnit.SECONDS)).append(' ');
        Future<Integer> slow = ex.submit(() -> { Thread.sleep(5_000); return 1; });
        try { slow.get(10, TimeUnit.MILLISECONDS); sb.append("noTimeout "); } catch (TimeoutException e) { sb.append("timeout "); }
        slow.cancel(true); sb.append("cancelled=").append(slow.isCancelled()).append(' ');
        List<Future<Integer>> all = ex.invokeAll(List.of(() -> 1, () -> 2)); int s = 0; for (Future<Integer> x : all) s += x.get(); sb.append("invokeAll=").append(s).append(' ');
        ex.shutdown(); sb.append("terminated=").append(ex.awaitTermination(1, TimeUnit.SECONDS)).append(' ');
        ScheduledExecutorService se = Executors.newSingleThreadScheduledExecutor(); long t0 = System.nanoTime();
        ScheduledFuture<Integer> sf = se.schedule(() -> 5, 30, TimeUnit.MILLISECONDS); sb.append("scheduled=").append(sf.get()).append('@').append((System.nanoTime() - t0) / 1_000_000).append("ms "); se.shutdown(); se.awaitTermination(1, TimeUnit.SECONDS);
        CompletableFuture<Integer> cf = CompletableFuture.supplyAsync(() -> 7).thenApply(x -> x * 2); sb.append("cf=").append(cf.get(1, TimeUnit.SECONDS)).append(' ');
        CompletableFuture<Object> any = CompletableFuture.anyOf(CompletableFuture.supplyAsync(() -> { try { Thread.sleep(100); } catch (Exception e) {} return 1; }), CompletableFuture.completedFuture(2)); sb.append("anyOf=").append(any.get()).append(' ');
        CompletableFuture<Integer> timed = new CompletableFuture<>(); try { timed.orTimeout(5, TimeUnit.MILLISECONDS).get(); } catch (Exception e) { sb.append(e.getClass().getSimpleName().replaceAll(".*\\.", "")).append(' '); }
        CompletableFuture<Integer> delayed = CompletableFuture.supplyAsync(() -> 3, CompletableFuture.delayedExecutor(10, TimeUnit.MILLISECONDS)); sb.append("delayed=").append(delayed.get());
        System.out.println(sb);
    }
}
