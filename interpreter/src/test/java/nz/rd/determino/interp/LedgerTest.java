package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.vm.Ledger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * No step touches a raced place that its offer did not name. The search orders steps by what they offer to touch;
 * the ledger holds what each really touched against that, in searches of small programs on each kind of memory.
 * (A comparison of searches finds an outcome that was lost; this finds the cause of a loss before one is seen.)
 */
class LedgerTest {
    /**
     * Known and judged: the machine's own writes of a thread's status at its start and at its end, offered as the
     * thread's own place and its monitor. A program reads the status only where the machine models the reading as
     * touching everything (Thread.getState) or before the thread runs (Thread.start), so no order is lost by it.
     */
    private static final List<String> JUDGED = List.of("Machine.threadEnds", "Natives.lambda$threads");

    @TempDir
    static Path dir;

    @BeforeAll
    static void keepLedgers() {
        Ledger.clear();
        Ledger.on = true;
    }

    @AfterAll
    static void keepNoMore() {
        Ledger.on = false;
        Ledger.clear();
    }

    @Test
    void noStepTouchesARacedPlaceOutsideItsOffer() throws Exception {
        List<Platform> platforms = List.of(Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2), Platform.hotspot(Arch.AARCH64, Tier.C2));
        int searches = 0;
        for (long seed = 1; seed <= 6; seed++) {
            String name = "L" + seed;
            SmallProgram.of(seed, 4).write(dir, name);
            for (Platform p : platforms) {
                for (boolean byStates : new boolean[] {false, true}) {
                    Referee r = new Referee(p, new ClassSource(dir));
                    r.states = byStates;
                    r.search(name, 150);
                    searches++;
                }
            }
        }
        for (String program : new String[] {"probe.SB", "probe.left.HashGiven", "probe.left.Wake#parks", "probe.left.KnownValue", "probe.LockCounter",
                "probe.left.SyncThrows", "probe.mon.Counter", "probe.world.WaitLoop", "probe.SyncRun",
                "probe.left.InterruptClears#sleeps", "probe.left.InterruptClears#waits", "probe.left.InterruptClears#joins",
                "probe.left.InterruptClears#woken"}) {
            for (Platform p : platforms) {
                new Referee(p, PlainTest.SOURCE).search(program, 150);
                searches++;
            }
        }
        List<String> found = new ArrayList<>();
        for (String line : Ledger.report()) {
            if (JUDGED.stream().noneMatch(line::contains)) {
                found.add(line);
            }
        }
        assertTrue(searches > 40 && Ledger.watched() > 10_000, "the searches were made and watched: " + Ledger.watched() + " steps");
        assertEquals(List.of(), found, "steps that touched a raced place outside what they offered");
    }
}
