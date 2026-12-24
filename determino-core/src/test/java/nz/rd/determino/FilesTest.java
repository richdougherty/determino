package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Files on a host's disk through java.io and java.nio.file: a write read back after a restart, lost to a power cut
 * unless it was synced; replace-by-rename, which is atomic only if the new file was synced before the rename; how
 * renames and deletes become durable (at once, or once the directory or a journal is synced); what a crash kills and
 * keeps; and the java.nio.file API over the sandbox's files.
 */
@Tag("reproducer")
class FilesTest {
    private static Cluster journal(String mode) {
        return Cluster.of(examples.files.Journal.class).node("db", "examples.files.Journal", "serve", mode);
    }

    /** Sets "a", acknowledged; sets "b", acknowledged; the host loses power, or the process is killed; it restarts. */
    private static Cluster.Harness setThenCrash(boolean power) {
        return h -> {
            h.start("db");
            h.receive();
            h.send("db", "set a");
            h.receive();
            h.send("db", "set b");
            h.receive();
            if (power) {
                h.powerOff("db");
            } else {
                h.kill("db");
            }
            h.start("db");
            h.emit(h.receive());
        };
    }

    @Test
    void aWriteIsReadBackAfterARestart() {
        assertEquals("recovered b value", journal("nosync").run(Oracle.usual(), setThenCrash(false)).label());
        // A killed process loses nothing: the operating system has what it wrote.
        assertEquals(Set.of("recovered b value"), journal("nosync").explore(1, Reduction.NEEDED_DEPARTURES, setThenCrash(false))
                .outcomes().keySet());
    }

    @Test
    void anUnsyncedWriteIsLostToAPowerCut() {
        Set<String> nosync = journal("nosync").explore(1, Reduction.NEEDED_DEPARTURES, setThenCrash(true)).outcomes().keySet();
        assertTrue(nosync.contains("recovered b value") && nosync.contains("recovered (none) "), nosync.toString());
        assertEquals(Set.of("recovered b value"),
                journal("sync").explore(1, Reduction.NEEDED_DEPARTURES, setThenCrash(true)).outcomes().keySet());
    }

    @Test
    void replacingByRenameIsAtomicOnlyIfTheNewFileWasSynced() {
        assertEquals(Set.of("recovered b value"),
                journal("rename").explore(1, Reduction.NEEDED_DEPARTURES, setThenCrash(true)).outcomes().keySet());
        // Renamed before its contents were on the disk: after the power cut the name is there and the contents
        // aren't, the classic lost file.
        SearchResult r = journal("rename-nosync").explore(1, Reduction.NEEDED_DEPARTURES, setThenCrash(true));
        assertTrue(r.outcomes().keySet().stream().anyMatch(o -> !o.equals("recovered b value")), r.outcomes().keySet().toString());
        String lost = r.outcomes().keySet().stream().filter(o -> !o.equals("recovered b value")).findFirst().orElseThrow();
        Outcome again = journal("rename-nosync").run(Oracle.replay(r.schedules().get(lost), false), setThenCrash(true));
        assertEquals(lost, again.label());
    }

    private static String lines(String text) {
        return String.join(" ", text.lines().toList());
    }

