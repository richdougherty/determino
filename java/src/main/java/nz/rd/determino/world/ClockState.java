package nz.rd.determino.world;

import java.time.Duration;
import java.time.Instant;

/**
 * The clocks of a machine: the result of {@link Machine#clock}.
 *
 * @param cycles processor cycles since boot
 * @param hertz the processor's frequency
 * @param cyclesPerStep how many cycles one step takes
 * @param monotonic the monotonic clock, which {@code System.nanoTime} reads. Only differences have a meaning
 * @param wallClock the wall clock, which {@code System.currentTimeMillis} reads
 */
public record ClockState(long cycles, long hertz, long cyclesPerStep, Duration monotonic, Instant wallClock) {}
