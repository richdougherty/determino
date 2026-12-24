package nz.rd.determino.internal.sandbox;

import java.util.HashMap;
import java.util.Map;

/**
 * The world a run's nodes live in, outside their JVMs: the nodes themselves, the harness's links between them, the
 * network and the hosts' disks, and the counters that name what the world makes the same way in every run. Each part
 * holds the machine; the world only groups them, as a first step towards a module of its own.
 */
public final class World {
    /** The run's nodes: booting them, which thread is on which, and how they end. */
    public final Nodes nodes;
    /** The harness's message links between nodes, and the cuts between hosts. */
    public final Links links;
    /** Sockets: connections between nodes, engine-side. */
    final Net net;
    /** {@code java.nio.channels.Pipe}s. */
    final Pipes pipes;
    /** Each host's disk: files its nodes share, which outlive them. */
    public final Disks disks;

    /** Names the run made addresses for, by address: what a reverse lookup answers. */
    final Map<String, String> hostNames = new HashMap<>();
    /** The run's selectors so far: their names, the same in every run. */
    int nextSelector;
    /** The run's temporary files so far: their names, the same in every run. */
    int nextTemp;

    World(Machine machine) {
        this.nodes = new Nodes(machine);
        this.links = new Links(machine);
        this.net = new Net(machine);
        this.pipes = new Pipes(machine);
        this.disks = new Disks(machine);
    }
}