    private static Outcome run(Scenario s, long seed) {
        return s.run(seed < 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
    }

    @Test
    void existenceQueriesSeeOnlyTheProvidedFiles() {
        Outcome o = run(Scenario.main(examples.files.Exists.class).file("/data/a.txt", "hello"), -1);
        assertEquals(lines("""
                /data/a.txt file=true/true/false/5 nio=true/true/false/false
                /data file=true/false/true/0 nio=true/false/true/false
                /data/missing file=false/false/false/0 nio=false/false/false/true
                /etc/os-release file=false/false/false/0 nio=false/false/false/true
                /tmp file=true/false/true/0 nio=true/false/true/false
                mkdirs=true again=false dir=true parent=true mkdir-orphan=false tmp=true root=true
                hello"""), o.label(), o.toString());
    }

    @Test
    void crashKillsAHostsThreadsResetsItsConnectionsAndLosesOrKeepsUnsyncedWrites() {
        for (long seed = 1; seed <= 12; seed++) {
            Outcome o = run(Scenario.main(examples.files.Crash.class), seed);
            assertEquals("killed=1 alive=false read: SocketException log ok=true restarted on 7000", o.label(), "seed " + seed + ": " + o);
        }
    }

    @Test
    void crashFromTheCrashingHostStopsTheCallerToo() {
        for (long seed = 1; seed <= 8; seed++) {
            Outcome o = run(Scenario.main(examples.files.CrashSelf.class), seed);
            assertEquals("both gone; log ok=true", o.label(), "seed " + seed + ": " + o);
        }
    }

    @Test
    void aCrashedHostsMonitorsAreReleased() {
        for (long seed = 1; seed <= 6; seed++) {
            Outcome o = run(Scenario.main(examples.files.CrashHeldLock.class), seed);
            assertEquals("acquired after the crash", o.label(), "seed " + seed + ": " + o);
        }
    }

    @Test
    void streamsMadeFromADescriptorAreTheStandardOnesOrShareTheFilesOffset() {
        Outcome o = run(Scenario.main(examples.files.Descriptors.class), 1);
        assertEquals(lines("""
                to the descriptor
                out still valid: true
                in is empty: -1
                the rest: bcdefg
                nothing left: -1"""), o.label(), o.toString());
    }

    @Test
    void aStreamAndItsChannelShareOnePosition() {
        Outcome o = run(Scenario.main(examples.files.StreamPosition.class), 1);
        assertEquals(lines("""
                stream position via channel: 3
                length 16, starts abcdef
                append lands at the end: g
                raf channel position: 2
                raf pointer after channel seek: 4, reads e"""), o.label(), o.toString());
    }

    @Test
    void nioFilesWorkOnTheSandboxsFiles() {
        Outcome o = run(Scenario.main(examples.files.NioFiles.class), 1);
        assertEquals(lines("""
                x: hi
                x: hi there
                create new: exists
                after move x: new, tmp false
                move without replace: exists
                list /data: [c]
                list moved: [x, z]
                delete: not empty
                walk: /data/c/a2/b/x /data/c/a2/b/z /data/c/a2/b /data/c/a2 /data/c /data
                gone: true
                delete: no such file
                createFile: true 0
                createFile again: exists
                createFile without its directory: no such file
                newBufferedReader: one two null
                readString: 8
                lastModified: 1234 946684800000"""), o.label(), o.toString());
    }

    @Test
    void writeAndWriteStringCreateTruncateAndAppend() {
        assertEquals("héllo wörld! | x | 1", Scenario.of(examples.files.WriteHelpers.class, "run").run(Oracle.usual()).label());
    }

    private static Set<String> crashRename(boolean strict, String... args) {
        Set<String> seen = new TreeSet<>();
        for (long seed = 1; seed <= 16; seed++) {
            Scenario s = Scenario.main(examples.files.CrashRename.class, args);
            seen.add(run(strict ? s.directorySync() : s, seed).label());
        }
        return seen;
    }

    @Test
    void renamesAndDeletesAreDurableAtOnceByDefault() {
        assertEquals(Set.of("epoch 2, tmp false, junk false"), crashRename(false));
    }

    @Test
    void strictDirectoriesUndoAnUnsyncedRenameOrDeleteInOrder() {
        assertEquals(Set.of("epoch 2, tmp false, junk false", "epoch 2, tmp false, junk true", "epoch 1, tmp true, junk true"), crashRename(true));
    }

    @Test
    void syncingTheDirectoryMakesThemDurable() {
        assertEquals(Set.of("epoch 2, tmp false, junk false"), crashRename(true, "sync"));
    }

    @Test
    void withAJournalSyncingANewFileCommitsTheRenameBeforeIt() {
        assertEquals(Set.of("epoch 2, tmp false, junk false, next"), crashRename(true, "next"));
    }

    @Test
    void anotherHostsSyncCommitsNothingHere() {
        assertEquals(Set.of("epoch 2, tmp false, junk false", "epoch 2, tmp false, junk true", "epoch 1, tmp true, junk true"),
                crashRename(true, "otherhost"));
    }

    /** What a crash leaves of a file written just before it: kept, lost or torn; one written long ago is kept. */
    @Test
    void writebackKeepsOldDataAndACrashDecidesTheRecent() {
        Set<String> recent = new TreeSet<>();
        for (int seed = 1; seed <= 80 && recent.size() < 4; seed++) {
            Outcome o = Scenario.main(examples.files.CrashWriteback.class)
                    .diskWriteback(java.time.Duration.ofSeconds(30)).run(Oracle.random(seed, 0.3));
            java.util.List<String> lines = o.output();
            assertEquals("old: written long ago", lines.get(0), "seed " + seed + ": " + o.label());
            recent.add(lines.get(1));
        }
        assertEquals(Set.of("recent: kept", "recent: lost", "recent: torn", "recent: gone"), recent);
        // Without writeback, old unsynced data can be lost too.
        Set<String> old = new TreeSet<>();
        for (int seed = 1; seed <= 12; seed++) {
            old.add(Scenario.main(examples.files.CrashWriteback.class).run(Oracle.random(seed, 0.3)).label().replaceFirst(" recent.*", ""));
        }
        assertTrue(old.contains("old: ") && old.contains("old: gone"), "never lost without writeback: " + old);
    }

    /** The same calls on the host's own files give the same answers. */
    @Test
    void lessUsualOptionsAndFilesDoWhatTheJdkDoes(@org.junit.jupiter.api.io.TempDir java.nio.file.Path host) throws Exception {
        OnLinux.same(
                "FilesAsTheJdk.all",
                () -> examples.io.FilesAsTheJdk.all(host.toString()),
                Scenario.of(examples.io.FilesAsTheJdk.class, "all", "/tmp").run(nz.rd.determino.run.Oracle.usual()).label());
    }

    @Test
    void theDisksOwnerAndStoreHaveNames() {
        assertEquals(
                "guest, / (determino), false, AccessDeniedException, AccessDeniedException",
                Scenario.of(examples.io.FilesAsTheJdk.class, "own").run(nz.rd.determino.run.Oracle.usual()).label());
    }

    /** A hook read the options from memory before the thread's stores had reached it, and threw for the nulls there. */
    @Test
    void optionsStillInAStoreBufferAreRead() {
        assertEquals(
                "2 12",
                Scenario.of(examples.io.FilesAsTheJdk.class, "optionsJustStored")
                        .memoryModel(MemoryModel.X86_64)
                        .run(Oracle.usual())
                        .label());
    }

    private static String shared(String method) {
        return new TreeSet<>(Scenario.of(examples.env.SharedFile.class, method)
                        .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES, 5000)
                        .outcomes()
                        .keySet())
                .toString();
    }

