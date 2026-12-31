import dev.failsafe.*;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

public class Failsafe {
    public static void main(String[] a) throws Exception {
        AtomicInteger n = new AtomicInteger();
        RetryPolicy<Object> r = RetryPolicy.builder().withMaxRetries(3).withBackoff(Duration.ofMillis(5), Duration.ofMillis(50)).build();
        System.out.println(dev.failsafe.Failsafe.with(r).get(() -> { if (n.incrementAndGet() < 3) throw new IllegalStateException(); return "after " + n; }));
        System.out.println(dev.failsafe.Failsafe.with(Fallback.of("instead"), r).getAsync(() -> { throw new RuntimeException("x"); }).get());
        try { dev.failsafe.Failsafe.with(Timeout.builder(Duration.ofMillis(100)).withInterrupt().build()).run(() -> Thread.sleep(100_000)); } catch (TimeoutExceededException e) { System.out.println("too long"); }
        CircuitBreaker<Object> c = CircuitBreaker.builder().withFailureThreshold(2).withDelay(Duration.ofMillis(100)).build();
        for (int i = 0; i < 2; i++) try { dev.failsafe.Failsafe.with(c).run(() -> { throw new Exception(); }); } catch (FailsafeException e) { System.out.println(c.getState()); }
        Thread.sleep(200);
        dev.failsafe.Failsafe.with(c).run(() -> { });
        System.out.println(c.getState());
        System.exit(0);
    }
}
