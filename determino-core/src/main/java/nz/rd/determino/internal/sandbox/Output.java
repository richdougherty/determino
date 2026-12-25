package nz.rd.determino.internal.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Nodes.Node;

/**
 * The program's standard output, made the run's output a line at a time. Each line is a step of the thread that
 * wrote its end, so two threads' lines are ordered by the schedule and no real lock is held across a switch. A line
 * left without a newline is emitted when its thread ends (by an exception too) or its process exits, or when the run is
 * stopped with its threads where they are: a deadlock, a limit.
 */
final class Output {
    private final Machine machine;

    Output(Machine machine) {
        this.machine = machine;
    }

    /** The unended lines as the run is stopped, by thread: which of them began first is no part of the schedule. */
    List<String> pending() {
        return partial.entrySet().stream()
                .filter(e -> e.getValue().size() > 0)
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getValue().toString(StandardCharsets.UTF_8))
                .toList();
    }

    private final Map<String, PrintStream> outs = new HashMap<>();

    /** Each thread's line so far, not yet ended by a newline. */
    private final Map<String, ByteArrayOutputStream> partial = new LinkedHashMap<>();

    /** What a thread printed after its last newline, as a line of its own: at its end, or the process's. */
    void endLine(Ctx ctx) {
        ByteArrayOutputStream line = partial.get(ctx.id());
        if (line != null && line.size() > 0 && !machine.engine().over()) {
            String text = line.toString(StandardCharsets.UTF_8);
            line.reset();
            machine.step(ctx, Op.change("print", "stdout"));
            ctx.emit(text);
        }
    }

    /** At an exit: every thread's unended line, as the process's stdout would have it when it closes. */
    void endLines(Ctx ctx) {
        for (ByteArrayOutputStream line : partial.values()) {
            if (line.size() > 0) {
                ctx.emit(line.toString(StandardCharsets.UTF_8));
                line.reset();
            }
        }
    }

    private final Map<Node, Object> outsInside = new HashMap<>();

    /**
     * {@code System.out} as an object of the {@code PrintStream} inside: one to a node, as a process has one, so its
     * monitor is one the program's threads contend for. What is written to it becomes the run's output a line at a
     * time, each line a step of whoever wrote its end.
     */
    Object outInside(Ctx ctx) {
        Node n = machine.world.nodes.node(ctx);
        Object made = outsInside.get(n);
        if (made == null) {
            // Not inside a computeIfAbsent: making one runs the class's initialiser, which is the program's code.
            made = makeOutInside(n);
            outsInside.putIfAbsent(n, made);
            made = outsInside.get(n);
        }
        return made;
    }

    private Object makeOutInside(Node n) {
        OutputStream lines = new OutputStream() {
            private final ByteArrayOutputStream line = new ByteArrayOutputStream();

            @Override
            public void write(int b) {
                if (b == '\n') {
                    String text = line.toString(StandardCharsets.UTF_8);
                    line.reset();
                    Ctx writer = Engine.current();
                    if (writer != null) {
                        machine.step(writer, Op.change("print", "stdout"));
                        writer.emit(text);
                    }
                } else {
                    line.write(b);
                }
            }
        };
        try {
            return Class.forName(Program.SURROGATE.replace('/', '.') + "java.io.PrintStream", true, n.loader)
                    .getConstructor(OutputStream.class, boolean.class)
                    .newInstance(lines, true);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code System.out}, one stream per thread: a line is a step of its own (two threads' lines are ordered by the
     * schedule), and no real lock is shared, so a thread never holds one while it gives up the baton.
     */
    PrintStream out(Ctx ctx) {
        return outs.computeIfAbsent(
                ctx.id(),
                id -> new PrintStream(
                        new OutputStream() {
                            private final ByteArrayOutputStream line =
                                    partial.computeIfAbsent(id, k -> new ByteArrayOutputStream());

                            @Override
                            public void write(int b) {
                                if (b == '\n') {
                                    String text = line.toString(StandardCharsets.UTF_8);
                                    line.reset();
                                    machine.step(ctx, Op.change("print", "stdout"));
                                    ctx.emit(text);
                                } else {
                                    line.write(b);
                                }
                            }
                        },
                        true,
                        StandardCharsets.UTF_8));
    }
}
