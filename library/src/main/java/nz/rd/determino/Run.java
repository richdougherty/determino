package nz.rd.determino;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Referee;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/** A start and the choices made since. It can be made again at any time, to the same outcome, and looked at on its way. */
public final class Run {
    private final Setup setup;
    private final Code code;
    private final Recording recording;
    private final Referee.Run made;

    /** What was changed from outside on its way. */
    private final List<Put> puts;

    Run(Setup setup, Code code, Referee.Made made) {
        this(setup, code, made, List.of());
    }

    Run(Setup setup, Code code, Referee.Made made, List<Put> puts) {
        this.puts = puts;
        this.setup = setup;
        this.code = code;
        this.recording = made.recording();
        this.made = made.run();
        Setup.modelled(this.made.ending(), this.made.outcome(), made.notModelledAt());
    }

    /** What the program returned, or how else it ended: {@code throws ...}, {@code stuck: ...}, {@code crashed}. */
    public String outcome() {
        return made.outcome();
    }

    /** How it ended: returned, threw, stuck ... */
    public Ending ending() {
        return made.ending();
    }

    public String printed() {
        return made.out();
    }

    /** How many steps it has; moments go from 0, before the first, to this, after the last. */
    public int steps() {
        return recording.steps();
    }

    public Run again() {
        return new Run(setup, code, new Referee.Made(watched(null), recording), puts);
    }

    /** The run as text, to be kept in a file: see {@link Determino#again}. */
    public String text() {
        List<String> classes = new ArrayList<>();
        look(steps(), (vm, could) -> classes.addAll(Look.classes(vm)));
        Seen seen = new Seen(recording, null, null);
        watched(seen);
        return RunFile.write(setup, code, recording, puts, outcome(), classes, seen);
    }

    /** The same in one line, to be pasted into a test. */
    public String line() {
        return RunFile.pack(text());
    }

    public void save(Path file) throws IOException {
        Files.writeString(file, text());
    }

    /**
     * What happened, one fact a line, to be kept in a file and compared by an ordinary diff: who and which of their own steps
     * ({@code "Ann 3"}), what was read, written, locked or printed, and at which line. It begins with the program's own first step.
     */
    public String trace() {
        List<String> head = new ArrayList<>(setup.lines());
        head.add("program " + code.entry());
        return traced().text(head);
    }

    /** The number of the step that {@link #trace} calls {@code "Ann 3"}, for {@link #at(int)}. */
    public int step(String name) {
        return traced().step(name);
    }

    Snapshot snapshot(int step, Machine vm) {
        return Snapshot.of(step, vm, code);
    }

    private Trace traced() {
        Trace t = new Trace(this, recording);
        watched(t);
        return t;
    }

    /** The moment before step {@code step}; {@code at(steps())} is the end. */
    public Moment at(int step) {
        return new Moment(this, step);
    }

    /** The first moment at which a thread has passed {@code Determino.mark(mark)}. */
    public Moment at(String mark) {
        int[] now = {0, -1};
        watched((vm, could) -> {
            if (now[1] < 0 && Look.threads(vm).stream().anyMatch(t -> t.passed().contains(mark))) {
                now[1] = now[0];
            }
            now[0]++;
        });
        if (now[1] < 0) {
            throw new IllegalArgumentException("no thread passes the mark \"" + mark + "\" in this run");
        }
        return at(now[1]);
    }

    /** Every step, in order: who did it, what it touched, and where in the code. */
    public List<Step> path() {
        List<Step> path = new ArrayList<>();
        Recording.Taken[] steps = recording.taken().stream().filter(t -> t.kind().equals("step")).toArray(Recording.Taken[]::new);
        watched(new Machine.Watch() {
            private Look.Option taken;

            @Override
            public void before(Machine vm, Supplier<List<Look.Option>> could) {
                if (path.size() < steps.length) {
                    taken = Step.taken(could.get(), steps[path.size()].who());
                    path.add(Step.of(path.size(), taken));
                }
            }

            @Override
            public void after(Machine vm) {
                path.add(path.remove(path.size() - 1).with(taken.value().get()));
            }
        });
        return path;
    }

