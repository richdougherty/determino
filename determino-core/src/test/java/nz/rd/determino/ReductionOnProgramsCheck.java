package nz.rd.determino;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.BiFunction;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;

/**
 * Needed departures against plain search on compiled programs: monitors, wait and notify, the JDK's locks and
 * map inside, nodes that crash. Where the toys of {@code ReductionCampaign} test the rule, this tests whether the
 * Java layer's steps say what they touch: an access nobody declared shows as a lost outcome. Also replays every
 * schedule found, strictly: the same outcome, or the run isn't determined by its schedule.
 *
 * <p>A {@code main}, not a test: minutes. {@code java -cp target/classes:target/test-classes:... nz.rd.determino.ReductionOnProgramsCheck [maxPlainRuns]}
 */
final class ReductionOnProgramsCheck {
    private ReductionOnProgramsCheck() {}

    private static final String[] JUC = {"java.util.concurrent.locks.*", "java.util.concurrent.CountDownLatch", "java.util.concurrent.Semaphore"};
    private static final String[] MAP = {"java.util.concurrent.locks.*", "java.util.concurrent.ConcurrentHashMap", "java.util.concurrent.ThreadLocalRandom"};

    /** A search and a strict replay, over a scenario or a cluster. */
    private record Subject(BiFunction<Integer, Object[], SearchResult> explore, java.util.function.Function<Schedule, Outcome> replay) {}

    public static void main(String[] args) throws Exception {
        int cap = args.length > 0 ? Integer.parseInt(args[0]) : 12_000;
        Map<String, Subject> subjects = new LinkedHashMap<>();
        Object noArgs = new String[0];
        for (Class<?> c : new Class<?>[] {examples.SyncCounter.class, examples.PingPong.class, examples.Deadlock.class, examples.MessagePassing.class,
                examples.StoreBuffering.class, examples.VolatileStoreBuffering.class, examples.TimedWait.class,
                examples.DoubleCheckedLocking.class}) {
            add(subjects, c.getSimpleName(), Scenario.of(c, "main", noArgs));
            add(subjects, c.getSimpleName() + " TSO", Scenario.of(c, "main", noArgs).memoryModel(MemoryModel.X86_64));
        }
        add(subjects, "MessagePassing JMM", Scenario.of(examples.MessagePassing.class, "main", noArgs).memoryModel(MemoryModel.JMM));
        for (Class<?> c : new Class<?>[] {examples.juc.LockCounter.class, examples.juc.Latches.class, examples.juc.ConditionBuffer.class,
                examples.juc.SemaphoreLimit.class, examples.juc.LockOrdering.class}) {
            for (Object bug : c.getClasses()[0].getEnumConstants()) {
                add(subjects, c.getSimpleName() + " " + bug, Scenario.of(c, "scenario", bug.toString()).treat(Treatment.UNDER_TEST, JUC));
            }
        }
        for (String bug : new String[] {"NONE", "GET_THEN_PUT"}) {
            add(subjects, "MapCounting " + bug, Scenario.of(examples.juc.MapCounting.class, "scenario", bug).treat(Treatment.UNDER_TEST, MAP));
        }
        for (String s : new String[] {"drivenCallback", "drivenLinking"}) {
            for (String bug : new String[] {"NONE", "LOST_CALLBACK"}) {
                add(subjects, "promise " + s + " " + bug, Scenario.of(examples.promise.Scenarios.class, s, bug));
            }
        }
        String counter = "examples.nodes.Counter";
        for (String mode : new String[] {"sync", "nosync"}) {
            Cluster cl = Cluster.of(examples.nodes.Counter.class).node("svc", counter, "serve", mode);
            Cluster.Harness crash = h -> {
                h.start("svc");
                h.send("svc", "inc");
                String ack = h.receive();
                h.powerOff("svc");
                h.start("svc");
                h.send("svc", "ready?");
                h.receive();
                h.emit(ack + ", then " + h.call("svc", counter, "status"));
            };
            subjects.put("node " + mode + ", crash and restart", new Subject((b, o) -> cl.explore(b, (Reduction) o[0], crash), null));
            Cluster.Harness partition = h -> {
                h.start("svc");
                h.also("chaos", k -> {
                    k.cut("harness", "svc");
                    k.sleep(Duration.ofMillis(200));
                    k.heal("harness", "svc");
                });
                h.send("svc", "inc");
                String ack = h.receive(Duration.ofMillis(100));
                h.emit(ack == null ? "timed out" : ack);
            };
            subjects.put("node " + mode + ", partition", new Subject((b, o) -> cl.explore(b, (Reduction) o[0], partition), null));
        }

        int lost = 0, undetermined = 0;
        for (Map.Entry<String, Subject> e : subjects.entrySet()) {
            for (int bound = 1; bound <= 2; bound++) {
                SearchResult plain, needed;
                try {
                    plain = e.getValue().explore.apply(bound, new Object[] {Reduction.NONE, cap});
                    if (!plain.complete()) {
                        System.out.printf("%-34s bound %d: more than %d plain runs, skipped%n", e.getKey(), bound, cap);
                        break;
                    }
                    needed = e.getValue().explore.apply(bound, new Object[] {Reduction.NEEDED_DEPARTURES, Integer.MAX_VALUE});
                } catch (Throwable t) {
                    System.out.printf("%-34s bound %d: %s%n", e.getKey(), bound, t);
                    break;
                }
                TreeSet<String> missing = new TreeSet<>(plain.outcomes().keySet());
                missing.removeAll(needed.outcomes().keySet());
                TreeSet<String> more = new TreeSet<>(needed.outcomes().keySet());
                more.removeAll(plain.outcomes().keySet());
                List<String> wrong = new ArrayList<>();
                if (e.getValue().replay != null) {
                    for (Map.Entry<String, Schedule> o : plain.schedules().entrySet()) {
                        String again = e.getValue().replay.apply(o.getValue()).label();
                        if (!again.equals(o.getKey())) {
                            wrong.add(o.getKey() + " replays as " + again);
                        }
                    }
                }
                System.out.printf("%-34s bound %d: %d outcomes, plain %d runs, needed %d (%.1fx)%s%s%s%n", e.getKey(), bound, plain.outcomes().size(),
                        plain.runs(), needed.runs(), plain.runs() / (double) needed.runs(), missing.isEmpty() ? "" : " LOST " + missing,
                        more.isEmpty() ? "" : " EXTRA " + more, wrong.isEmpty() ? "" : " REPLAY " + wrong);
                for (String m : missing) {
                    System.out.println("    " + m + " by " + plain.schedules().get(m));
                }
                lost += missing.isEmpty() && more.isEmpty() ? 0 : 1;
                undetermined += wrong.size();
            }
        }
        System.out.println("differ in " + lost + "; schedules that don't replay: " + undetermined);
        System.exit(0);
    }

    private static void add(Map<String, Subject> subjects, String name, Scenario s) {
        subjects.put(name, new Subject((b, o) -> s.explore(b, (Reduction) o[0], (Integer) o[1]), s::replay));
    }
}
