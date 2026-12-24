package examples.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import nz.rd.determino.Scenario;
import nz.rd.determino.junit.DeterminoSettings;
import nz.rd.determino.junit.DeterminoTest;
import nz.rd.determino.junit.ScenarioCustomizer;

/** docs/guide.md's tests. */
class GuideTest {
    // doc:begin timeout
    @DeterminoTest
    void aSlowReplyTimesOut() {
        CompletableFuture<String> reply = CompletableFuture.supplyAsync(() -> {
            sleep(Duration.ofMinutes(10));
            return "too late";
        });
        assertThrows(TimeoutException.class, () -> reply.get(5, TimeUnit.SECONDS));
    }
    // doc:end timeout

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // doc:begin spin
    volatile boolean ready;

    @DeterminoTest(explore = 2)
    void theWaiterSeesTheFlag() throws InterruptedException {
        Thread starter = new Thread(() -> ready = true);
        starter.start();
        while (!ready) {
            Thread.onSpinWait();
        }
        starter.join();
    }
    // doc:end spin

    // doc:begin files
    @DeterminoTest
    void theLogKeepsWhatIsWritten() throws Exception {
        Path log = Path.of("/tmp/log"); // on the run's own disk
        Files.writeString(log, "one");
        assertEquals("one", Files.readString(log));
    }
    // doc:end files

    // doc:begin network
    static class SlowNetwork implements ScenarioCustomizer {
        @Override
        public Scenario customize(Scenario s) {
            return s.networkLatency(Duration.ofMillis(1), Duration.ofMillis(50));
        }
    }
    // doc:end network

    @DeterminoSettings(customizers = SlowNetwork.class)
    static class OverASlowNetworkTest {
        @DeterminoTest
        void aByteTakesAtLeastAMillisecond() throws Exception {
            try (var listening = new java.net.ServerSocket(9000);
                    var client = new java.net.Socket("localhost", 9000);
                    var server = listening.accept()) {
                long sent = System.nanoTime();
                server.getOutputStream().write(1);
                assertEquals(1, client.getInputStream().read());
                assertTrue(System.nanoTime() - sent >= 1_000_000);
            }
        }
    }
}
