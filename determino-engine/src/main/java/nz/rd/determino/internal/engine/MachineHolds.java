package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Schedule;

/**
 * Which of the machine's agents are held back now ({@link Engine.Hold}), and the record of it that the run's schedule
 * keeps ({@link Schedule.Hold}), so that a replay holds them as the run did. Asked only of an agent that could step
 * but for a hold. Its answers are the run's hold's, or, in a replay, the schedule's stretches: either way the same
 * at every choice the agent could step at, which is all a run can tell.
 *
 * <p>A stretch opens at the first choice at which the agent is asked about and held, and closes at the first after
 * that at which it is asked about and not held. Asked about between choices (a thread's step can ask whether the
 * machine is idle), the choice is the next one, whose key ({@link Choice.Key}: the agent that stepped last, and its
 * steps) holds from just after the last choice to it.
 */
final class MachineHolds {
    /** The run's hold, or null for none. */
    private final Engine.Hold hold;
    /** The choice the run is at, or next comes to. */
    private final Supplier<Choice.Key> at;
    /** The replayed schedule's stretches, by where they open and where they close. */
    private final Map<Choice.Key, List<Schedule.Hold>> opening = new HashMap<>();
    private final Map<Choice.Key, List<Schedule.Hold>> closing = new HashMap<>();
    /** The replayed stretches open now, by agent. */
    private final Map<String, Schedule.Hold> replaying = new HashMap<>();
    /** The choice the replayed stretches were last brought up to. */
    private Choice.Key seen;

    /** The stretches so far, in the order they opened; and of those still open, where each is in the list, by agent. */
    private final List<Schedule.Hold> record = new ArrayList<>();
    private final Map<String, Integer> open = new HashMap<>();

    MachineHolds(Engine.Hold hold, List<Schedule.Hold> replayed, Supplier<Choice.Key> at) {
        this.hold = hold;
        this.at = at;
        for (Schedule.Hold h : replayed) {
            opening.computeIfAbsent(h.from(), k -> new ArrayList<>()).add(h);
            if (h.to() != null) {
                closing.computeIfAbsent(h.to(), k -> new ArrayList<>()).add(h);
            }
        }
    }

    /** Whether {@code agent}, which could step but for a hold, is held. */
    boolean held(Engine.Agent agent) {
        Choice.Key k = at.get();
        if (!k.equals(seen)) {
            seen = k;
            for (Schedule.Hold h : closing.getOrDefault(k, List.of())) {
                replaying.remove(h.agent(), h);
            }
            for (Schedule.Hold h : opening.getOrDefault(k, List.of())) {
                replaying.put(h.agent(), h);
            }
        }
        String why = hold == null ? null : hold.held(agent.name, agent.pending());
        if (why == null && replaying.containsKey(agent.id)) {
            why = replaying.get(agent.id).description();
            why = why == null ? "the schedule holds it" : why;
        }
        Integer i = open.get(agent.id);
        if (why != null && i == null) {
            open.put(agent.id, record.size());
            record.add(new Schedule.Hold(agent.id, k, null, why));
        } else if (why == null && i != null) {
            open.remove(agent.id);
            Schedule.Hold h = record.get(i);
            record.set(i, new Schedule.Hold(h.agent(), h.from(), k, h.description()));
        }
        return why != null;
    }

    /** The stretches of the run so far, those still open open to the end. */
    List<Schedule.Hold> record() {
        return List.copyOf(record);
    }
}