    /** As the operating system does it: no write lands on another's, and no two reads get the same bytes. */
    @Test
    void threadsAtOneOpenFileMoveItsPositionInTurn() {
        assertEquals("[aabb, bbaa]", shared("stream"));
        assertEquals("[aabb, bbaa]", shared("randomAccess"));
        assertEquals("[aabb, bbaa]", shared("channel"));
        assertEquals("[aabb, bbaa]", shared("appending"));
        assertEquals("[aabb, bbaa]", shared("reading"));
    }

    @Test
    void aSharedLockNeedsAReadableChannel() {
        assertEquals("[NonReadableChannelException]", shared("locks"));
    }

    /** A program's subclass of File: File's methods through it look at the run's disk, and its own are called. */
    @Test
    void aSubclassOfFileIsAFileOfTheRuns() {
        assertEquals(
                "true, true 2, false 0, true 100, true 1102, true, 3, true, true",
                Scenario.of(examples.env.OwnFiles.class, "all").run(Oracle.usual()).label());
    }

    /** Mockito's agent, lz4's library and many others make one as they start. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aFileMakesTemporaryFilesOnTheRunsDisk() throws Exception {
        OnLinux.same(
                "TempFiles.run",
                examples.io.TempFiles::run,
                Scenario.of(examples.io.TempFiles.class, "run")
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
    }

    /**
     * Netty's resolver reads the machine's hosts file itself. With none it asked a name server on the internet for
     * {@code localhost}, and a Redisson client timed out. A test's own file takes its place.
     */
    @Test
    @Tag("reproducer")
    void everyMachineHasAHostsFile() {
        Scenario s = Scenario.of(examples.files.EtcHosts.class, "read");
        assertEquals("127.0.0.1 localhost", s.run(Oracle.usual()).label());
        assertEquals("10.0.0.7 db", s.file("/etc/hosts", "10.0.0.7 db").run(Oracle.usual()).label());
    }
}
