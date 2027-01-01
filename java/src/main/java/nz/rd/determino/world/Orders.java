package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Brings about the other orders of two accesses, each in a copy of a world: for {@link World#tryRace(Race, Function)}. */
final class Orders<O> implements AutoCloseable {
    private static final String PAST = "past the other access";
    private static final String FAR = "until they all wait";
    /** So many steps of a thread between its load and its store are looked at. */
    private static final int MOST_BETWEEN = 100_000;
    private static final long MOST_STEPS = 1_000_000_000;
    private static final Pattern LOADER = Pattern.compile(" of loader \\d+");
    private static final Pattern PLACE = Pattern.compile("(.*):(\\d+)");

    private final World world;
    private final String name;
    private final Function<? super World, ? extends O> outcome;
    private final List<TriedOrder<O>> runs = new ArrayList<>();
    /** By the step of an access, the world right before it. To go back in a long history takes longer than to run on from there. */
    private final Map<Long, Before> before = new HashMap<>();

    /** Why the thread does not stand right before its access, if so. */
    private record Before(World world, Optional<String> unreached) {}

    private Orders(World world, String name, Function<? super World, ? extends O> outcome) {
        this.world = world;
        this.name = name;
        this.outcome = outcome;
    }

    static <O> List<TriedOrder<O>> of(World world, Race race, Function<? super World, ? extends O> outcome) {
        Race.Access first = race.first();
        Race.Access second = race.second();
        try (Orders<O> orders = new Orders<>(world, race.name(), outcome)) {
            // The run did `first` before `second`. The other way round needs `first` held. `second` held longer than it was lets
            // what comes after `first` happen before it, too.
            orders.held(first, second, PAST);
            orders.held(first, second, FAR);
            orders.held(second, first, FAR);
            orders.torn(first, second);
            orders.deferred(first, second);
            orders.older(first, second);
            return List.copyOf(orders.runs);
        }
    }

    static <O> List<TriedOrder<O>> of(World world, LostUpdate update, Function<? super World, ? extends O> outcome) {
        try (Orders<O> orders = new Orders<>(world, update.name(), outcome)) {
            orders.between(update, PAST);
            orders.between(update, FAR);
            return List.copyOf(orders.runs);
        }
    }

    @Override
    public void close() {
        before.values().forEach(b -> b.world.close());
    }

    private void held(Race.Access held, Race.Access other, String others) {
        try (World copy = before(held).world.copy()) {
            Optional<String> unreached = before(held).unreached.or(() -> othersGo(copy, Optional.of(in(copy, held)), other, others));
            ran(held, "before its " + op(held) + " at " + held.location(), others, copy, unreached);
        }
    }

    private void between(LostUpdate update, String others) {
        Race.Access load = update.load();
        String place = "between its load at " + load.location() + " and its store at " + update.store().location();
        try (World copy = before(load).world.copy()) {
            Optional<String> unreached = before(load).unreached;
            if (unreached.isPresent()) {
                ran(load, place, others, copy, unreached);
                return;
            }
            // Between the load and the store the thread may still have the lock of the one, or already that of the other. It is
            // held after the load, or else after the first lock that it gives back with which the other gets past.
            EmulatedThread thread = in(copy, load).step();
            Optional<String> first = Optional.empty();
            while (true) {
                try (World here = copy.copy()) {
                    unreached = othersGo(here, Optional.of(in(here, load)), update.other(), PAST);
                    if (unreached.isEmpty()) {
                        if (others.equals(PAST)) {
                            ran(load, place, others, here, unreached);
                        } else {
                            ran(load, place, others, copy, othersGo(copy, Optional.of(thread), update.other(), others));
                        }
                        return;
                    }
                }
                first = first.isPresent() ? first : unreached;
                if (!givesALockBack(thread, update.store())) {
                    ran(load, place, others, copy, first);
                    return;
                }
            }
        }
    }

    /** On 32 bits, a half of a long is seen. */
    private void torn(Race.Access held, Race.Access other) {
        if (before(held).unreached.isPresent()) {
            return;
        }
        try (World copy = before(held).world.copy()) {
            EmulatedThread thread = in(copy, held).step();
            // On x86 the half waits in the store buffer, behind the stores before it.
            String drain = "drain " + thread.id();
            while (copy.possibleSteps().contains(drain)) {
                copy.step(drain);
            }
            if (isAboutTo(thread, name + "+4", op(held))) {
                ran(held, "between the two halves of its " + op(held) + " at " + held.location(), PAST, copy,
                        othersGo(copy, Optional.of(thread), other, PAST));
            }
        }
    }

    /** ARM and POWER do a store after what follows it. */
    private void deferred(Race.Access held, Race.Access other) {
        if (before(held).unreached.isPresent() || held.op() != Race.Op.STORE) {
            return;
        }
        String place = "defers its store at " + held.location();
        try (World copy = before(held).world.copy()) {
            EmulatedThread thread = in(copy, held);
            if (!copy.possibleSteps().contains("later " + thread.id())) {
                return;
            }
            thread.defer();
            // The others see the store missing for as long as nothing forces it out, so the thread stops right before that. If it
            // then has a lock that the others need, they go on together with it.
            try (World far = asFarAsItIsLate(copy, thread)) {
                EmulatedThread late = in(far, held);
                Optional<String> why = othersGo(far, Optional.of(late), other, PAST);
                if (why.isPresent() && othersGo(copy, Optional.empty(), other, PAST).isEmpty() && isLate(copy, thread)) {
                    ran(held, place, PAST, copy, Optional.empty());
                } else {
                    ran(held, place, PAST, far, why.map(w -> "the processor does the store at the latest before " + nextShown(late)
                            + ", and until then " + w));
                }
            }
        }
    }

    /** The other side of what ARM and POWER do: the load, which came after the store, returns a value from before it. */
    private void older(Race.Access store, Race.Access load) {
        if (store.op() != Race.Op.STORE || load.op() != Race.Op.LOAD || before(load).unreached.isPresent()) {
            return;
        }
        World at = before(load).world;
        String id = load.thread().id();
        String older = "older " + id + "/";
        List<String> steps = at.possibleSteps();
        TreeSet<Integer> back = new TreeSet<>();
        steps.stream().filter(s -> s.startsWith(older)).forEach(s -> back.add(Integer.parseInt(s.substring(older.length()))));
        if (back.isEmpty() && steps.contains("later " + id)) {
            ran(load, "loads a stale value at " + load.location(), PAST, at, Optional.of("no older value is available to it"));
        }
        // The nearest one, and the one furthest back: a field that is stored in a loop has many.
        for (int n : back.isEmpty() ? Set.<Integer>of() : new TreeSet<>(List.of(back.first(), back.last()))) {
            try (World copy = at.copy()) {
                in(copy, load).loadOlder(n);
                ran(load, "loads a stale value (" + n + (n > 1 ? " stores" : " store") + " older) at " + load.location(), PAST, copy,
                        Optional.empty());
            }
        }
    }

    private void ran(Race.Access held, String place, String others, World copy, Optional<String> unreached) {
        String thread = held.threadName().isEmpty() ? held.thread().id() : held.threadName();
        if (unreached.isPresent()) {
            runs.add(new TriedOrder<>(thread, place, others, null, null, unreached));
            return;
        }
        FaultRun<O> came = FaultSweeps.run(Optional.empty(), "", copy, outcome);
        runs.add(new TriedOrder<>(thread, place, others, came.outcome(), came.error(), unreached));
    }

    private Before before(Race.Access held) {
        return before.computeIfAbsent(held.step(), step -> {
            World copy = world.copy();
            return new Before(copy, goesTo(copy, held));
        });
    }

    private Optional<String> goesTo(World copy, Race.Access held) {
        // Nobody asks the copy for its races. With the notes for them it would take several times as long, and gigabytes.
        copy.detectRaces(false);
        long steps = held.step() - 1 - copy.stepsDone();
        if (steps < 0) {
            if (!copy.recordsHistory()) {
                return Optional.of("the world is already past the access; take a copy before the run that you watch, and pass that, "
                        + "or call recordHistory(true) before that run");
            }
            copy.reverseSteps(-steps);
            if (copy.stepsDone() != held.step() - 1) {
                return Optional.of("the access was before recordHistory(true)");
            }
        } else if (steps > 0) {
            // Up to here it is the run in which the race was seen, step for step, if that was a plain one.
            copy.run().maxSteps(steps).go();
        }
        return isAboutTo(in(copy, held), name, op(held)) ? Optional.empty()
                : Optional.of("the thread is elsewhere at this step; the run that you watched wasn't a plain run() from this world; "
                        + "call recordHistory(true) before it and tryRace on the world that ran");
    }

    /** The others go on while the thread is held. Returns why they can't, if so. */
    private Optional<String> othersGo(World copy, Optional<EmulatedThread> held, Race.Access other, String how) {
        World.Run run = copy.run().maxSteps(MOST_STEPS);
        held.ifPresent(run::hold);
        if (how.equals(FAR)) {
            // Not on into the time: a program with a timer would never come to an end.
            Ended ended = run.holdTime().go();
            if (ended.reason() == Ended.Reason.LIMIT) {
                return Optional.of("the others still ran after " + MOST_STEPS + " steps");
            }
            return ended.steps() > 0 ? Optional.empty() : Optional.of("nothing else can go on while it is held");
        }
        EmulatedThread passing = in(copy, other);
        String who = other.threadName().isEmpty() ? "the other thread" : other.threadName();
        Matcher place = PLACE.matcher(other.location().split(" from ")[0]);
        if (!place.matches()) {
            return Optional.of(who + " has no line at " + other.location());
        }
        Ended ended = run.until(passing, Point.line(place.group(1), Integer.parseInt(place.group(2)))).go();
        if (ended.reason() != Ended.Reason.REACHED) {
            return Optional.of(who + " doesn't come to " + other.location() + ": "
                    + (ended.diagnostics().isEmpty() ? "the run ended as " + ended.reason() : String.join("; ", ended.diagnostics())));
        }
        // The thread, which stands at the line, goes to the access itself and past it.
        for (int i = 0; i < 1000 && !passing.isGone() && passing.canGo(); i++) {
            boolean done = isAboutTo(passing, name, op(other));
            passing.step();
            if (done) {
                if (isAboutTo(passing, name + "+4", op(other))) {
                    passing.step();
                }
                return Optional.empty();
            }
        }
        return Optional.of(who + " reached " + other.location() + " without accessing " + name);
    }

    /** Moves the thread on to right after the next lock that it gives back, unless its store comes first. */
    private boolean givesALockBack(EmulatedThread thread, Race.Access store) {
        for (int i = 0; i < MOST_BETWEEN; i++) {
            if (thread.isGone() || !thread.canGo() || isAboutTo(thread, name, op(store))) {
                return false;
            }
            String step = thread.nextStep();
            thread.step();
            if (step.startsWith("unlock ") || (step.startsWith("store ") && step.contains("Sync") && step.contains(".state = 0"))) {
                return true;
            }
        }
        return false;
    }

    /** A copy in which the thread went on by itself, to right before the step that forces its deferred store out. */
    private static World asFarAsItIsLate(World world, EmulatedThread thread) {
        long low = 0;
        long high = 1;
        while (high < MOST_BETWEEN && isLateAfter(world, thread, high)) {
            low = high;
            high *= 2;
        }
        while (high - low > 1) {
            long middle = (low + high) / 2;
            if (isLateAfter(world, thread, middle)) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return after(world, thread, low);
    }

    private static boolean isLateAfter(World world, EmulatedThread thread, long steps) {
        try (World copy = after(world, thread, steps)) {
            return isLate(copy, thread);
        }
    }

    private static World after(World world, EmulatedThread thread, long steps) {
        World copy = world.copy();
        if (steps > 0) {
            copy.run().only(new EmulatedThread(copy, thread.id())).maxSteps(steps).go();
        }
        return copy;
    }

    private static boolean isLate(World world, EmulatedThread thread) {
        return world.possibleSteps().stream().anyMatch(s -> s.startsWith("late " + thread.id() + "/"));
    }

    /** What a thread does next and where, such as {@code store Till.open = 1 at shop.Till.open:12}. */
    private static String nextShown(EmulatedThread thread) {
        if (thread.isGone()) {
            return "its end";
        }
        List<String> calls = thread.calls().stream().filter(c -> c.line().isPresent()).map(Call::toString).toList();
        Optional<String> own = calls.stream().filter(c -> !c.startsWith("java.") && !c.startsWith("jdk.") && !c.startsWith("sun."))
                .findFirst();
        return thread.nextStep() + calls.stream().findFirst().map(at -> " at " + at + own.filter(o -> !o.equals(at))
                .map(o -> " from " + o).orElse("")).orElse("");
    }

    private static boolean isAboutTo(EmulatedThread thread, String name, String op) {
        if (thread.isGone()) {
            return false;
        }
        // A step says `store shop.Till@449696.left = 1`. A class of another loader than the program's has that in the race's
        // name only.
        String step = LOADER.matcher(thread.nextStep()).replaceAll("");
        String access = op + " " + LOADER.matcher(name).replaceAll("");
        return step.equals(access) || step.startsWith(access + " ") || step.startsWith(access + ",");
    }

    private static EmulatedThread in(World copy, Race.Access access) {
        return new EmulatedThread(copy, access.thread().id());
    }

    private static String op(Race.Access access) {
        return access.op().name().toLowerCase(Locale.ROOT);
    }
}
