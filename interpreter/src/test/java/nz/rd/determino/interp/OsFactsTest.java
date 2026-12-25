package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Platform.Os;
import nz.rd.determino.interp.os.FileSystem;
import nz.rd.determino.interp.os.FileSystem.How;
import nz.rd.determino.interp.os.FileSystem.Refused;
import nz.rd.determino.interp.os.FileSystem.Sync;
import nz.rd.determino.interp.os.FileSystem.Why;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.Test;

/**
 * The operating systems' models against what was measured on real ones (the facts pages mac-windows.md,
 * linux-sockets.md, linux-failing-disk.md): each test is one table's rows, by system. Where a program can reach the
 * rule, a probe shows it; where it can't (java.nio.file on Windows ends by name), the file system's model is asked
 * directly, with the way of opening that the natives give each class.
 */
class OsFactsTest {
    private static final String NOT_ON_WINDOWS = "the machine steps the JDK of the host, and the Windows JDK asks for natives of its own for files and sockets, which are not modelled yet";

    private static Platform x86(Os os) {
        return new Platform(Platform.Arch.X86_64, Platform.Vm.HOTSPOT, Platform.Tier.C2, 21, os);
    }

    private static String once(Os os, String program) {
        return new Referee(x86(os), PlainTest.SOURCE).run(program, Chooser.FIRST).outcome();
    }

    private static Set<String> outcomes(Os os, String world, String program) {
        Referee referee = new Referee(x86(os), PlainTest.SOURCE);
        referee.world = World.parse(world);
        Referee.Search s = referee.search(program, 20_000);
        assertTrue(s.exhaustive(), program + ": the search did not end within 20,000 runs");
        System.out.println(program + " on " + os + ", world \"" + world + "\": every schedule, " + s.runs() + " runs");
        return s.outcomes().keySet();
    }

    // ---- files that are open (mac-windows.md section 1) ----

    /** As vm.OsNatives opens for java.io's streams: no leave for others to delete. */
    private static final How BY_JAVA_IO = How.READ;
    /** As vm.NioFileNatives opens for Files.newInputStream and newByteChannel: with leave. */
    private static final How BY_FILES = new How(true, false, false, false, false, false, false, true);
    private static final How TO_WRITE = new How(true, true, true, false, false, false, false, false);

    private static void make(FileSystem fs, String path, String content) throws Refused {
        int fd = fs.open(path, TO_WRITE);
        fs.write(fd, content.getBytes());
        fs.close(fd);
    }

    private static Why refused(Step step) {
        try {
            step.run();
            return null;
        } catch (Refused e) {
            return e.why;
        }
    }

    private interface Step {
        void run() throws Refused;
    }

    private static FileSystem withOpenFile(Os os, How how, int[] fd) throws Refused {
        FileSystem fs = nz.rd.determino.interp.os.Os.of(os).files;
        fs.makeDirectory("d");
        make(fs, "d/f", "old");
        make(fs, "g", "new");
        fd[0] = fs.open("d/f", how);
        return fs;
    }

    @Test
    void windowsAFileOpenedByJavaIoKeepsItsName() throws Refused {
        int[] fd = new int[1];
        FileSystem fs = withOpenFile(Os.WINDOWS, BY_JAVA_IO, fd);
        assertEquals(Why.IN_USE, refused(() -> fs.remove("d/f")), "delete");
        assertEquals(Why.IN_USE, refused(() -> fs.rename("d/f", "d/h", false)), "move to a new name");
        assertEquals(Why.DENIED, refused(() -> fs.rename("g", "d/f", true)), "atomic move of another onto it");
        assertEquals(Why.DENIED, refused(() -> fs.rename("d", "e", false)), "move of its directory");
        fs.close(fd[0]);
        assertNull(refused(() -> fs.rename("g", "d/f", true)), "once closed");
    }

    @Test
    void windowsAFileOpenedByFilesCanBeDeletedAndMovedButNotReplaced() throws Refused {
        int[] fd = new int[1];
        FileSystem fs = withOpenFile(Os.WINDOWS, BY_FILES, fd);
        assertEquals(Why.DENIED, refused(() -> fs.rename("g", "d/f", true)), "atomic move of another onto it");
        assertEquals(Why.DENIED, refused(() -> fs.rename("d", "e", false)), "move of its directory");
        assertNull(refused(() -> fs.rename("d/f", "d/h", false)), "move to a new name");
        assertNull(refused(() -> fs.remove("d/h")), "delete");
        assertNull(fs.facts("d/h"), "the name is free at once");
        assertNull(refused(() -> fs.remove("d")), "its directory can be deleted");
        assertArrayEquals("old".getBytes(), fs.readAt(fd[0], 0, 10), "the open one still reads");
    }

