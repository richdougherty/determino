package nz.rd.determino;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Prints what each setting of spin detection makes of each shape of the loop corpus
 * ({@link LoopCorpus}): the usual run, and a search within bound 2. No assertions ({@code LoopCorpusTest} has them):
 * run by name, {@code -Dtest=LoopCorpusSurvey}, optionally {@code -Dcorpus.shapes=name,name}. Each shape's rows go to
 * standard output and are added to {@code target/loop-corpus.md} as they are made: one table row each for the search's
 * outcomes, the usual run and the search's cost.
 */
class LoopCorpusSurvey {
    @Test
    void survey() throws Exception {
        String only = System.getProperty("corpus.shapes", "");
        Set<String> wanted = only.isEmpty() ? null : Set.of(only.split(","));
        Path file = Path.of("target", "loop-corpus.md");
        for (LoopCorpus.Shape shape : LoopCorpus.SHAPES) {
            if (wanted != null && !wanted.contains(shape.name())) {
                continue;
            }
            StringBuilder outcomes = new StringBuilder(), usual = new StringBuilder(), cost = new StringBuilder();
            String head = "| `" + shape.name() + "` | " + String.join(", ", new java.util.TreeSet<>(shape.expected())) + " |";
            outcomes.append("outcomes ").append(head);
            usual.append("usual ").append(head);
            cost.append("cost ").append(head);
            for (LoopCorpus.Setting setting : LoopCorpus.SETTINGS) {
                LoopCorpus.Result r = LoopCorpus.measure(shape, setting);
                outcomes.append(' ').append(verdict(shape.expected(), r)).append(" |");
                usual.append(' ').append(r.usual().strip().isEmpty() ? "(none)" : r.usual().strip()).append(", ").append(r.usualSteps()).append(" steps")
                        .append(r.usualNanos() == 0 ? "" : ", " + r.usualNanos() / 1000 + " us").append(" |");
                cost.append(' ').append(r.runs()).append(r.complete() ? "" : " (capped)")
                        .append(r.recoveryRuns() == 0 ? "" : " +" + r.recoveryRuns() + " recovery").append(", ").append(r.millis()).append(" ms |");
            }
            String rows = outcomes + "\n" + usual + "\n" + cost + "\n";
            System.out.print(rows);
            System.out.flush();
            Files.writeString(file, rows, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }

    /** The search's outcomes against what a JVM prints: each outcome, marked where it is wrong. */
    static String verdict(Set<String> expected, LoopCorpus.Result r) {
        StringBuilder sb = new StringBuilder();
        Set<String> printed = r.printed();
        for (String label : r.found()) {
            int at = label.indexOf(" [assumed spin:");
            String bare = at < 0 ? label : label.substring(0, at);
            String shown = at < 0 ? bare : bare + " (assumed)";
            if (bare.startsWith("STEP_LIMIT") || bare.startsWith("TIME_LIMIT")) {
                shown = bare.strip() + " (stall)";
            } else if (!expected.contains(bare)) {
                shown = "**" + shown + " (not on a JVM)**";
            }
            sb.append(sb.isEmpty() ? "" : "; ").append(shown);
        }
        List<String> missing = expected.stream().filter(x -> !printed.contains(x)).sorted().toList();
        if (!missing.isEmpty()) {
            sb.append("; missing ").append(String.join(", ", missing));
        }
        return sb.toString();
    }
}
