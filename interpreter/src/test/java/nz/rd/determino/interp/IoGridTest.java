package nz.rd.determino.interp;

import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Files and TCP, cell by cell (probe.grid.Io and Net), against the JVM this test runs on. The machine's system here is Linux, so that JVM's must be too. */
@EnabledOnOs(OS.LINUX)
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "compared with the host, whose files and errors are Windows' there and Linux's in the run; and java.nio.file isn't modelled there")
class IoGridTest {
    @ParameterizedTest
    @ValueSource(strings = {"file", "names", "files", "open", "copies", "streams", "random", "channels", "closed"})
    void files(String part) throws Exception {
        same((String) probe.grid.Io.run(part), "Io", part);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sockets", "listeners", "channels", "addresses"})
    void sockets(String part) throws Exception {
        same((String) probe.grid.Net.run(part), "Net", part);
    }

    static void same(String onTheJvm, String grid, String part) {
        String[] real = onTheJvm.split("\n");
        Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
        referee.arguments = List.of(part);
        String[] ours = referee.run("probe.grid." + grid + "#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome().split("\n");
        System.out.println(part + ": " + real.length + " lines");
        List<String> differ = new ArrayList<>();
        for (int i = 0; i < Math.max(real.length, ours.length); i++) {
            String r = i < real.length ? real[i] : "(no line)";
            String o = i < ours.length ? ours[i] : "(no line)";
            if (!r.equals(o)) {
                differ.add(part + " " + i + "\n  real: " + r + "\n  ours: " + o);
            }
        }
        assertEquals("", String.join("\n", differ));
    }
}
