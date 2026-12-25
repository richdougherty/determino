package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.subset.HeldValues;
import examples.subset.OneThread;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A program of one thread has one right answer, the JVM's, under every memory model and however its classes are treated:
 * a thread reads what it stored last. So no search is needed, only the comparison. Three faults were of this kind, each
 * found by a library first: a stored value that the thread's own next read, through a method handle, a clone or a copy
 * of an array, didn't see.
 */
@Tag("reproducer")
class LikeTheJvmTest {
    @ParameterizedTest
    @ValueSource(classes = {OneThread.class, HeldValues.class})
    void aProgramOfOneThreadDoesWhatItDoesOnAJvm(Class<?> library) throws Exception {
        List<String> wrong = new ArrayList<>();
        int programs = 0;
        for (Method m : library.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() > 0) {
                continue;
            }
            programs++;
            String jvm = OneThread.Program.run(library.getName(), m.getName());
            for (Treatment treatment :
                    List.of(Treatment.UNDER_TEST, Treatment.THREAD_SAFE, Treatment.NOT_THREAD_SAFE)) {
                for (MemoryModel model : MemoryModel.values()) {
                    Scenario s = Scenario.of(OneThread.Program.class, "run", library.getName(), m.getName())
                            .treat(treatment, library.getName())
                            .treat(Treatment.UNDER_TEST, OneThread.Program.class.getName())
                            // A Date prints itself in the default zone: a run's is UTC, this JVM's is the machine's.
                            .timeZone(java.time.ZoneId.systemDefault())
                            .memoryModel(model);
                    // Whatever is chosen: a thread's own last store is the one it reads.
                    for (Oracle oracle : List.of(Oracle.usual(), Oracle.random(programs, 0.4))) {
                        Outcome o = s.run(oracle);
                        if (o.kind() != Outcome.Kind.PRUNED && !o.toString().equals("FINISHED " + jvm)) {
                            wrong.add(m.getName() + ", " + treatment + ", " + model + ": " + o + ", on a JVM " + jvm);
                        }
                    }
                }
            }
        }
        assertTrue(programs > 25, "programs: " + programs);
        assertEquals(List.of(), wrong);
    }
}
