package nz.rd.determino.run;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.internal.engine.Engine;

/** {@link Oracle#surw}. */
final class Surw implements Oracle, Engine.Listener {
    private final SplittableRandom r;
    private final Oracle.Profile profile;
    /** Each agent's interesting steps left, by the profile (sorted: a seed is a schedule). */
    private final TreeMap<String, Long> left;

    private final Set<String> seen = new HashSet<>();
    /** Agents that came to an interesting step out of turn, waiting for the drawn one's. */
    private final Set<String> waiting = new HashSet<>();

    private String drawn;

    Surw(long seed, Oracle.Profile profile) {
        this.r = new SplittableRandom(seed);
        this.profile = profile;
        this.left = new TreeMap<>(profile.counts);
    }

    /** Its own steps left and those of its descendants not yet seen. */
    private long weight(String id) {
        long w = left.getOrDefault(id, 0L);
        String prefix = id + ".";
        for (Map.Entry<String, Long> e :
                left.subMap(prefix, prefix + Character.MAX_VALUE).entrySet()) {
            if (!seen.contains(e.getKey())) {
                w += e.getValue();
            }
        }
        return w;
    }

    private void see(String id) {
        if (!seen.add(id)) {
            return;
        }
        if (drawn != null && id.startsWith(drawn + ".")) { // The drawn agent's step may be its new descendant's.
            long child = weight(id);
            seen.remove(id);
            long parent = weight(drawn);
            seen.add(id);
            if (parent > 0 && r.nextLong(parent) < child) {
                drawn = id;
            }
        }
    }

    @Override
    public int next(Choice.Next c) {
        for (Choice.View v : c.enabled()) {
            see(v.id());
        }
        for (Choice.View v : c.blocked()) {
            see(v.id());
        }
        while (true) {
            List<Integer> open = new ArrayList<>();
            for (int i = 0; i < c.size(); i++) {
                if (!waiting.contains(c.enabled().get(i).id())) {
                    open.add(i);
                }
            }
            if (open.isEmpty()) { // Everyone waits for an agent that can't step: draw again.
                waiting.clear();
                drawn = null;
                continue;
            }
            int i = open.get(r.nextInt(open.size()));
            Choice.View v = c.enabled().get(i);
            if (!profile.interesting(AgentView.of(v).op())) {
                return i;
            }
            left.merge(v.id(), 1L, (a, b) -> a == 0 ? 1 : a); // Not foreseen: it has this one at least.
            if (drawn == null) {
                long total = 0;
                for (int j : open) {
                    total += weight(c.enabled().get(j).id());
                }
                long x = r.nextLong(total);
                for (int j : open) {
                    x -= weight(c.enabled().get(j).id());
                    if (x < 0) {
                        drawn = c.enabled().get(j).id();
                        break;
                    }
                }
            }
            if (v.id().equals(drawn)) {
                return i;
            }
            waiting.add(v.id());
        }
    }

    @Override
    public void onStep(Choice.View agent) {
        see(agent.id());
        if (profile.interesting(
                AgentView.of(agent).op())) { // Taken: whoever's turn it was, the next interesting step is drawn afresh.
            left.computeIfPresent(agent.id(), (k, n) -> Math.max(0, n - 1));
            waiting.clear();
            drawn = null;
        }
    }

    @Override
    public int resolve(Choice.Resolve c) {
        return c.sample(r);
    }
}
