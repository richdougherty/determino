package nz.rd.determino.internal.sandbox;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.internal.scope.Scope;

/**
 * How {@code java.util.logging} starts in a process of the run: put off until something looks, while the program sees it
 * started when a JVM starts it.
 *
 * <p>{@code System.getLogger} starts it on a JVM, and it is some 900 steps on objects no other thread has yet, for as little as
 * an unused logger in a library's static field. With the JDK's own configuration, what else can be told of that start is a
 * short list, which is kept as of the first {@code getLogger}, in one step:
 *
 * <ul>
 *   <li>the system properties and the file it is configured from: later changes don't count;
 *   <li>what the thread did before happens before what others do with logging after;
 *   <li>its shutdown hook: its place among the hooks, and its thread's id;
 *   <li>the loggers' names, which {@code LogManager} lists.
 * </ul>
 *
 * A message below the default level is dropped as a started logger would. The rest starts it for real: a message to log,
 * any use of {@code java.util.logging}, and the process's end if its hook could be seen to run. Then the start
 * is one step with nothing in it a place to switch, as in a JDK class's static initialiser.
 *
 * <p>Not seen, then: a thread that runs in the middle of the start (it would find a lock held), a disk fault in it,
 * and which thread's names its objects get. Where the program's own code may run in it (a manager, a configuration class or
 * file of the program's, a changed {@code logging.properties}), or {@code java.util.logging} is itself under test, it is
 * started at once and stepped like any other code.
 */
final class LoggingStart {
    private enum State {
        /** Put off: the program is to see it started. */
        PENDING,
        STARTING,
        STARTED,
        /** At once, by the program's thread, stepped. */
        STEPPED
    }

    private static final List<String> OWN_CONFIGURATION =
            List.of("java.util.logging.manager", "java.util.logging.config.class", "java.util.logging.config.file");

    private static final byte[] DEFAULT = Jul.DEFAULT_CONFIGURATION.getBytes(StandardCharsets.UTF_8);

    private final Machine machine;
    private final Nodes.Node node;
    private final String key;
    private State state;
    /** {@code java.home} as it was. */
    private String home;

    private final List<Jul.Deferred> deferred = new ArrayList<>();
    /** Where its hook goes among the process's, and its thread's id: 0 until a logger is put off. */
    private int hookAt;

    private long hookThread;
    /** Who has been ordered with the start by a step of its own. */
    private final List<Ctx> users = new ArrayList<>();

    private LoggingStart(Machine machine, Nodes.Node node) {
        this.machine = machine;
        this.node = node;
        this.key = "java.util.logging of " + node.name;
        Properties p = node.propertiesNow();
        home = p.getProperty("java.home");
        boolean own = SystemProperties.flag(SystemProperties.INTERNAL_STEPPED_LOGGING_START, false)
                || home == null
                || OWN_CONFIGURATION.stream().anyMatch(k -> p.getProperty(k) != null)
                || machine.program.rewriting.surrogates().stream()
                        .anyMatch(s -> Scope.parse(s).matchesClass("java.util.logging.LogManager"))
                || !machine.world.disks.absentOrHolds(node.diskHost, file(), DEFAULT);
        state = own ? State.STEPPED : State.PENDING;
        if (!own) {
            machine.world.disks.provideIfAbsent(node.diskHost, file(), DEFAULT);
        }
    }

    private static Nodes.Node process(Machine m, Ctx c) {
        Nodes.Node n = m.world.nodes.node(c);
        return n.process != null ? n.process : n;
    }

    /** The calling process's, from its first use of logging on. */
    static LoggingStart of(Machine m, Ctx c) {
        Nodes.Node n = process(m, c);
        if (n.logging == null) {
            n.logging = new LoggingStart(m, n);
        }
        return n.logging;
    }

    private String file() {
        return Disks.norm(home + "/conf/logging.properties");
    }

    private void step(Ctx c, Op op) {
        if (machine.initialising(c)) {
            machine.engine().unseen(op);
        } else {
            machine.step(c, op);
        }
    }

    /** {@code System.getLogger}: whether the logger is put off. */
    boolean defer(Ctx c, Jul.Deferred logger) {
        if (state != State.PENDING) {
            return false;
        }
        machine.drain(c);
        step(c, Op.change("get a logger", key));
        if (state != State.PENDING) {
            return false; // Started by another thread, at that step.
        }
        machine.compiler.barrier(c);
        machine.acquire(c, this);
        machine.release(c, this);
        machine.release(c, logger);
        if (hookThread == 0) {
            hookAt = node.hooks.size();
            hookThread = machine.threads.reserveId(c);
        }
        deferred.add(logger);
        return true;
    }

    /** Whether {@code logger} is still put off, with the default level: a read of its level. */
    boolean pending(Ctx c, Jul.Deferred logger) {
        if (state != State.PENDING) {
            return false;
        }
        step(c, Op.use("read a logger's level", key));
        machine.compiler.loadBarrier(c);
        machine.acquire(c, logger);
        return state == State.PENDING;
    }

    /** On the way into {@code LogManager.ensureLogManagerInitialized()}: whether it is the start, and unstepped. */
    boolean enter(Ctx c) {
        if (state == State.STARTED && !users.contains(c)) {
            users.add(c);
            step(c, Op.use("use logging", key)); // Which could have been before the start, and so the start itself.
        }
        if (state == State.PENDING) {
            machine.drain(c);
            step(c, Op.change("start logging", key));
        }
        machine.acquire(c, this);
        if (state != State.PENDING) {
            return false;
        }
        state = State.STARTING;
        users.add(c);
        machine.compiler.barrier(c);
        machine.classInit.clinit(c, 1, null);
        restore = machine.world.disks.substitute(node.diskHost, file(), DEFAULT);
        return true;
    }

    private Runnable restore;

    /** After the start {@link #enter} said was unstepped: the loggers put off are made too, in the order they were asked for. */
    void entered(Ctx c) {
        try {
            for (Jul.Deferred d : deferred) {
                d.make();
            }
            deferred.clear();
        } finally {
            restore.run();
            state = State.STARTED;
            machine.classInit.clinit(c, -1, null);
            if (hookThread == 0) {
                machine.release(c, this); // Started by this thread, not one before it that put it off.
            }
        }
    }

    /** A system property, as the start reads it. */
    String property(String name) {
        if (state == State.PENDING || state == State.STARTING) {
            if (OWN_CONFIGURATION.contains(name)) {
                return null;
            }
            if (name.equals("java.home")) {
                return home;
            }
        }
        return SystemRt.propertyNow(name, null);
    }

    /** {@code LogManager} registers its shutdown hook: whether it goes where it would have been. */
    boolean addShutdownHook(Thread hook) {
        if (hookThread == 0) {
            return false;
        }
        machine.threads.setId(hook, hookThread);
        node.hooks.add(Math.min(hookAt, node.hooks.size()), hook);
        return true;
    }

    /** The process's hook at {@code index} is taken out. */
    void hookRemoved(int index) {
        if (index < hookAt) {
            hookAt--;
        }
    }

    /**
     * The process is about to run its shutdown hooks. One put off runs too if anything is left to see it: another hook,
     * or another thread, whose messages it may cut off.
     */
    void beforeHooks(Ctx c, boolean othersLeft) {
        if (state == State.PENDING && !deferred.isEmpty() && (othersLeft || !node.hooks.isEmpty())) {
            deferred.get(0).start();
        }
    }
}
