package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import nz.rd.determino.interp.sched.Chooser;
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
        Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
        referee.arguments = List.of(name);
        assertEquals(probe.life.Everyday.run(name), referee.run("probe.life.Everyday#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome());
    }
}
