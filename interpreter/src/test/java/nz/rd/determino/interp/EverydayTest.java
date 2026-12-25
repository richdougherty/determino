package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What ordinary programs use of the JDK (probe.life.Everyday), against the JVM this test runs on. */
class EverydayTest {
    static List<String> names() {
        return probe.life.Everyday.names();
    }

    @ParameterizedTest
    @MethodSource("names")
    void asOnAJvm(String name) {
        Assumptions.assumeFalse(OS.WINDOWS.isCurrentOs() && List.of("hmac", "aes").contains(name), "javax.crypto reads its policy by java.nio.file, which isn't modelled on Windows yet");
        Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
        referee.arguments = List.of(name);
        assertEquals(probe.life.Everyday.run(name), referee.run("probe.life.Everyday#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome());
    }
}
