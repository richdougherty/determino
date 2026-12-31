package nz.rd.determino.world;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A run without a fault, and one for each place where a fault can happen: the result of {@link World#eachFailedSyscall},
 * {@link World#eachShortIo} and {@link Machine#eachPowerCut}.
 *
 * <pre>{@code
 * FaultSweep<Boolean> sweep = world.eachFailedSyscall(w -> { w.run().go(); return isSafe(w); }, "EIO");
 * assertEquals(List.of(), sweep.different(), sweep.toString());
 * }</pre>
 *
 * @param description what was done, in words
 * @param baseline the outcome without a fault
 * @param calls the system calls of the run without a fault, in order
 * @param runs the runs with a fault, each on a copy of the world
 */
public record FaultSweep<O>(String description, O baseline, List<Syscall> calls, List<FaultRun<O>> runs) {
    /** Those of the runs whose outcome differs from the baseline, or that threw. */
    public List<FaultRun<O>> different() {
        return runs.stream().filter(r -> r.differs(baseline)).toList();
    }

    static String shown(Object outcome) {
        if (outcome instanceof byte[] bytes) {
            return '"' + Exchange.shown(bytes) + '"';
        }
        return outcome instanceof Object[] all ? java.util.Arrays.deepToString(all) : String.valueOf(outcome);
    }

    /** What was done and the baseline, and then a line for each run that differs. */
    @Override
    public String toString() {
        List<FaultRun<O>> different = different();
        String head = description + "; " + different.size() + (different.size() == 1 ? " differs" : " differ")
                + " from the baseline " + shown(baseline);
        return Stream.concat(Stream.of(head), different.stream().map(FaultRun::toString)).collect(Collectors.joining("\n"));
    }
}
