package nz.rd.determino.internal.sandbox;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Nodes.Node;

/**
 * The harness's message links between nodes ({@code Cluster}'s and {@code Guest}'s send and receive), and the cuts
 * between hosts that sockets ({@link Net}) obey too. A link is an agent of the engine whose step delivers its oldest
 * message, so a search decides when each message arrives.
 */
public final class Links {
    private final Machine machine;

    Links(Machine machine) {
        this.machine = machine;
    }

    /** The links made so far, by {@code from>to}. */
    private final Map<String, Link> links = new HashMap<>();
    /** The cuts made with {@link #cut}, until healed, by pair of nodes. */
    private final Set<String> cuts = new HashSet<>();
    /** The timed cuts ({@link #cutFor}): when each heals, in virtual nanoseconds. */
    private final Map<String, Long> cutsUntil = new HashMap<>();

    private record Message(String to, int incarnation, String text) {}

    /** One direction between two nodes. Eager: usually a message arrives before anything else happens. */
    private final class Link extends Engine.Internal {
        final String from, to;
        final ArrayDeque<Message> inFlight = new ArrayDeque<>();

        Link(String from, String to) {
            super("link " + from + ">" + to, Engine.Rank.EAGER);
            this.from = from;
            this.to = to;
        }

        @Override
        protected Op pending() {
            return Op.change("deliver to", "inbox of " + to);
        }

        @Override
        protected boolean enabled() {
            return !inFlight.isEmpty() && !cuts.contains(pair(from, to));
        }

        @Override
        protected void step(Engine.Spi e) {
            Message m = inFlight.poll();
            Node target = machine.world.nodes.byName.get(m.to());
            // A message to a life of the node that has ended reaches nobody: its connection went with it.
            if (target != null && target.alive && target.incarnation == m.incarnation()) {
                target.inbox.add(m.text());
            }
        }
    }

    private static String pair(String a, String b) {
        return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
    }

    public void send(Ctx ctx, String to, String text) {
        Node from = machine.world.nodes.node(ctx);
        Node target = machine.world.nodes.nodeNamed(to);
        // The inbox isn't touched until the link steps, but the send declares it: when it is made decides when that can
        // be.
        machine.step(ctx, Op.change("send to", "inbox of " + to));
        links.computeIfAbsent(from.name + ">" + to, k -> {
                    Link l = new Link(from.name, to);
                    machine.engine().add(l);
                    return l;
                })
                .inFlight
                .add(new Message(to, target.incarnation, text));
    }

    /** The next message, or null if {@code timeoutMillis} (0: none) passes first. */
    public String receive(Ctx ctx, long timeoutMillis) {
        Node me = machine.world.nodes.node(ctx);
        if (timeoutMillis > 0) {
            machine.step(ctx, Op.use("read the time", Op.TIME));
        }
        long deadline = timeoutMillis > 0 ? ctx.afterMillis(timeoutMillis) : Engine.NEVER;
        boolean got = ctx.await(
                Time.timed(Op.change("receive from", "inbox of " + me.name), deadline),
                () -> !me.inbox.isEmpty(),
                deadline);
        return got ? me.inbox.poll() : null;
    }

    public void cut(Ctx ctx, String a, String b, boolean cut) {
        machine.step(ctx, Op.change(cut ? "cut the link" : "heal the link", Op.ANYTHING));
        if (cut) {
            cuts.add(pair(a, b));
        } else {
            cuts.remove(pair(a, b));
        }
    }

    /** {@code Guest.cut}: the links between two hosts, by their names or their nodes', cut for {@code millis}. */
    void cutHosts(Ctx ctx, String a, String b, long millis) {
        machine.step(ctx, Op.change("cut the link", Op.ANYTHING));
        long until = ctx.afterMillis(millis);
        for (String x : nodesOn(a)) {
            for (String y : nodesOn(b)) {
                cutsUntil.merge(pair(x, y), until, Math::max);
            }
        }
    }

    /** The names of the nodes on {@code host}, and {@code host} itself: a node's name, or a host with none yet. */
    private Set<String> nodesOn(String host) {
        Set<String> names = new HashSet<>();
        names.add(host);
        for (Node n : machine.world.nodes.byName.values()) {
            if (n.host.equals(host)) {
                names.add(n.name);
            }
        }
        return names;
    }

    /** The link between two nodes cut for {@code millis} of virtual time. */
    void cutFor(Ctx ctx, String a, String b, long millis) {
        machine.step(ctx, Op.change("cut the link", Op.ANYTHING));
        long until = ctx.afterMillis(millis);
        cutsUntil.merge(pair(a, b), until, Math::max);
    }

    /** When a timed cut between two nodes heals, or 0 if there's none now. */
    long healsAt(String a, String b) {
        Long until = cutsUntil.get(pair(a, b));
        return until == null || until <= machine.engine().now() ? 0 : until;
    }

    /** Whether the link between two nodes is cut (a partition). */
    boolean isCut(String a, String b) {
        return cuts.contains(pair(a, b)) || !cutsUntil.isEmpty() && healsAt(a, b) != 0;
    }
}
