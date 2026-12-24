package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/** {@code RandomAccessFile}, {@code FileChannel} and file locks on a host's disk. */
class RandomAccessTest {
    private static final String SEGMENTS = "examples.files.Segments";

    @Test
    void theApiReadsBackWhatItWrote() {
        Cluster c = Cluster.of(examples.files.Segments.class).node("n", SEGMENTS, "selfTest");
        String got = c.run(Oracle.usual(), h -> {
            h.start("n");
            h.emit(h.receive());
        }).label();
        assertEquals("42 héllo -7 2313 24 0 -1 4 4 4 missing abXYe 5 5 abXYe! missing [one, two] [chan, lines, raf]", got);
    }

    private static Cluster.Harness appendTwiceThenPowerOff() {
        return h -> {
            h.start("log");
            h.receive();
            h.send("log", "append a");
            h.receive();
            h.send("log", "append b");
            h.receive();
            h.powerOff("log");
            h.start("log");
            h.emit(h.receive());
        };
    }

    @Test
    void aForcedChannelKeepsItsRecordsThroughAPowerCut() {
        Cluster forced = Cluster.of(examples.files.Segments.class).node("log", SEGMENTS, "log", "force");
        assertEquals(Set.of("recovered [a, b]"), forced.explore(1, Reduction.NEEDED_DEPARTURES, appendTwiceThenPowerOff()).outcomes().keySet());
        Cluster unforced = Cluster.of(examples.files.Segments.class).node("log", SEGMENTS, "log", "none");
        Set<String> got = unforced.explore(1, Reduction.NEEDED_DEPARTURES, appendTwiceThenPowerOff()).outcomes().keySet();
        assertTrue(got.contains("recovered [a, b]") && got.contains("recovered []"), got.toString());
    }

    @Test
    void aLockIsTheProcesssAndGoesWhenItDies() {
        Cluster two = Cluster.of(examples.files.Segments.class).node(Cluster.Node.of("a", SEGMENTS, "locker").host("box")).node(Cluster.Node.of("b", SEGMENTS, "locker").host("box"));
        Cluster.Harness h = c -> {
            c.start("a");
            String first = c.receive();
            c.start("b");
            String second = c.receive();
            c.kill("a");
            c.emit(first + ", " + second + ", " + c.receive());
        };
        assertEquals("a locked, b busy, b locked at last", two.run(Oracle.usual(), h).label());
        assertEquals(Set.of("a locked, b busy, b locked at last"), two.explore(2, Reduction.NEEDED_DEPARTURES, h).outcomes().keySet());
        // On different hosts, each has its own disk and its own lock.
        Cluster apart = Cluster.of(examples.files.Segments.class).node(Cluster.Node.of("a", SEGMENTS, "locker").host("x")).node(Cluster.Node.of("b", SEGMENTS, "locker").host("y"));
        assertEquals("a locked, b locked", apart.run(Oracle.usual(), c -> {
            c.start("a");
            String first = c.receive();
            c.start("b");
            c.emit(first + ", " + c.receive());
        }).label());
    }

    @Test
    void releasingLetsTheWaiterIn() {
        Cluster two = Cluster.of(examples.files.Segments.class).node(Cluster.Node.of("a", SEGMENTS, "locker").host("box")).node(Cluster.Node.of("b", SEGMENTS, "locker").host("box"));
        assertEquals("a locked, b busy, a released, b locked at last", two.run(Oracle.usual(), c -> {
            c.start("a");
            String first = c.receive();
            c.start("b");
            String second = c.receive();
            c.send("a", "go");
            String third = c.receive();
            c.emit(first + ", " + second + ", " + third + ", " + c.receive());
        }).label());
    }

    @Test
    void anInterruptEndsAWaitForALock() {
        // Before or during its wait: the channel closes and lock throws FileLockInterruptionException, status set.
        Cluster two = Cluster.of(examples.files.Segments.class).node(Cluster.Node.of("a", SEGMENTS, "locker").host("box"))
                .node(Cluster.Node.of("b", SEGMENTS, "interruptedLocker").host("box"));
        Cluster.Harness h = c -> {
            c.start("a");
            String first = c.receive();
            c.start("b");
            c.emit(first + ", " + c.receive());
        };
        String expected = "a locked, b FileLockInterruptionException status=true open=false";
        assertEquals(expected, two.run(Oracle.usual(), h).label());
        assertEquals(Set.of(expected), two.explore(2, Reduction.NEEDED_DEPARTURES, h).outcomes().keySet());
    }

    /** {@code examples.files.RandomAccess}: random access, truncation, renames, listings and deletes, one line an output. */
    @Test
    void randomAccessFilesAndFileOperationsAreAsOnAJvm() {
        Scenario s = Scenario.main(examples.files.RandomAccess.class);
        String expected = String.join(" ", """
                mkdirs=true canWrite=true
                int=42 len=11 ptr=4
                after setLength len=7
                position=11 size=11
                app=hello world size=11
                read=8 [0, 0, 0, 0, 0, 1, 2, 3] size=8
                truncated size=6
                rename=true tmp=false dst=true list=[app, epoch, log, pre]
                listFiles(l*)=1 log
                delete dir=false delete file=true deleteIfExists=true again=false list=[app, epoch]
                missing: FileNotFoundException
                createNewFile=true again=false exists=true length=0
                createNewFile without its directory: IOException
                lastModified=946684800000 set=true now=5000 missing=0 readOnly=true canonical=/d/made""".lines().toList());
        assertEquals(expected, s.run(Oracle.usual()).label());
    }

    private static Set<String> replace(boolean strict, String mode) {
        Cluster c = Cluster.of(examples.files.Replace.class).node("n1", "examples.files.Replace", "run", mode);
        return (strict ? c.directorySync() : c).explore(1, Reduction.NEEDED_DEPARTURES, h -> {
            h.start("n1");
            h.receive();
            h.powerOff("n1");
            h.start("n1");
            h.emit(h.receive());
        }).outcomes().keySet();
    }

    /** Replace-by-rename on a node: directories durable at once by default; strict, in order. */
    @Test
    void renamesAndDeletesAreDurableOnceTheirDirectoryIs() {
        assertEquals(Set.of("epoch 2, tmp false, junk false"), replace(false, "plain"));
        // The rename then the delete: both, the rename alone, or neither; never the delete alone.
        assertEquals(Set.of("epoch 2, tmp false, junk false", "epoch 2, tmp false, junk true", "epoch 1, tmp true, junk true"), replace(true, "plain"));
        assertEquals(Set.of("epoch 2, tmp false, junk false"), replace(true, "sync"));
        assertEquals(Set.of("epoch 2, tmp false, junk false"), replace(true, "next"));
    }
}
