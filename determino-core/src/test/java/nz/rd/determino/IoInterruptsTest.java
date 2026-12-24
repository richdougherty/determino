package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/**
 * {@code Thread.interrupt} and blocking I/O, as the JDK has it ({@code examples.net.Interrupts}): a selector wakes,
 * an interruptible channel closes and throws {@code ClosedByInterruptException}, a classic socket's stream keeps
 * waiting. The interrupt may come before the operation starts or while it waits: the same either way.
 */
class IoInterruptsTest {
    private static void only(String expected, String method) {
        // A select may also return with nothing to wake it, before the interrupt comes: not what is looked at here.
        Scenario s = Scenario.of(examples.net.Interrupts.class, method).spuriousWakeups(false);
        Set<String> seen = new TreeSet<>();
        seen.add(s.run(Oracle.usual()).label());
        for (int seed = 0; seed < 10; seed++) {
            seen.add(s.run(Oracle.random(seed, 0.5)).label());
        }
        assertEquals(Set.of(expected), seen, method);
    }

    @Test
    void anInterruptWakesASelect() {
        only("selected 0 status=true", "select");
    }

    @Test
    void anInterruptClosesAChannelABlockingReadWaitsOn() {
        only("ClosedByInterruptException status=true open=false", "channelRead");
    }

    @Test
    void anInterruptClosesAChannelABlockingAcceptWaitsOn() {
        only("ClosedByInterruptException status=true open=false", "channelAccept");
    }

    @Test
    void anInterruptClosesADatagramChannelABlockingReceiveWaitsOn() {
        only("ClosedByInterruptException status=true open=false", "datagramReceive");
    }

    @Test
    void anOperationBegunInterruptedClosesTheChannel() {
        only("ClosedByInterruptException open=false status=true", "alreadySet");
    }

    @Test
    void aSocketsStreamIsNotInterruptible() {
        only("still reading, then read 7 status=true", "streamRead");
    }
}
