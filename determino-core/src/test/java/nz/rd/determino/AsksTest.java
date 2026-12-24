package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.net.Asks;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a socket, a channel, a selector, a pipe or a file's lock says of itself is a step on that object: it was none, so a search could miss
 * the runs where another thread closes or connects it just before, or just after.
 */
@Tag("reproducer")
class AsksTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            channel isOpen          | true  | false
            unconnected isOpen      | true  | false
            channel isConnected     | false | true
            channel isBlocking      | true  | false
            channel isRegistered    | false | true
            channel address         | false | true
            view isClosed           | false | true
            socket isClosed         | false | true
            unconnected isClosed    | false | true
            socket isConnected      | false | true
            socket isOutputShutdown | false | true
            socket timeout          | 0     | 5
            server isClosed         | false | true
            server port             | -1    | 77
            listening isOpen        | true  | false
            listening address       | false | true
            datagram isClosed       | false | true
            datagram port           | -1    | 99
            datagram broadcast      | true  | false
            datagrams isConnected   | false | true
            pipe isOpen             | true  | false
            selector isOpen         | true  | false
            selector keys           | 0     | 1
            key isValid             | true  | false
            key interest            | 1     | 4
            key interest, by the one that selects | 1 | 4
            file lock isValid       | true  | false
            tls isClosed            | false | true
            tls suites              | false | true
            tls client auth         | false | true
            tls server client auth  | false | true
            """)
    void whatASocketSaysOfItselfRacesWithItsChange(String what, String before, String after) {
        Set<String> all = Set.of("0 " + before, "1 " + before, "0 " + after, "1 " + after);
        for (Reduction r : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
            SearchResult found = Scenario.of(Asks.class, "run", what)
                    .memoryModel(MemoryModel.SEQUENTIAL)
                    .search()
                    .bound(2)
                    .reduction(r)
                    .run();
            assertTrue(found.complete(), found.summary());
            assertEquals(all, found.outcomes().keySet(), what + " " + r);
        }
    }

    /** {@code interestOpsOr} and {@code interestOpsAnd} are atomic, as the JDK's: neither thread's change is lost. */
    @ParameterizedTest
    @CsvSource({"true, 5", "false, 0"})
    void twoThreadsChangesOfAKeysInterestAreBothKept(boolean add, String all) {
        SearchResult found = Scenario.of(Asks.class, "interests", add).search().bound(2).run();
        assertTrue(found.complete(), found.summary());
        assertEquals(Set.of(all), found.outcomes().keySet());
    }

    /** A loop that asks waits for the other thread: a search sees that it spins, and ends. */
    @ParameterizedTest
    @ValueSource(strings = {"closed", "connected"})
    void aLoopThatAsksIsAWait(String what) {
        SearchResult found = Scenario.of(Asks.class, "until", what).search().bound(2).maxRuns(500).run();
        assertTrue(found.complete(), found.summary());
        assertEquals(Set.of(what), found.outcomes().keySet());
        assertEquals(0, found.stepLimited(), found.summary());
    }
}
