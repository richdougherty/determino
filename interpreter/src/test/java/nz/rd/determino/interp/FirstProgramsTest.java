package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;

/** What somebody new tries first (probe.life.FirstPrograms) does as on a JVM, and what isn't there is named in a program's words. */
class FirstProgramsTest {
    @Test
    void asOnAJvm() {
        List<String> wrong = new ArrayList<>();
        for (String thing : probe.life.FirstPrograms.ALL.keySet()) {
            String real = String.valueOf(probe.life.FirstPrograms.run(thing));
            Referee.Run r = run("probe.life.FirstPrograms#run(Ljava/lang/String;)Ljava/lang/Object;", thing);
            if (r.ending() != Ending.RETURNED || !r.outcome().equals(real)) {
                wrong.add(thing + "\n  real: " + real + "\n  ours: " + r.ending() + " " + r.outcome());
            }
        }
        assertEquals("", String.join("\n", wrong));
    }

    /** System.in is at its end from the start, as with input from /dev/null. */
    @Test
    void thereIsNoInput() {
        assertEquals("-1 0 null false 0", new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.life.FirstPrograms#input", Chooser.FIRST).outcome());
    }

    @Test
    void whatIsMissingIsNamedInWords() {
        Map<String, String> expected = Map.of(
            "a process", "not modelled: starting a process (native java/lang/ProcessImpl.",
            "a selector", "not modelled: waiting for channels with a Selector (native sun/nio/ch/",
            "a mapped file", OS.WINDOWS.isCurrentOs() ? "not modelled: java.nio.file on a Windows machine" : "not modelled: mapping a file into memory (FileChannel.map) (native ",
            "a native method without a library", "not modelled: the native method probe.life.Absent.ownNative (native ");
        expected.forEach((thing, words) -> {
            String got = run("probe.life.Absent#run(Ljava/lang/String;)Ljava/lang/Object;", thing).outcome();
            assertTrue(got.startsWith(words), got);
        });
    }

    private static Referee.Run run(String program, String argument) {
        Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
        referee.arguments = List.of(argument);
        return referee.run(program, Chooser.FIRST);
    }
}
