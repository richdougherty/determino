package nz.rd.determino;

import nz.rd.determino.interp.Platform;

/** Runs programs under the interpreter, from a test or anywhere else. Needs no agent and no flags. */
public final class Determino {
    private Determino() {}

    /**
     * Names this place in the code, for scripts ({@code "Ann to checked"}) and moments ({@code run.at("checked")}): the name stays
     * where a line number moves. It does nothing else, in a run or outside: no step, no order between other accesses.
     */
    public static void mark(String name) {}

    public static Setup on(Platform platform) {
        return new Setup(platform, "");
    }

    /** The run of {@code program} that {@link Run#line} or a file wrote down, made again. */
    public static Run again(Program program, String text) {
        return RunFile.read(text, Code.of(program));
    }

    /** One run on no processor in particular: see {@link Setup#run}. */
    public static Run run(Program program, String... script) {
        return on(Platform.sequential()).run(program, script);
    }

    /** The runs in which threads take turns, on no processor in particular, up to a bound that takes seconds: see {@link Setup#search(Program)}. */
    public static Search search(Program program) {
        return on(Platform.sequential()).search(program);
    }

    /** The same, up to {@code maxRuns}. */
    public static Search search(Program program, int maxRuns) {
        return on(Platform.sequential()).search(program, maxRuns);
    }
}