    @Test
    void elsewhereAnOpenFileHindersNothing() throws Refused {
        for (Os os : new Os[] {Os.LINUX, Os.MACOS}) {
            for (How how : new How[] {BY_JAVA_IO, BY_FILES}) {
                int[] fd = new int[1];
                FileSystem fs = withOpenFile(os, how, fd);
                assertNull(refused(() -> fs.rename("g", "d/f", true)), os + ": atomic move of another onto it");
                assertNull(refused(() -> fs.rename("d", "e", false)), os + ": move of its directory");
                assertNull(refused(() -> fs.remove("e/f")), os + ": delete");
                assertArrayEquals("old".getBytes(), fs.readAt(fd[0], 0, 10), os + ": the open one still reads");
            }
        }
    }

    /** The same from programs, as far as java.io goes on every system. */
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void openFilesFromAProgram() {
        assertEquals("deleted while open: true, exists: false, renamed while open: false, still read: data, deleted after close: false", once(Os.LINUX, "probe.io.DeleteOpen"));
        assertEquals(once(Os.LINUX, "probe.io.DeleteOpen"), once(Os.MACOS, "probe.io.DeleteOpen"));
        assertEquals("deleted while open: false, exists: true, renamed while open: false, still read: data, deleted after close: true", once(Os.WINDOWS, "probe.io.DeleteOpen"));
        String posix = "another renamed onto it: true, its directory renamed: true, still read: old, then the name has: new";
        assertEquals(posix, once(Os.LINUX, "probe.io.OpenReplace"));
        assertEquals(posix, once(Os.MACOS, "probe.io.OpenReplace"));
        assertEquals("another renamed onto it: false, its directory renamed: false, still read: old, then the name has: old", once(Os.WINDOWS, "probe.io.OpenReplace"));
    }

    /** mac-windows.md section 1, "Case": the create refused, and a move that only changes case returns and changes nothing. */
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void aRenameThatOnlyChangesCase() {
        assertEquals("abc created, after the move: [abc]", once(Os.LINUX, "probe.io.CaseRename"));
        assertEquals("abc: FileAlreadyExistsException, after the move: [Abc]", once(Os.MACOS, "probe.io.CaseRename"));
    }

    // ---- sockets (mac-windows.md section 2; linux-sockets.md) ----

