import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.binder.jvm.*;
import io.micrometer.core.instrument.simple.*;
import java.time.Duration;

public class Micrometer {
    public static void main(String[] a) {
        MockClock k = new MockClock();
        SimpleMeterRegistry r = new SimpleMeterRegistry(SimpleConfig.DEFAULT, k);
        r.counter("c", "t", "1").increment(2.5);
        Timer t = Timer.builder("t").publishPercentiles(0.5).register(r);
        for (int i = 1; i <= 9; i++) t.record(Duration.ofMillis(i));
        k.add(Duration.ofSeconds(1));
        DistributionSummary.builder("d").serviceLevelObjectives(1, 10).register(r).record(5);
        System.out.println(r.get("c").counter().count() + " " + t.count() + " " + t.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS) + " " + r.getMeters().size());
        new JvmMemoryMetrics().bindTo(r);
        new JvmThreadMetrics().bindTo(r);
        new ClassLoaderMetrics().bindTo(r);
        System.out.println((r.get("jvm.threads.live").gauge().value() > 0) + " " + (r.find("jvm.memory.used").gauges().size() > 1) + " " + (r.get("jvm.classes.loaded").gauge().value() > 100));
    }
}