    /** What a field held after a step, where that isn't what it held before. */
    public record Change(Step step, Object now) {
        @Override
        public String toString() {
            return step + "  -> " + now;
        }
    }

    /**
     * The steps after which a field held something else, {@code path} as in {@link World#field}: also where the step itself was
     * another one, since what a thread does to a field that no other touches at the same time is no step of its own. A value that
     * was gone again before the step's end isn't seen.
     */
    public List<Change> changes(Class<?> of, String path) {
        return changes(of.getName(), path);
    }

    List<Change> changes(String of, String path) {
        List<Change> all = new ArrayList<>();
        List<Step> steps = path();
        Object[] was = new Object[1];
        int[] now = {0};
        watched((vm, could) -> {
            Object is = Look.field(vm, of, path);
            if (now[0] > 0 && !java.util.Objects.equals(is, was[0])) {
                all.add(new Change(steps.get(now[0] - 1), is));
            }
            was[0] = is;
            now[0]++;
        });
        return all;
    }

    /** Runs up to {@code step} and looks at the world there. */
    void look(int step, Machine.Watch at) {
        if (step < 0 || step > steps()) {
            throw new IllegalArgumentException("no moment " + step + ": this run has 0 to " + steps());
        }
        int[] now = new int[1];
        watched((vm, could) -> {
            if (now[0]++ == step) {
                at.before(vm, could);
                throw new Machine.Ended("looked");
            }
        });
    }

    /** Searches what can come after a moment of this run. */
    Search search(int step, List<Put> more, int maxRuns, String... script) {
        long[] before = new long[steps() + 1];
        int[] now = {0};
        watched((vm, could) -> before[now[0]++] = vm.steps);
        return setup.upTo(new UpTo(recording, step, before, putsUpTo(step, more)), script).search(code, maxRuns);
    }

    Run fork(int step, String... script) {
        return fork(step, List.of(), script);
    }

    Run fork(int step, List<Put> more, String... script) {
        List<Put> all = putsUpTo(step, more);
        return setup.run(code, recording, step, all, script);
    }

    Run fork(int step, int option) {
        return fork(step, List.of(), option);
    }

    Run fork(int step, List<Put> more, int option) {
        List<Put> all = putsUpTo(step, more);
        return new Run(setup, code, setup.referee(code).fork(code.entry(), recording, step, option, Put.before(all, null)), all);
    }

    private List<Put> putsUpTo(int step, List<Put> more) {
        List<Put> all = new ArrayList<>(puts);
        all.removeIf(p -> p.step() > step);
        all.addAll(more);
        return List.copyOf(all);
    }

    /** The same run once more, with {@code by} (or null) looking on. */
    private Referee.Run watched(Machine.Watch by) {
        return setup.referee(code).watched(code.entry(), recording, Put.before(puts, by));
    }

    /** How many runs {@link #nearest} tries. */
    private static final int NEAREST_TRIES = 300;

    /**
     * The run most like this one for which {@code right} holds: of those that part from this one at one step, and from there let
     * each thread go on as long as it can, one that parts latest. Null if there is none, or none among the first few hundred.
     */
    public Beside nearest(Predicate<Run> right) {
        return nearest(right, new int[1]);
    }

    /** {@code tried[0]}: how many were made. */
    private Beside nearest(Predicate<Run> right, int[] tried) {
        List<List<Look.Option>> could = new ArrayList<>();
        watched((vm, options) -> could.add(options.get()));
        long[] took = recording.taken().stream().filter(t -> t.kind().equals("step")).mapToLong(Recording.Taken::who).toArray();
        for (int step = took.length - 1; step >= 0; step--) {
            for (int option = 0; option < could.get(step).size(); option++) {
                if (could.get(step).get(option).actor() == took[step]) {
                    continue;
                }
                if (tried[0] == NEAREST_TRIES) {
                    return null;
                }
                tried[0]++;
                Run other = fork(step, option);
                if (other.ending() != Ending.NO_RUN && other.ending() != Ending.CUT && right.test(other)) {
                    return new Beside(this, other, step);
                }
            }
        }
        return null;
    }

