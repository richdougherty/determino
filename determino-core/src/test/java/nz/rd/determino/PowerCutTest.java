package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.files.PowerCut;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.Swaps;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What a power cut may leave of a file that wasn't synced: each outcome a real disk gives, and no other. */
@Tag("reproducer")
class PowerCutTest {
    private static Set<String> after(String how, boolean strict) {
        Cluster c = Cluster.of(PowerCut.class)
                .node("box", "examples.files.PowerCut", "serve", how)
                .node(Cluster.Node.of("look", "examples.files.PowerCut", "look").host("box"));
        return new TreeSet<>((strict ? c.directorySync() : c).explore(1, Reduction.NEEDED_DEPARTURES, h -> {
            h.start("box");
            h.receive();
            h.powerOff("box");
            h.start("look");
            h.emit(h.receive());
        }).outcomes().keySet());
    }

    /**
     * A file never synced was gone after every cut that lost it: it may also be there with nothing in it or with half.
     * Renamed over a synced one, it left no file at all, which no disk does: a program reads that as its first start.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "new                  | [] [ne] [new!] none",
        "directory synced     | [] [ne] [new!]",
        "renamed              | [] [ne] [new!] none",
        "renamed over         | [] [ne] [new!]",
        "renamed over, synced | [new!]",
        "appended             | [old] [oldne] [oldnew!]",
        "deleted, then synced through what was open  | none",
        "replaced, then synced through what was open | [new!]",
    })
    void whatIsLeft(String how, String left) {
        assertEquals(left, String.join(" ", after(how, false)));
    }

    /** With strict directories the rename may be lost too: then the old file is there. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "renamed over, synced | [new!] [old], temp [new!]",
        // The delete may be lost, as the sync of a file as long as before commits no names: what was synced since is there then.
        "deleted, then synced through what was open | [new] none",
    })
    void whatIsLeftWhereARenameMayBeLost(String how, String left) {
        assertEquals(left, String.join(" ", after(how, true)));
    }

    /** Whether the directory was synced before or after the file was made decides whether its name may be lost. */
    @Test
    void aDirectorysSyncSaysThatItSharesTheNames() {
        Scenario s = Scenario.of(PowerCut.class, "guest", "directory synced meanwhile")
                .memoryModel(MemoryModel.SEQUENTIAL); // Elsewhere each of these calls is a fence, and those have an order.
        for (int seed = 0; seed < 300; seed++) {
            assertEquals(List.of(), Swaps.of(s.body(), s::configure, seed, 40).found(), "seed " + seed);
        }
    }

    /** {@code Guest.powerOff} goes by the same rule. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "new          | [] [ne] [new!] none",
        "renamed over | [] [ne] [new!]",
    })
    void whatAGuestsPowerCutLeaves(String how, String left) {
        Set<String> seen = Scenario.of(PowerCut.class, "guest", how).explore(1).outcomes().keySet();
        assertEquals(left, String.join(" ", new TreeSet<>(seen)));
    }
}
