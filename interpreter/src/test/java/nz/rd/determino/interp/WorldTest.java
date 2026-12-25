package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** The world's imperfections as steps that may happen at any point (vm.Events): what each lets a search find. Every search here ends. */
class WorldTest {
    private static final String NOT_ON_WINDOWS = "the machine steps the JDK of the host, and the Windows JDK asks for natives of its own for files and sockets, which are not modelled yet";

    private static final String KEPT = "crashed: nothing acknowledged is lost";
    private static final String NO_CRASH = "no crash";

    private static Platform x86(Platform.Os os) {
        return new Platform(Platform.Arch.X86_64, Platform.Vm.HOTSPOT, Platform.Tier.C2, 21, os);
    }

    private static Set<String> outcomes(Platform p, String world, String program) {
        Referee referee = new Referee(p, PlainTest.SOURCE);
        referee.world = World.parse(world);
        Referee.Search s = referee.search(program, 50_000);
        assertTrue(s.exhaustive(), program + ": the search did not end");
        return s.outcomes().keySet();
    }

    private static Set<String> journal(Platform.Os os, String fileSystem, String program) {
        System.setProperty("interp.fs", fileSystem);
        try {
            return outcomes(x86(os), "crash", "probe.world." + program);
        } finally {
            System.clearProperty("interp.fs");
        }
    }

    private static boolean loses(Set<String> outcomes) {
        return outcomes.stream().anyMatch(o -> o.startsWith("crashed: LOST"));
    }

    /** A journal that syncs each record and its own name keeps what it acknowledged, wherever the power fails: but not on macOS, where fsync does not reach the disk. */
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void powerFailsAnywhere() {
        assertEquals(Set.of(KEPT, NO_CRASH), journal(Platform.Os.LINUX, "posix", "Journal"));
        assertEquals(Set.of(KEPT, NO_CRASH), journal(Platform.Os.LINUX, "ext4", "Journal"));
        assertEquals(Set.of(KEPT, NO_CRASH), journal(Platform.Os.WINDOWS, "ntfs", "Journal"));
        assertTrue(loses(journal(Platform.Os.MACOS, "apfs", "Journal")));
        for (Platform.Os os : Platform.Os.values()) {
            String fs = os == Platform.Os.LINUX ? "posix" : os == Platform.Os.MACOS ? "apfs" : "ntfs";
            assertTrue(loses(journal(os, fs, "JournalNoSync")), os + ": records not synced");
        }
        // The journal's name is never synced: lost with the whole file where names need a sync of their own. That is what
        // the manual pages allow; ext4 as measured stores a file's name with the file's own sync (linux-crash.md, "After a sync returned").
        assertTrue(loses(journal(Platform.Os.LINUX, "posix", "JournalNoNameSync")));
        assertEquals(Set.of(KEPT, NO_CRASH), journal(Platform.Os.LINUX, "ext4", "JournalNoNameSync"));
        assertEquals(Set.of(KEPT, NO_CRASH), journal(Platform.Os.WINDOWS, "ntfs", "JournalNoNameSync"));
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void withoutPowerFailuresNothingCrashes() {
        assertEquals(Set.of(NO_CRASH), outcomes(x86(Platform.Os.LINUX), "", "probe.world.JournalNoSync"));
    }

    @Test
    void aCollectionComesAnywhere() {
        Platform p = x86(Platform.Os.LINUX);
        assertEquals(Set.of("there", "gone before the check", "null after the check"), outcomes(p, "collect", "probe.world.WeakCache"));
        assertEquals(Set.of("there"), outcomes(p, "", "probe.world.WeakCache"));
        assertEquals(Set.of("size 0", "size 1"), outcomes(p, "collect", "probe.world.WeakMap"));
        assertEquals(Set.of("size 1"), outcomes(p, "", "probe.world.WeakMap"));
    }

    @Test
    void aFullHeap() {
        Referee referee = new Referee(x86(Platform.Os.LINUX), PlainTest.SOURCE);
        referee.world = World.parse("heap=3000000");
        assertEquals("OutOfMemoryError caught; soft reference cleared, and it outlived the weak one", referee.run("probe.world.Oom", nz.rd.determino.interp.sched.Chooser.FIRST).outcome());
    }

    /**
     * Object.wait and LockSupport.park may go on for no reason; the API says so and asks for a loop. In a world where
     * that happens once, a wait under an if is caught and one in a loop is right.
     */
    @Test
    void aWaitMayEndForNoReason() {
        Platform p = x86(Platform.Os.LINUX);
        assertEquals(Set.of("told"), outcomes(p, "", "probe.world.WaitOnce"));
        assertEquals(Set.of("told", "woke untold"), outcomes(p, "wakes", "probe.world.WaitOnce"));
        assertEquals(Set.of("told"), outcomes(p, "wakes=2", "probe.world.WaitLoop"));
        assertEquals(Set.of("told"), outcomes(p, "", "probe.world.ParkOnce"));
        assertEquals(Set.of("told", "woke untold"), outcomes(p, "wakes", "probe.world.ParkOnce"));
    }

    /**
     * The paused lease holder: time passes for one thread while another, which could go on, stands still between
     * checking its lease and using it. Only a world where that can happen shows both at work.
     */
    @Test
    void aLeaseRunsOutUnderAPausedHolder() {
        // On the sequential memory: the fault is about time, not about stores. (On x86-64 the same two searches did
        // not end within 50,000 runs; there every store's landing multiplies the points at which time may pass.)
        Platform p = Platform.sequential();
        assertEquals(Set.of("one at a time"), outcomes(p, "", "probe.world.Lease"));
        assertEquals(Set.of("one at a time", "both at work"), outcomes(p, "timeouts", "probe.world.Lease"));
    }

    @Test
    void aTimedWaitRunsOutOnASlowMachine() {
        Platform p = x86(Platform.Os.LINUX);
        assertEquals(Set.of("in time", "timed out"), outcomes(p, "timeouts", "probe.world.TimedAwait"));
        assertEquals(Set.of("in time"), outcomes(p, "", "probe.world.TimedAwait"));
    }

    @Test
    void theWallClockIsSet() {
        Platform p = x86(Platform.Os.LINUX);
        String fine = "by the wall clock a moment, by nanoTime a moment";
        assertEquals(Set.of(fine, "by the wall clock an age, by nanoTime a moment", "by the wall clock less than nothing, by nanoTime a moment"), outcomes(p, "clockjump", "probe.world.Elapsed"));
        assertEquals(Set.of(fine), outcomes(p, "", "probe.world.Elapsed"));
    }
}
