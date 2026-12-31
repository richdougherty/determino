import static org.awaitility.Awaitility.*; import org.awaitility.core.ConditionTimeoutException; import java.time.Duration; import java.util.concurrent.atomic.*;
public class Awaits {
    static int x; public static void main(String[] a) {
        AtomicInteger n = new AtomicInteger(); new Thread(() -> { for (int i = 0; i < 5; i++) { try { Thread.sleep(30); } catch (InterruptedException e) { } n.incrementAndGet(); } }).start(); await().atMost(Duration.ofSeconds(5)).until(() -> n.get() == 5); System.out.println(n); await().untilAsserted(() -> { if (x++ < 3) throw new AssertionError("not yet"); }); System.out.println(x);
        try { await("the sixth").pollInterval(Duration.ofMillis(20)).atMost(Duration.ofMillis(200)).until(n::get, v -> v == 6); } catch (ConditionTimeoutException e) { System.out.println(e.getMessage().contains("the sixth") + " " + e.getMessage().contains("200 milliseconds")); }
    }
}
