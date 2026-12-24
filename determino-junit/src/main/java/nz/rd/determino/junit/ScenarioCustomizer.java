package nz.rd.determino.junit;

import nz.rd.determino.Scenario;

/**
 * Changes the {@link Scenario} a {@link DeterminoTest} runs, for any option the annotations don't have: named by
 * {@link DeterminoSettings#customizers} or {@link DeterminoTest#customizers}, made with its no-argument constructor (on
 * the host, once per test), and given the scenario the annotations describe.
 *
 * <pre>{@code
 * public class Lossy implements ScenarioCustomizer {
 *     public Scenario customize(Scenario s) {
 *         return s.datagrams(0.1, 0.05).networkLatency(Duration.ZERO, Duration.ofMillis(30));
 *     }
 * }
 *
 * @DeterminoSettings(customizers = Lossy.class)
 * class GossipTest { ... }
 * }</pre>
 */
@FunctionalInterface
public interface ScenarioCustomizer {
    /** {@code scenario} with this customizer's options: a new scenario (scenarios are immutable). */
    Scenario customize(Scenario scenario);
}
