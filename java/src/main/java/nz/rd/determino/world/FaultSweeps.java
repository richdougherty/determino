package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Runs a copy of a world for each system call at which a fault can happen. */
final class FaultSweeps {
    private FaultSweeps() {}

    /** The calls that a world's runs come to, and which of them has a fault. */
    static final class Watch {
        private final int number;
        private final String fault;
        private final List<Syscall> calls = new ArrayList<>();

        Watch(int number, String fault) {
            this.number = number;
            this.fault = fault;
        }

        /** For a copy of the world, which goes on counting for itself. */
        Watch copy() {
            Watch other = new Watch(number, fault);
            other.calls.addAll(calls);
            return other;
        }

        /** What the next run is told: the number counts from its beginning, and 0 is none. */
        List<Object> words() {
            return List.of(Math.max(number - calls.size(), 0), fault);
        }

        void add(World world, List<String> words) {
            for (int i = 0; i + Syscall.WORDS <= words.size(); i += Syscall.WORDS) {
                calls.add(Syscall.of(world, calls.size() + 1, words.subList(i, i + Syscall.WORDS)));
            }
        }
    }

    static <O> FaultRun<O> run(Optional<Syscall> where, String fault, World copy, Function<? super World, ? extends O> outcome) {
        try {
            return new FaultRun<>(where, fault, outcome.apply(copy), null);
        } catch (NotModelledException e) {
            throw e;
        } catch (Exception | AssertionError e) {
            return new FaultRun<>(where, fault, null, e);
        }
    }

    static <O> FaultSweep<O> eachPowerCut(Machine machine, String directory, Function<Machine, List<Map<String, byte[]>>> states,
            Function<? super World, ? extends O> outcome) {
        List<Syscall> calls = new ArrayList<>();
        List<FaultRun<O>> runs = new ArrayList<>();
        try (World world = machine.world.copy()) {
            Machine own = world.machines().get(machine.number());
            // With nothing else in the world, the program after the cut can only see the files, and the test the console too.
            Set<String> seen = world.machines().size() == 1 ? new HashSet<>() : null;
            EmulatedThread before = null;
            while (true) {
                World.Run run = world.run().holdDisk().until(Point.changesFile(directory));
                Ended ended = (before == null ? run : run.past(before)).go();
                if (ended.reason() == Ended.Reason.LIMIT) {
                    throw new IllegalStateException("the program did not end: " + ended);
                }
                if (ended.reason() != Ended.Reason.REACHED) {
                    break;
                }
                before = ended.thread().orElseThrow();
                List<String> words = world.ask("file syscall", before.id());
                if (!before.id().startsWith(machine.number() + "/")) {
                    continue;
                }
                Syscall call = Syscall.of(world, calls.size() + 1, words);
                calls.add(call);
                cut(own, Optional.of(call), directory, states, seen, outcome, runs);
            }
            cut(own, Optional.empty(), directory, states, seen, outcome, runs);
            world.run().holdTime().hold(world.threads().toArray(EmulatedThread[]::new)).go();
            own.failPower();
            O baseline = outcome.apply(world);
            String description = "cut the power in " + runs.size() + " states around " + calls.size() + " calls that change files";
            return new FaultSweep<>(description, baseline, List.copyOf(calls), runs);
        }
    }

    private static <O> void cut(Machine machine, Optional<Syscall> call, String directory,
            Function<Machine, List<Map<String, byte[]>>> states, Set<String> seen, Function<? super World, ? extends O> outcome,
            List<FaultRun<O>> runs) {
        for (Map<String, byte[]> files : states.apply(machine)) {
            StringBuilder key = new StringBuilder(machine.console());
            files.forEach((path, contents) -> key.append('\0').append(path).append('\0').append(text(contents)));
            if (seen != null && !seen.add(key.toString())) {
                continue;
            }
            try (World copy = machine.world.copy()) {
                copy.machines().get(machine.number()).failPower(directory, files);
                runs.add(run(call, "with " + shown(files), copy, outcome));
            }
        }
    }

    private static String text(byte[] contents) {
        return new String(contents, StandardCharsets.ISO_8859_1);
    }

    private static String shown(Map<String, byte[]> files) {
        return files.isEmpty() ? "no files" : files.entrySet().stream().map(f -> {
            String text = text(f.getValue()).replace("\n", "\\n").replace('\0', '.');
            boolean isLong = text.length() > 30;
            return f.getKey() + " \"" + (isLong ? text.substring(0, 30) : text) + "\""
                    + (isLong ? "... (" + f.getValue().length + " bytes)" : "");
        }).collect(Collectors.joining(", "));
    }

    static <O> FaultSweep<O> each(World world, Function<? super World, ? extends O> outcome, String fault,
            Predicate<? super Syscall> wanted, Function<int[], String> description) {
        List<Syscall> calls;
        O baseline;
        try (World copy = world.copy()) {
            copy.watch = new Watch(0, fault);
            baseline = outcome.apply(copy);
            calls = List.copyOf(copy.watch.calls);
        }
        List<FaultRun<O>> runs = new ArrayList<>();
        for (Syscall call : calls) {
            if (!wanted.test(call)) {
                continue;
            }
            try (World copy = world.copy()) {
                copy.watch = new Watch(call.number(), fault);
                runs.add(run(Optional.of(call), "", copy, outcome));
                List<Syscall> seen = copy.watch.calls;
                boolean same = seen.size() >= call.number();
                for (int i = 0; same && i < call.number(); i++) {
                    same = seen.get(i).same().equals(calls.get(i).same());
                }
                if (!same) {
                    throw new IllegalArgumentException("the run with a fault at " + call
                            + " differs from the baseline before that call: the function must depend only on the world it is given");
                }
            }
        }
        return new FaultSweep<>(description.apply(new int[] {runs.size(), calls.size()}), baseline, calls, runs);
    }
}
