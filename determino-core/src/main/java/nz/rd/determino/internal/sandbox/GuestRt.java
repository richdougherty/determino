package nz.rd.determino.internal.sandbox;

import java.util.List;
import nz.rd.determino.Sandbox;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * The run's side of {@link nz.rd.determino.Guest}, for programs written against it: the rewriter sends its calls
 * here. Hosts are nodes of the network that share their process's memory and disk ({@code Machine.setHost}).
 */
public final class GuestRt {
    private GuestRt() {}

    private static Ctx ctx() {
        Ctx c = Engine.current();
        if (c == null) {
            throw new IllegalStateException(
                    "Guest used on thread \"" + Thread.currentThread().getName() + "\", which no run controls");
        }
        return c;
    }

    public static void setHost(String host) {
        Ctx c = ctx();
        Machine.of(c).world.nodes.setHost(c, host);
    }

    public static String host() {
        Ctx c = ctx();
        return Machine.of(c).world.nodes.node(c).host;
    }

    public static String node() {
        Ctx c = ctx();
        return Machine.of(c).world.nodes.node(c).name;
    }

    public static void send(String to, String message) {
        Ctx c = ctx();
        Machine.of(c).world.links.send(c, to, message);
    }

    public static String receive() {
        Ctx c = ctx();
        return Machine.of(c).world.links.receive(c, 0);
    }

    public static String receive(java.time.Duration timeout) {
        Ctx c = ctx();
        return Machine.of(c).world.links.receive(c, timeout.toMillis());
    }

    public static void diskWrite(String path, String data) {
        Ctx c = ctx();
        Machine.of(c).world.disks.writeText(c, path, data);
    }

    public static void diskSync(String path) {
        Ctx c = ctx();
        Machine.of(c).world.disks.sync(c, path);
    }

    public static String diskRead(String path) {
        Ctx c = ctx();
        return Machine.of(c).world.disks.readText(c, path);
    }

    /** A yes/no outcome for the oracle: yes with {@code probability} under a random one, never under the usual. */
    public static boolean chance(String what, double probability) {
        Ctx c = ctx();
        return c.choose(what, List.of("no", "yes"), probability) == 1;
    }

    public static void cut(String hostA, String hostB, java.time.Duration time) {
        Ctx c = ctx();
        Machine.of(c).world.links.cutHosts(c, hostA, hostB, time.toMillis());
    }

    public static int kill(String host) {
        Ctx c = ctx();
        return Machine.of(c).world.nodes.crashHost(c, host, null);
    }

    public static int powerOff(String host, String dataDir) {
        Ctx c = ctx();
        return Machine.of(c).world.nodes.crashHost(c, host, java.util.Objects.requireNonNull(dataDir, "dataDir: kill(host) leaves the files as they are"));
    }

    /** The handler for the scenario's fault points, the process's (its hosts share it). */
    public static void onFaultPoint(java.util.function.BiConsumer<String, Object> handler) {
        Ctx c = ctx();
        Machine.of(c).faults.handlers.put(Machine.of(c).world.nodes.node(c).loader, handler);
    }

    /** Reached a fault point: the process's handler, if it has one, unless this thread is already in it. */
    public static void faultPoint(String point, Object self) {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        java.util.function.BiConsumer<String, Object> handler = m.faults.handlers.get(m.world.nodes.node(c).loader);
        if (handler == null || !m.faults.inHandler.add(c)) {
            return;
        }
        try {
            handler.accept(point, self);
        } finally {
            m.faults.inHandler.remove(c);
        }
    }

    // Notes: to the scenario's recording ({@code Scenario.recording}), if it has one. They take no steps, so recording
    // doesn't change the run; and cost nothing without one.

    public static void note(String format, Object... args) {
        noteFrom("note", format, args);
    }

    public static void noteFrom(String source, String format, Object... args) {
        Ctx c = ctx();
        Machine.of(c).recorder.record(c, source, format, args, false);
    }

    public static void noteStack(String format, Object... args) {
        Ctx c = ctx();
        Machine.of(c).recorder.record(c, "note", format, args, true);
    }

    /** Every thread of the run, where it is now: a thread dump at a moment of the program's choosing. */
    public static void noteThreads(String label) {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        if (m.recorder.recording()) {
            m.recorder.record(c, "threads", "{}\n{}", new Object[] {label, m.threads.threadReport(c)}, false);
        }
    }

    public static boolean recording() {
        Ctx c = ctx();
        return Machine.of(c).recorder.recording();
    }

    public static long stepOrder() {
        Ctx c = ctx();
        return Machine.of(c).memory.stepOrder();
    }

    /** A probed method's entry ({@link Sandbox#probe}): the method, its receiver (null if none) and the stack. */
    public static void probe(String method, Object self) {
        Ctx c = Engine.current();
        if (c == null || !(c.engine().service(Machine.class) instanceof Machine m) || !m.recorder.recording()) {
            return;
        }
        m.recorder.record(
                c,
                "probe",
                self == null ? "{}" : "{} on {}",
                self == null ? new Object[] {method} : new Object[] {method, self},
                true);
    }

    /** The notes' format: each {@code {}} the next argument. */
    static String format(String format, Object... args) {
        StringBuilder b = new StringBuilder();
        int i = 0;
        int at = 0;
        for (int brace; (brace = format.indexOf("{}", at)) >= 0; at = brace + 2) {
            b.append(format, at, brace).append(args != null && i < args.length ? String.valueOf(args[i++]) : "{}");
        }
        return b.append(format.substring(at)).toString();
    }
}