    /**
     * The run as a person reads it: the steps of the program's own code, and a call into the JDK as one. Where the program called other
     * code, its own line comes first and the steps of that call after it.
     */
    public String told() {
        return told(0, false);
    }

    /** {@code briefly}: of a long stretch in which one thread goes on alone, only how it begins and ends. */
    String told(int from, boolean briefly) {
        List<Step> steps = new ArrayList<>();
        Set<String> ended = new HashSet<>();
        for (Step s : path()) {
            if (s.where() != null && s.where().ofTheJdk()) {
                continue; // before the program's own code, or after it
            }
            if (s.what().equals("ends") && !ended.add(s.who())) {
                continue; // it waited in between for the lock of its Thread object
            }
            if (s.number() >= from) {
                steps.add(s);
            }
        }
        List<String> lines = new ArrayList<>(), stretch = new ArrayList<>();
        Look.At caller = null;
        Look.At called = null;
        String who = null;
        int round = recording.roundFrom();
        for (int i = 0; i < steps.size(); i++) {
            Step s = steps.get(i);
            if (round >= 0 && s.number() >= round) {
                lines.addAll(briefly ? shorter(stretch, who) : stretch);
                lines.addAll(lines.isEmpty() ? List.of() : List.of(""));
                lines.add("From here the threads can go round for ever: after the steps below everything is as it was before them. No order that the search tried ends the program from here.");
                stretch.clear();
                who = null;
                round = -1;
            }
            if (!s.who().equals(who)) {
                lines.addAll(briefly ? shorter(stretch, who) : stretch);
                lines.addAll(lines.isEmpty() ? List.of() : List.of(""));
                stretch.clear();
                who = s.who();
                caller = called = null;
            }
            int mine = ownFrame(s.stack(), ownClasses);
            Look.At by = mine <= 0 ? null : s.stack().get(mine), callee = by == null || s.stack().get(mine - 1).ofTheJdk() ? null : s.stack().get(mine - 1);
            if (callee == null) {
                caller = called = null;
            } else if (!by.equals(caller) || !callee.className().equals(called.className()) || !callee.method().equals(called.method())) {
                caller = by;
                called = callee;
                stretch.add("      " + who + " calls " + simple(callee) + "   " + by);
            }
            int last = i;
            while (s.through() != null && last + 1 < steps.size() && sameCall(s, steps.get(last + 1))) {
                last++;
            }
            stretch.add((s.through() == null ? s : Step.ofCall(steps.subList(i, last + 1))).toString());
            i = last;
        }
        lines.addAll(briefly ? shorter(stretch, who) : stretch);
        return String.join("\n", lines) + "\n\n-> " + outcome();
    }

    private static boolean sameCall(Step a, Step b) {
        return a.who().equals(b.who()) && a.through().equals(b.through()) && a.where().equals(b.where());
    }

    private static String simple(Look.At at) {
        return at.className().substring(at.className().lastIndexOf('.') + 1) + "." + at.method();
    }

    /** Which of the thread's methods is the innermost of the program's own code; -1: none. */
    private int ownFrame(List<Look.At> stack, Map<String, Boolean> own) {
        for (int i = 0; i < stack.size(); i++) {
            Look.At at = stack.get(i);
            if (!at.ofTheJdk() && own.computeIfAbsent(at.className(), code::own)) {
                return i;
            }
        }
        return -1;
    }

    private final Map<String, Boolean> ownClasses = new HashMap<>();

    /** The line of the program's own code that a step came from, where the step itself was in other code; else null. */
    Look.At calledFrom(List<Look.At> stack, Look.At where) {
        int mine = ownFrame(stack, ownClasses);
        return mine < 0 || stack.get(mine).equals(where) ? null : stack.get(mine);
    }

    private static final int STRETCH_BEGINS = 6, STRETCH_ENDS = 3;

