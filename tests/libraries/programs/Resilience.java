import io.github.resilience4j.bulkhead.*;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.ratelimiter.*;
import io.github.resilience4j.retry.*;
import java.time.Duration;

public class Resilience {
    static int n;
    public static void main(String[] a) {
        CircuitBreaker b = CircuitBreaker.of("b", CircuitBreakerConfig.custom().slidingWindowSize(4).minimumNumberOfCalls(4).waitDurationInOpenState(Duration.ofMillis(200)).permittedNumberOfCallsInHalfOpenState(1).build());
        b.getEventPublisher().onStateTransition(e -> System.out.println(e.getStateTransition()));
        for (int i = 0; i < 5; i++) try { b.executeRunnable(() -> { throw new IllegalStateException("no"); }); } catch (Exception e) { System.out.println(e.getClass().getSimpleName()); }
        try { Thread.sleep(400); } catch (InterruptedException e) { }
        System.out.println(b.executeSupplier(() -> "again") + " " + b.getState());
        Retry r = Retry.of("r", RetryConfig.custom().maxAttempts(3).waitDuration(Duration.ofMillis(10)).build());
        System.out.println(r.executeSupplier(() -> { if (n++ < 2) throw new RuntimeException(); return "after " + n; }));
        RateLimiter l = RateLimiter.of("l", RateLimiterConfig.custom().limitForPeriod(2).limitRefreshPeriod(Duration.ofHours(1)).timeoutDuration(Duration.ZERO).build());
        System.out.println(l.acquirePermission() + " " + l.acquirePermission() + " " + l.acquirePermission());
        Bulkhead h = Bulkhead.of("h", BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
        System.out.println(h.tryAcquirePermission() + " " + h.tryAcquirePermission());
    }
}
