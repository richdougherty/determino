package nz.rd.determino;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * What happened in a run, as text that holds still: one fact a line, in order, so that two files can be compared by an ordinary diff.
 *
 * <pre>Ann 3  write  Till@1000001b.balance = 70  at Till.pay(Till.java:12)  by TillTest.lambda$twoPay$0(TillTest.java:30)</pre>
 *
 * Who, and which of their own steps it is: that stays the same where only the order between threads is another one, which the number
 * of the step in the run would not. Then the kind of effect, the place and the value; the line; {@code by}, the line of the program's own
 * code that called it, if that is another one; and {@code in}, the JDK's method that the step was inside of.
 */
final class Trace implements Machine.Watch {
    private static final String FIRST = "determino trace 1";

    private final Run run;
    private final Recording.Taken[] taken;
    private final List<String> lines = new ArrayList<>();
    /** The name in the trace of each step of the run, or null: before the program's own code. */
    private final List<String> names = new ArrayList<>();
    private final Map<String, Integer> count = new HashMap<>();
    private final Map<Long, String> doers = new HashMap<>();
    private boolean begun;
    private Look.Option now;
    private int printed;

    Trace(Run run, Recording recording) {
        this.run = run;
        this.taken = recording.taken().stream().filter(t -> t.kind().equals("step")).toArray(Recording.Taken[]::new);
    }

    @Override
    public void before(Machine vm, Supplier<List<Look.Option>> could) {
        if (names.size() == taken.length) {
            return;
        }
        now = Step.taken(could.get(), taken[names.size()].who());
        begun |= now.stack().stream().anyMatch(at -> !at.ofTheJdk());
        names.add(begun ? doer() + " " + count.merge(doer(), 1, Integer::sum) : null);
        printed = Look.printed(vm).length();
    }

    @Override
    public void after(Machine vm) {
        if (!begun) {
            return;
        }
        String name = names.get(names.size() - 1);
        lines.add(name + "  " + fact(now.what() + now.value().get()) + where());
        String out = Look.printed(vm).substring(printed);
        if (!out.isEmpty()) {
            lines.add(name + "  output  \"" + RunFile.escaped(out) + "\"" + where());
        }
    }

    /** Two threads may have one name: the later one gets its number as well. */
    private String doer() {
        // What a processor finishes is a new doer each time: they are counted together, for their thread.
        return doers.computeIfAbsent(now.actor(), a -> now.where() == null || !doers.containsValue(now.who()) ? now.who() : now.who() + "#" + a);
    }

    private String where() {
        if (now.where() == null) {
            return "";
        }
        Look.At by = run.calledFrom(now.stack(), now.where());
        return "  at " + now.where() + (by == null ? "" : "  by " + by) + (now.through() == null ? "" : "  in " + now.through());
    }

    private static final String[][] KINDS = {{"reads ", "read"}, {"writes ", "write"}, {"comes to a load of ", "asks"}, {"comes to a store to ", "write"},
            {"finishes a load of ", "read"}, {"finishes a store to ", "lands"}, {"uses the lock of ", "uses lock"}, {"comes to the lock of ", "asks lock"}, {"takes the lock of ", "lock"}, {"gives back the lock of ", "unlock"}, {"notifies on ", "notify"}, {"starts", "start"}, {"ends", "end"}, {"goes on", "goes on"}};

    private static String fact(String what) {
        for (String[] k : KINDS) {
            if (what.startsWith(k[0])) {
                String rest = what.equals("goes on to its next access") ? "" : what.substring(k[0].length());
                return RunFile.escaped(rest.isBlank() ? k[1] : k[1] + "  " + rest.trim());
            }
        }
        return RunFile.escaped(what);
    }

    String text(List<String> head) {
        List<String> all = new ArrayList<>(List.of(FIRST));
        all.addAll(head);
        all.add("# not here: accesses to places that no two threads were found to race on, and what files and sockets were given and gave;"
                + " a read with no value had one that is not told yet");
        all.addAll(lines);
        all.add("outcome  " + RunFile.escaped(run.outcome()));
        return String.join("\n", all) + "\n";
    }

    /** The step of the run that has this name in the trace. */
    int step(String name) {
        int at = names.indexOf(name);
        if (at < 0) {
            throw new IllegalArgumentException("no step \"" + name + "\" in this run's trace");
        }
        return at;
    }
}