    private static final String ABORTED = "SocketException An established connection was aborted by the software in your host machine";

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void aCloseWithBytesUnread() {
        String reset = "SocketException Connection reset, SocketException Connection reset";
        assertEquals("Socket.close: 5 bytes, the end, the end, write: SocketException Broken pipe"
                + "; SocketChannel.close: 5 bytes, " + reset + ", write: SocketException Broken pipe"
                + "; linger 0: 5 bytes, " + reset + ", write: SocketException Broken pipe", once(Os.LINUX, "probe.net.CloseUnread"));
        assertEquals("Socket.close: 5 bytes, " + reset + ", write: SocketException Broken pipe"
                + "; SocketChannel.close: 5 bytes, " + reset + ", write: SocketException Broken pipe"
                + "; linger 0: 5 bytes, " + reset + ", write: SocketException Broken pipe", once(Os.MACOS, "probe.net.CloseUnread"));
        assertEquals("Socket.close: 5 bytes, the end, the end, write: " + ABORTED
                + "; SocketChannel.close: 5 bytes, the end, the end, write: " + ABORTED
                + "; linger 0: 0 bytes, " + reset + ", write: " + ABORTED, once(Os.WINDOWS, "probe.net.CloseUnread"));
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void writesAfterThePeerClosed() {
        String brokenPipe = "write 1 ok, write 2: SocketException Broken pipe, write 3: SocketException Broken pipe, read: ";
        assertEquals(brokenPipe + "the end", once(Os.LINUX, "probe.net.WriteAfterClose"));
        assertEquals(brokenPipe + "SocketException Connection reset", once(Os.MACOS, "probe.net.WriteAfterClose"));
        assertEquals("write 1 ok, write 2: " + ABORTED + ", write 3: " + ABORTED + ", read: " + ABORTED, once(Os.WINDOWS, "probe.net.WriteAfterClose"));
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void aListenersBacklog() {
        assertEquals("connected while nobody accepts: 3, in the end: 5", once(Os.LINUX, "probe.net.Backlog"));
        assertEquals("connected while nobody accepts: 2, in the end: 5", once(Os.MACOS, "probe.net.Backlog"));
        String refused = "ConnectException Connection refused: getsockopt";
        assertEquals("connected while nobody accepts: 2, in the end: 2, refused: " + refused + ", " + refused + ", " + refused, once(Os.WINDOWS, "probe.net.Backlog"));
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void nobodyListens() {
        assertEquals("ConnectException Connection refused", once(Os.LINUX, "probe.net.NobodyListens"));
        assertEquals("ConnectException Connection refused", once(Os.MACOS, "probe.net.NobodyListens"));
        assertEquals("ConnectException Connection refused: connect", once(Os.WINDOWS, "probe.net.NobodyListens"));
    }

    // ---- a disk that fails or is full (linux-failing-disk.md) ----

    private static FileSystem linux(String fileSystem) {
        System.setProperty("interp.fs", fileSystem);
        try {
            return nz.rd.determino.interp.os.Os.of(Os.LINUX).files;
        } finally {
            System.clearProperty("interp.fs");
        }
    }

    private static final How READ_WRITE = new How(true, true, false, false, false, false, false, false);

    /** A file with "AAAA" in the store, open; "BBBB" written over it and not synced; the disk about to refuse. */
    private static int oldAndNew(FileSystem fs) throws Refused {
        make(fs, "f", "AAAA");
        int fd = fs.open("f", READ_WRITE);
        fs.sync(fd, Sync.FSYNC);
        int d = fs.open(".", How.READ);
        fs.sync(d, Sync.FSYNC);
        fs.close(d);
        fs.writeAt(fd, 0, "BBBB".getBytes());
        fs.failNextWriteOut();
        return fd;
    }

    private static String afterACrash(FileSystem fs) throws Refused {
        assertEquals(1, fs.crashChoices(), "one state only can be left");
        fs.crash(0);
        int fd = fs.open("f", How.READ);
        return new String(fs.readAt(fd, 0, 100));
    }

    /** The first table's rows 1 and 2: EIO, 0, 0; readers see the new bytes; the disk has the old; a new write and sync are stored. */
    @Test
    void aRefusedWriteIsToldOnceAndTheFileCountsAsWritten() throws Refused {
        for (String name : new String[] {"posix", "ext4"}) {
            FileSystem fs = linux(name);
            int fd = oldAndNew(fs);
            assertEquals(Why.IO_ERROR, refused(() -> fs.sync(fd, Sync.FSYNC)), name);
            assertNull(refused(() -> fs.sync(fd, Sync.FSYNC)), name + ": the second sync");
            assertNull(refused(() -> fs.sync(fd, Sync.FSYNC)), name + ": the third");
            assertEquals("BBBB", new String(fs.readAt(fd, 0, 100)), name + ": a reader");
            assertEquals("AAAA", afterACrash(fs), name + ": the disk");

            FileSystem again = linux(name);
            int fd2 = oldAndNew(again);
            assertEquals(Why.IO_ERROR, refused(() -> again.sync(fd2, Sync.FSYNC)), name);
            again.writeAt(fd2, 0, "CC".getBytes());
            assertNull(refused(() -> again.sync(fd2, Sync.FSYNC)), name + ": a new write's sync");
            assertEquals("CCAA", afterACrash(again), name + ": what was written after the failure is stored, what was lost is not");
        }
    }

    /** Rows 3 to 5: each descriptor is told once; one opened after somebody was told hears nothing; one opened before anybody was told hears it though it never wrote. */
    @Test
    void eachDescriptorIsToldOnce() throws Refused {
        FileSystem fs = linux("ext4");
        int writer = oldAndNew(fs);
        int other = fs.open("f", READ_WRITE);
        assertEquals(Why.IO_ERROR, refused(() -> fs.sync(other, Sync.FSYNC)), "through the other");
        assertEquals(Why.IO_ERROR, refused(() -> fs.sync(writer, Sync.FSYNC)), "through the writer");
        assertNull(refused(() -> fs.sync(other, Sync.FSYNC)));
        assertNull(refused(() -> fs.sync(writer, Sync.FSYNC)));
        int late = fs.open("f", READ_WRITE);
        assertNull(refused(() -> fs.sync(late, Sync.FSYNC)), "opened after somebody was told");

        FileSystem closed = linux("ext4");
        closed.close(oldAndNew(closed));
        int first = closed.open("f", READ_WRITE);
        assertEquals(Why.IO_ERROR, refused(() -> closed.sync(first, Sync.FSYNC)), "the first sync after the writer closed");
        int next = closed.open("f", READ_WRITE);
        assertNull(refused(() -> closed.sync(next, Sync.FSYNC)), "the next open");
    }

    /** "A full disk": the write says it, never the sync; old bytes can be overwritten; a new file is made and stays empty; a file can be made longer without writing. */
    @Test
    void aFullDiskRefusesTheWrite() throws Refused {
        FileSystem fs = linux("ext4");
        make(fs, "f", "AAAA");
        fs.fill();
        int fd = fs.open("f", READ_WRITE);
        assertEquals(Why.NO_SPACE, refused(() -> fs.writeAt(fd, 4, "B".getBytes())), "appending");
        assertNull(refused(() -> fs.writeAt(fd, 0, "BBBB".getBytes())), "overwriting in place");
        assertNull(refused(() -> fs.sync(fd, Sync.FSYNC)));
        assertNull(refused(() -> fs.setSize(fd, 1 << 20)), "ftruncate");
        int made = fs.open("new", TO_WRITE);
        assertEquals(Why.NO_SPACE, refused(() -> fs.write(made, "B".getBytes())), "the first write to a new file");
        assertNull(refused(() -> fs.sync(made, Sync.FSYNC)), "its sync");
        assertNotNull(fs.facts("new"));
        assertEquals(0, fs.facts("new").size());
    }

    /** linux-crash.md, "After a sync returned": on ext4 a new file's own sync stores its name, and the new directory it is in; by the manual pages alone it need not. */
    @Test
    void ext4StoresANewFilesNameWithItsSync() throws Refused {
        for (String name : new String[] {"posix", "ext4"}) {
            FileSystem fs = linux(name);
            fs.makeDirectory("d");
            int fd = fs.open("d/f", TO_WRITE);
            fs.write(fd, "data".getBytes());
            fs.sync(fd, Sync.FSYNC);
            if (name.equals("ext4")) {
                assertEquals(1, fs.crashChoices(), "ext4: one state only can be left");
            } else {
                assertTrue(fs.crashChoices() > 1, "posix: the name may be lost");
            }
            fs.crash(0);
            assertEquals(name.equals("ext4"), fs.facts("d/f") != null, name + ", the first state a crash may leave: the file is there");
        }
    }

    /** Not measured on macOS or Windows: asked for there, the fault is refused by name. */
    @Test
    void aFailingDiskIsLinuxsOnly() {
        for (Os os : new Os[] {Os.MACOS, Os.WINDOWS}) {
            FileSystem fs = nz.rd.determino.interp.os.Os.of(os).files;
            assertThrows(Unmodelled.class, fs::failNextWriteOut, os.toString());
            assertThrows(Unmodelled.class, fs::fill, os.toString());
        }
    }

    /** As steps a search may take anywhere: a program that syncs again after a failed sync, and then acknowledges, loses what it acknowledged. */
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void syncingAgainAfterAFailedSyncLoses() {
        Set<String> retry = outcomes(Os.LINUX, "failwrite,crash", "probe.world.SyncRetry");
        System.out.println("SyncRetry: " + retry);
        assertTrue(retry.contains("sync failed (Input/output error), sync succeeded, a reader sees new"), retry.toString());
        assertEquals(Set.of("sync succeeded, a reader sees new", "sync failed (Input/output error), sync succeeded, a reader sees new", "crashed: nothing was acknowledged",
                "crashed: the acknowledged bytes are there", "crashed: LOST: acknowledged new, the disk has old"), retry);
        Set<String> giveUp = outcomes(Os.LINUX, "failwrite,crash", "probe.world.SyncNoRetry");
        System.out.println("SyncNoRetry: " + giveUp);
        assertTrue(giveUp.contains("sync failed (Input/output error), given up"), giveUp.toString());
        assertFalse(giveUp.stream().anyMatch(o -> o.contains("LOST")), giveUp.toString());
        assertFalse(outcomes(Os.LINUX, "crash", "probe.world.SyncRetry").stream().anyMatch(o -> o.contains("LOST")), "without a failing disk");
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void theDiskFillsUpAnywhere() {
        Set<String> careful = outcomes(Os.LINUX, "fulldisk", "probe.world.FullDisk");
        System.out.println("FullDisk: " + careful);
        assertEquals(Set.of("renamed, data has new", "write: No space left on device, data has old"), careful);
        Set<String> careless = outcomes(Os.LINUX, "fulldisk", "probe.world.FullDiskCareless");
        System.out.println("FullDiskCareless: " + careless);
        assertEquals(Set.of("renamed, data has new", "write: No space left on device, renamed, data has nothing"), careless);
    }
}
