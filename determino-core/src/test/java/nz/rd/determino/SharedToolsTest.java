package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.SharedTools;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The JDK's date formats, digests, calendars and the like, which aren't thread-safe and whose code is the host's: two threads
 * that use one with nothing to order them are reported. Each such run passed.
 */
class SharedToolsTest {
    private static void neverReported(Scenario s) {
        SearchResult r = s.search().bound(1).run();
        assertTrue(r.complete(), r.summary());
        for (Outcome o : r.outcomes().values()) {
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "SimpleDateFormat", "DateFormat", "Format", "DecimalFormat", "NumberFormat", "MessageFormat",
                "ChoiceFormat", "Date", "Timestamp", "Calendar", "TimeZone", "Scanner", "Formatter",
                "SplittableRandom",
                "IntSummaryStatistics",
                "LongSummaryStatistics",
                "DoubleSummaryStatistics",
                "BreakIterator", "CharsetDecoder", "MessageDigest", "Mac", "CRC32"
            })
    @Tag("reproducer")
    void isReportedUnlessOrderedOrOnlyRead(String of) {
        for (String how : new String[] {"changes", "changeAndRead"}) {
            Outcome o = Scenario.of(SharedTools.class, "use", of, how).run(Oracle.usual());
            assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), how + ": " + o);
            assertTrue(o.detail().contains(", which isn't thread-safe"), o.detail());
        }
        for (String how : new String[] {"locked", "reads", "handedOver", "own"}) {
            neverReported(Scenario.of(SharedTools.class, "use", of, how));
        }
    }

    @Test
    void aDateFormatInAStaticFieldIsReportedAndOneForEachThreadIsNot() {
        Outcome o = Scenario.of(SharedTools.class, "day", false).run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().contains("a java.text.SimpleDateFormat, which isn't thread-safe"), o.detail());
        neverReported(Scenario.of(SharedTools.class, "day", true));
    }

    /** What a class of the program's own does about it is in its own code. */
    @Test
    void oneOfTheProgramsOwnThatTakesALockIsNotReported() {
        neverReported(Scenario.of(SharedTools.class, "subclass"));
    }

    /** Accepted: a buffer's documentation says it isn't thread-safe, but threads write one at places of their own. */
    @Test
    void aBufferIsNotReported() {
        neverReported(Scenario.of(SharedTools.class, "buffer"));
    }

    @Test
    void norWithTheCheckOffForTheClass() {
        neverReported(Scenario.of(SharedTools.class, "day", false)
                .with(Option.CONCURRENT_USE, "java.text.**", Treatment.ConcurrentUse.EXPLORED));
    }
}
