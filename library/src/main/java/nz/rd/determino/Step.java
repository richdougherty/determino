package nz.rd.determino;

import java.util.List;
import nz.rd.determino.interp.vm.Look;

/**
 * One thing that happened: who did it, what it touched, where that thread was in the code ({@code null}: no thread did it),
 * and through which method of the JDK, if it was in one. {@code stack}: the thread's methods, the innermost first.
 */
public record Step(int number, String who, String what, Look.At where, String through, List<Look.At> stack) {
    static Look.Option taken(List<Look.Option> could, long who) {
        return could.stream().filter(x -> x.actor() == who).findFirst().orElseThrow();
    }

    static Step of(int number, Look.Option o) {
        return new Step(number, o.who(), o.what(), o.where(), o.through(), o.stack());
    }

    Step with(String value) {
        return new Step(number, who, what + value, where, through, stack);
    }

    Step saying(String words) {
        return new Step(number, who, words, where, through, stack);
    }

    private boolean writes() {
        return what.startsWith("writes ") || what.startsWith("comes to a store ");
    }

    private boolean reads() {
        return what.startsWith("reads ") || what.startsWith("comes to a load ");
    }

    /**
     * A call into the JDK in one line, from its steps: the one write it made; or, if it only read, what it read last (before that come
     * the JDK's own fields on the way there). One that wrote more, or neither, is only named.
     */
    static Step ofCall(List<Step> steps) {
        Step first = steps.get(0);
        List<Step> writes = steps.stream().filter(Step::writes).toList(), reads = steps.stream().filter(Step::reads).toList();
        Step did = writes.size() == 1 ? writes.get(0) : writes.isEmpty() && !reads.isEmpty() ? reads.get(reads.size() - 1) : null;
        return did == null ? first.saying(first.number == 0 || first.through.startsWith("Console.open") ? "begins" : first.through.startsWith("Initializing.") ? "initializes a class" : "is in " + first.through) : did.saying(did.what + " (" + did.through + ")");
    }

    @Override
    public String toString() {
        return "%4d  %s %s%s".formatted(number, who, what, where == null ? "" : "   " + where);
    }
}
