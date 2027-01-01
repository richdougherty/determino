package nz.rd.determino.world;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * How a run ended.
 *
 * @param reason whether it is at a point, no more steps are possible except perhaps what was held, or it had as many steps as
 *     allowed
 * @param thread the thread that stands at a point
 * @param point which point
 * @param steps the number of steps of the run
 * @param stepsByThread the threads that took steps in the run, each with its count, the busiest first. Steps that are
 *     no thread's (time, the disk, the network) are in {@code steps} only.
 * @param held the threads that reached a point of {@link World.Run#holdAt}, in the order in which they did
 * @param time how far the world's time advanced during the run, on the machine where it advanced furthest
 * @param diagnostics possible reasons why a run reached none of its points, in words: a point names a class, method, field or line
 *     that nothing loaded so far has, or a thread waits for a lock that a held thread has
 */
public record Ended(
        Reason reason,
        Optional<EmulatedThread> thread,
        Optional<Point> point,
        long steps,
        Map<EmulatedThread, Long> stepsByThread,
        List<EmulatedThread> held,
        Duration time,
        List<String> diagnostics) {
    /**
     * {@code REACHED}: a thread stands at a point. {@code IDLE}: nothing else can happen, except perhaps what was held.
     * {@code BLOCKED}: every thread that was to reach a point is blocked by a monitor that a held thread owns. {@code LIMIT}:
     * the step limit was reached. {@code NATIVE_CALL}: a call of Java is over that a test made by hand from a native
     * method ({@link NativeCall#upcall}); {@link Ended#thread} is in that method. {@code TIME}: the time that the run was given
     * ({@link World.Run#maxTime}) is over, while a thread was still running on a machine where steps take time.
     * {@code INTERRUPTED}: the thread of this JVM that ran the world was interrupted, as by a test's time limit. It stays
     * interrupted, and the world can go on.
     */
    public enum Reason { REACHED, IDLE, BLOCKED, LIMIT, NATIVE_CALL, TIME, INTERRUPTED }

    public Ended {
        List<Map.Entry<EmulatedThread, Long>> busiest = new ArrayList<>(stepsByThread.entrySet());
        busiest.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        Map<EmulatedThread, Long> ordered = new LinkedHashMap<>();
        busiest.forEach(e -> ordered.put(e.getKey(), e.getValue()));
        stepsByThread = Collections.unmodifiableMap(ordered);
        held = List.copyOf(held);
        diagnostics = List.copyOf(diagnostics);
    }

    /** The thread that stands at a point. */
    public EmulatedThread at() {
        return thread.orElseThrow(() -> new NotReachedException("no thread came to a point: " + this));
    }

    /** {@link #time} in seconds. */
    public double seconds() {
        return time.toNanos() / 1e9;
    }

    /**
     * The same in words: {@code thread 0/0/1 worker at method(Till.pay) after 120 steps}, or
     * {@code idle after 4100 steps}. A run that reached its step limit says where its steps went and how far time
     * advanced, which shows that a timer thread kept the run alive:
     * {@code limit after 20000 steps: 99% sweeper; 5970 s of the world's time}. The {@link #diagnostics} come last.
     */
    @Override
    public String toString() {
        String where = thread.isPresent()
                ? thread.get() + " at " + point.map(Point::toString).orElse("the end of a call from native code")
                : reason.name().toLowerCase(Locale.ROOT);
        return where + " after " + steps + " steps" + (reason == Reason.LIMIT ? spent() : "")
                + diagnostics.stream().map(h -> "; " + h).collect(Collectors.joining());
    }

    /** Where a run that reached its limit spent its steps, and how far time advanced. */
    private String spent() {
        List<String> most = new ArrayList<>();
        for (Map.Entry<EmulatedThread, Long> e : stepsByThread.entrySet()) {
            if (most.size() < 3) {
                most.add(100 * e.getValue() / Math.max(steps, 1) + "% " + e.getKey().name().orElse(e.getKey().id()));
            }
        }
        String went = "";
        if (seconds() >= 0.001) {
            BigDecimal rounded = new BigDecimal(seconds()).round(new MathContext(6)).stripTrailingZeros();
            went = "; " + rounded.toPlainString() + " s of the world's time";
        }
        return (most.isEmpty() ? "" : ": " + String.join(", ", most)) + went;
    }
}
