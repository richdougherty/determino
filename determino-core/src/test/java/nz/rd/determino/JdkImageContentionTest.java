package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.host.HostAgent;
import org.junit.jupiter.api.Test;

/**
 * A run's thread reads the JDK's image ({@code jdk.internal.jimage}) when the run copies a JDK class: the copy's bytes
 * come from {@code Object.class.getResourceAsStream}, and {@code BasicImageReader.slice} locks the image's one
 * memory map, shared by every thread in the JVM. When another thread of the host (another run's, in a parallel
 * build) holds that monitor, the run's thread is BLOCKED for real. The wait is the runtime's, not the program's, so
 * the engine's watchdog leaves it alone: only a real monitor held by one of the run's own threads is control lost.
 * It used to end the run LOST_CONTROL after 300 ms (seen once under load in
 * {@code HostStaticsTest.runsAtOnceEachHaveTheirOwnLogging}).
 */
class JdkImageContentionTest {
    @Test
    void aRunWaitsOutAHostThreadHoldingTheJdkImage() throws Exception {
        assertTrue(HostAgent.ensureInstalled());
        Object memoryMap = imageMemoryMap();
        CountDownLatch held = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            synchronized (memoryMap) {
                held.countDown();
                try {
                    Thread.sleep(1_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        holder.start();
        held.await();
        Outcome o = Scenario.of(examples.env.HostStatics.class, "logging").run(Oracle.usual());
        holder.join();
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
    }

    /** The monitor {@code BasicImageReader.slice} takes: the boot image's memory map, opened to this test. */
    private static Object imageMemoryMap() throws Exception {
        Method m = HostAgent.class.getDeclaredMethod("instrumentation");
        m.setAccessible(true);
        Instrumentation inst = (Instrumentation) m.invoke(null);
        Module base = Object.class.getModule();
        inst.redefineModule(
                base,
                Set.of(),
                Map.of(),
                Map.of("jdk.internal.jimage", Set.of(JdkImageContentionTest.class.getModule())),
                Set.of(),
                Map.of());
        Class<?> factory = Class.forName("jdk.internal.jimage.ImageReaderFactory");
        Object image = factory.getMethod("getImageReader").invoke(null);
        Field reader = image.getClass().getDeclaredField("reader");
        reader.setAccessible(true);
        Object shared = reader.get(image);
        Field map = Class.forName("jdk.internal.jimage.BasicImageReader").getDeclaredField("memoryMap");
        map.setAccessible(true);
        return map.get(shared);
    }
}
