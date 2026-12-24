package nz.rd.determino.run;

import java.util.List;

/**
 * A point in a run where the oracle chooses. There are two kinds:
 * <ul>
 *   <li>{@link Next}: which agent takes the next step.
 *   <li>{@link Resolve}: how the step being taken turns out (which write a read sees, whether an allocation fails,
 *       how long a message takes).
 * </ul>
 * An <em>agent</em> is anything that takes steps of its own: each thread, and parts of the simulated machine such as
 * a thread's store buffer, a network link or the clock. A <em>step</em> is one action of an agent that others could
 * see or affect: a field read or write, a lock, a park, a store reaching memory, the clock moving on.
 *
 * <p>In both kinds, option 0 is the usual one. Any other option is a <em>departure</em>, and a run is described by
 * its departures ({@link Schedule}).
 */
public sealed interface Choice {
    Key key();

    int size();

    /**
     * Where in a run a choice is, in terms that survive changes elsewhere in the schedule: the agent, how
     * many steps it had taken, and (for a resolve) which choice of that step. For a {@link Next}, the agent is the
     * one that stepped last ("after step 7 of t.0.1, who goes?").
     */
    record Key(String agent, long step, int ordinal) {
        @Override
        public String toString() {
            return agent + "#" + step + (ordinal < 0 ? "" : "." + ordinal);
        }
    }

    /** An agent that could step now, or a thread that waits to, and the step it is about to take. */
    interface View {
        /** What names it in a schedule: the same in every run. */
        String id();

        /** Its name for people: a thread's own name. */
        String name();

        /** Whether it is a thread of the program's, and not a part of the machine (a store buffer, a link, the clock). */
        boolean isThread();

        /** Whether it took the last step. */
        boolean current();

        /** What the step does, without what it does it to: {@code read}, {@code lock}, {@code print}. */
        String what();

        /** Where in the code the step is, as {@code Class.method:line}; null for a step that is nowhere in the program's. */
        String site();

        /** The whole step, for people: what it does, to what, and where. */
        String step();

        /**
         * For a thread about to take a machine agent's step in its place (a thread draining its own store buffer), that
         * agent's id; else null.
         */
        String instead();

        /**
         * The stack of the real thread the agent runs on, innermost first (the engine's own frames included), for a
         * script that needs to know where a thread is. Taken when asked. Empty for an agent with no code (the clock), and once the run is over.
         */
        StackTraceElement[] stack();
    }

    /**
     * Which agent takes the next step.
     *
     * @param enabled the agents that can step, in the usual order: first the parts of the machine that go ahead of
     *     threads (a store buffer, so that a store reaches memory at once), then the running thread, then the other
     *     threads, and last those that go only when no thread can (the clock)
     * @param blocked the threads that can't step now, each with the step it waits to take
     */
    record Next(Key key, List<View> enabled, List<View> blocked) implements Choice {
        @Override
        public int size() {
            return enabled.size();
        }
    }

    /**
     * How the step being taken turns out: one of {@code options}, asked for by {@code agent} about {@code what}.
     *
     * @param departProbability the chance a random oracle should give anything but option 0
     * @param weights null, for the others equally likely when it does; else each option's relative weight, which a
     *     random oracle samples from ({@code departProbability} then says what the weights do)
     */
    record Resolve(
            Key key, String agent, String what, List<String> options, double departProbability, List<Double> weights)
            implements Choice {
        public Resolve {
            if (weights != null && weights.size() != options.size()) {
                throw new IllegalArgumentException("weights " + weights + " for options " + options);
            }
        }

        /** The chance of anything but option 0 under the given weights. */
        public static double departure(List<Double> weights) {
            double sum = 0;
            for (double w : weights) {
                if (w < 0 || Double.isNaN(w)) {
                    throw new IllegalArgumentException("weight " + w + " in " + weights);
                }
                sum += w;
            }
            if (sum <= 0) {
                throw new IllegalArgumentException("weights " + weights + " sum to nothing");
            }
            return 1 - weights.get(0) / sum;
        }

        @Override
        public int size() {
            return options.size();
        }

        /** What a random oracle picks: as the weights say, or the others equally when it departs. */
        int sample(java.util.random.RandomGenerator r) {
            if (weights == null) {
                return r.nextDouble() < departProbability ? 1 + r.nextInt(size() - 1) : 0;
            }
            double sum = 0;
            for (double w : weights) {
                sum += w;
            }
            double x = r.nextDouble() * sum;
            for (int i = 0; i < size(); i++) {
                x -= weights.get(i);
                if (x < 0 && weights.get(i) > 0) {
                    return i;
                }
            }
            for (int i = size() - 1; ; i--) { // Rounding at the top: the last option with any weight.
                if (weights.get(i) > 0) {
                    return i;
                }
            }
        }
    }
}
