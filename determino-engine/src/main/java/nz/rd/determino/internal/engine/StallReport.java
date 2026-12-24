package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import nz.rd.determino.run.Outcome;

/**
 * The report of a run that ended without getting anywhere ({@code STEP_LIMIT}, {@code TIME_LIMIT}): the loops each
 * thread went round last and how spin detection took each, then every thread's state and stack, and the rules that
 * would say the loops taken for work are spins.
 *
 * @param text {@link Outcome#stall}
 * @param rules {@link Outcome#stallRules}
 */
record StallReport(String text, List<String> rules) {
    /** How many rules the report suggests. */
    private static final int RULES = 3;

    /**
     * The report of {@code engine}'s run, ending as {@code kind}: made on the thread that holds the baton, while every
     * other carrier waits for it, so each stack is where its thread stands.
     */
    static StallReport of(Engine engine, Outcome.Kind kind) {
        Engine.Frames frames = engine.spi.frames;
        StringBuilder sb = new StringBuilder();
        sb.append(kind)
                .append(" after ")
                .append(engine.steps - 1)
                .append(" steps, at ")
                .append(engine.now / 1000)
                .append(" us of virtual time.\n");
        if (engine.config.options() != null) {
            sb.append("Options: ").append(engine.config.options()).append('\n');
        }
        sb.append("The loops each thread went round last (most recent first), and how determino took each:\n");
        // The loops still going round in the run's second half, then the rest: a thread held in one since doesn't spin.
        List<String> going = new ArrayList<>(), left = new ArrayList<>();
        for (ProgramThread t : engine.threads) {
            SpinDetector.Edge[] edges = t.spins.edges();
            if (t.done || edges[0] == null) {
                continue;
            }
            sb.append("  thread \"").append(t.name).append("\" (").append(t.id).append("):\n");
            for (SpinDetector.Edge e : edges) {
                if (e == null) {
                    break;
                }
                String rule = e.site instanceof Engine.LoopSite named ? named.rule() : e.site.toString();
                String line = e.site instanceof Engine.LoopSite named ? named.lineRule() : e.site.toString();
                sb.append("    loop at ")
                        .append(e.site)
                        .append(" (")
                        .append(rule)
                        .append(", ")
                        .append(line)
                        .append(", ")
                        .append(e.how)
                        .append("): ")
                        .append(e.turns)
                        .append(e.turns == 1 ? " back-edge" : " back-edges")
                        .append(", the last ")
                        .append(engine.steps - 1 - e.step)
                        .append(" steps before the end; ")
                        .append(e.verdict);
                if (e.change != null) {
                    sb.append(" (").append(e.change).append(")");
                }
                if (e.values != null) {
                    sb.append(" (now ").append(e.values).append(")");
                }
                sb.append('\n');
                if (e.verdict != SpinDetector.SPUN
                        && e.site instanceof Engine.LoopSite named
                        && !named.ruled()) {
                    (e.step >= engine.steps / 2 ? going : left).add(rule);
                }
            }
        }
        List<String> rules = Stream.concat(going.stream(), left.stream()).distinct().toList();
        sb.append("Threads:\n");
        for (ProgramThread t : engine.threads) {
            sb.append("  thread \"")
                    .append(t.name)
                    .append("\" (")
                    .append(t.id)
                    .append(t.daemon ? ", daemon" : "")
                    .append("): ");
            if (t.done) {
                sb.append("ended\n");
                continue;
            }
            Op op = t.op();
            if (t.standing != null) {
                sb.append("standing aside from a spin, until something it looked at changes: ")
                        .append(op);
            } else if (t.carrier == null) {
                sb.append("not yet run");
            } else if (t.guard != null && !t.enabled()) {
                String held = t.held();
                sb.append(held != null ? "held (" + held + ") before it can " : "blocked, waiting to ")
                        .append(op);
            } else {
                sb.append("can go on, to ").append(op);
            }
            sb.append('\n');
            if (t.carrier != null) {
                for (StackTraceElement f : ThrownCopy.program(t.carrier.getStackTrace(), frames)) {
                    if (f.getClassName().equals("java.lang.Thread")
                            && f.getMethodName().equals("getStackTrace")) {
                        continue; // The thread making the report.
                    }
                    sb.append("      at ").append(f).append('\n');
                }
            }
        }
        if (kind == Outcome.Kind.STEP_LIMIT) {
            boolean alone = engine.threads.stream().filter(t -> !t.done).count() == 1;
            sb.append(
                    alone
                            ? "Only one thread is left, so it waits for no other: the run is long, or a loop never ends."
                            : "The run may only be long.");
            sb.append(" A big library can take several million steps to start. To let a run take more, raise the limit:"
                    + " stepLimit(20_000_000) on the Scenario or Cluster, with = \"stepLimit=20000000\" on the annotation.\n");
        }
        sb.append(
                "A loop that only waits for another thread, with no Thread.onSpinWait() or yield, should stand aside; one taken for work"
                        + " never does, and a run where one waits for ever ends here.");
        if (!rules.isEmpty()) {
            sb.append(
                    " If one of the loops above only waits, say so with a rule, on the Scenario or Cluster (@DeterminoSettings(spinLoops = ...);"
                            + " --spin-loop on the command line): ");
            for (int i = 0; i < Math.min(rules.size(), RULES); i++) {
                sb.append(i == 0 ? "" : " or ")
                        .append("spinLoop(\"")
                        .append(rules.get(i))
                        .append("\")");
            }
            sb.append("; and workingLoop(...) for a loop wrongly taken for a spin.");
        }
        return new StallReport(sb.toString(), List.copyOf(rules.subList(0, Math.min(rules.size(), RULES))));
    }
}