    private static List<String> shorter(List<String> stretch, String who) {
        int out = stretch.size() - STRETCH_BEGINS - STRETCH_ENDS;
        if (out < 3) {
            return stretch;
        }
        List<String> all = new ArrayList<>(stretch.subList(0, STRETCH_BEGINS));
        all.add("      ... " + who + " goes on alone, " + out + " more lines (run.told() has them)");
        all.addAll(stretch.subList(stretch.size() - STRETCH_ENDS, stretch.size()));
        return all;
    }

    private static final int LONG_LINE = 5000, LONG_TOLD = 120;

    /** What a person reads of a long run: its last steps. */
    private static String shortened(String told) {
        List<String> lines = told.lines().toList();
        int out = lines.size() - LONG_TOLD;
        return out <= 0 ? told : "(" + out + " lines before these are left out: run.told() has them)\n" + String.join("\n", lines.subList(out, lines.size()));
    }

    /** Keeps a run too long to be pasted in a file of its own, and gives the words that read it. */
    private String kept() {
        try {
            Path file = Files.createTempFile("determino-", ".run");
            save(file);
            return "Files.readString(Path.of(\"" + file.toString().replace("\\", "\\\\") + "\"))";
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The outcome of a run that got stuck calls the threads T0, T1 and so on, which are the same in every run: whom it means. */
    private String named() {
        List<String> said = java.util.regex.Pattern.compile("\\bT\\d+\\b").matcher(outcome()).results().map(java.util.regex.MatchResult::group).distinct().toList();
        if (ending() == Ending.RETURNED || ending() == Ending.CUT || said.isEmpty()) {
            return "";
        }
        String names = at(steps()).world().threads().stream().filter(t -> said.contains("T" + t.id())).map(t -> "T" + t.id() + " is " + t.name())
                .collect(java.util.stream.Collectors.joining(", "));
        return names.isEmpty() ? "" : names + ".\n\n";
    }

    /** Every exception that ended a thread, with where it was made, and its causes. The JDK's own methods are left out, but for the one that threw. */
    private String thrown() {
        if (ending() == Ending.CUT) {
            return ""; // it was stopped on the way from its last step, and has no moment after it
        }
        StringBuilder b = new StringBuilder();
        World end = at(steps()).world();
        for (Look.Thrown first : end.thrown()) {
            String who = end.threads().stream().filter(t -> t.id() == first.thread()).map(Look.Thread::name).findFirst().orElse("T" + first.thread());
            for (Look.Thrown t = first; t != null; t = t.cause()) {
                b.append(t == first ? who + " threw " : "caused by ").append(t.exception()).append("\n");
                for (int i = 0; i < t.stack().size(); i++) {
                    if (i == 0 || !t.stack().get(i).ofTheJdk()) {
                        b.append("  at ").append(t.stack().get(i)).append("\n");
                    }
                }
            }
        }
        return b.isEmpty() ? "" : b + "\n";
    }

    /** For a failed assertion: the run told, the nearest that goes right, and the line that makes this one again. */
    String report(Predicate<Run> right) {
        // In a run beside one that goes round, whoever spins would go on alone, up to the bound.
        boolean looks = right != null && recording.roundFrom() < 0;
        int[] tried = new int[1];
        Beside nearest = looks ? nearest(right, tried) : null;
        String other = nearest != null ? shortened(nearest.toString()) : !looks || tried[0] == 0 ? null
                : "No run beside this one was found to go right: " + (tried[0] == NEAREST_TRIES ? "of those that part from it at one step, the latest " : "all ") + tried[0] + " were tried"
                        + (tried[0] == NEAREST_TRIES ? "." : " that part from it at one step.");
        String line = line(), program = code.name().contains("::lambda$") ? "() -> ... the same lambda ..." : code.name();
        String why = Why.of(this, nearest);
        return named() + thrown() + (why == null ? "" : why + "\n\n") + shortened(told(0, true)) + (other == null ? "" : "\n\n" + other) + "\n\nThis run again: Determino.again(" + program + ", "
                + (line.length() <= LONG_LINE ? "\"" + line + "\")" : kept() + ")");
    }

    @Override
    public String toString() {
        return outcome() + " after " + steps() + " steps";
    }
}
