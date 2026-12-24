package nz.rd.determino;

import java.util.function.Consumer;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;

/** For tests of the run's internals: one run of a scenario, then a look at its main thread's context at the end. */
public final class MachineRuns {
    private MachineRuns() {}

    /** The usual run of {@code s}; {@code atEnd} is called on the main thread once the program's {@code main} returned. */
    public static Outcome run(Scenario s, Consumer<Ctx> atEnd) {
        var body = s.body();
        return Engine.run(main -> {
            body.run(main);
            atEnd.accept(main);
        }, s.config(Oracle.usual()));
    }
}
