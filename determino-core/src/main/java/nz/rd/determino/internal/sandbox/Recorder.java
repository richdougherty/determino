package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.Recording;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * What a run records for people to read: the events of a trace ({@code Sandbox.recording}) and the notes
 * ({@code Guest.note}), and the thread reports written as snapshots while a run lasts. Nothing here takes a step,
 * makes a choice or runs the program's code, so a recorded run is the run it would have been.
 */
public final class Recorder {
    private final Machine machine;

    Recorder(Machine machine) {
        this.machine = machine;
    }

    /** Where recorded events go: a {@link Recording}'s, as the scenario's options give it. */
    public interface Sink {
        void add(
                long nanos,
                long choice,
                String thread,
                String source,
                String format,
                Object[] args,
                List<String> stack);
    }
    /** Objects named in what was recorded, by identity: {@code SimpleName#n}, numbered by first appearance. */
    private final Map<Object, String> recordedNames = new IdentityHashMap<>();

    private final Map<String, Integer> nameCounts = new HashMap<>();

    boolean recording() {
        return machine.config.recording().notes() != null
                || machine.config.recording().sink() != null;
    }

    /**
     * Records an event, at this moment of the run, for the recording thread: to the trace and the notes, whichever the
     * scenario has. Arguments are made safe to render ({@link #renderable}); nothing here takes a step, decides or runs
     * the program's code, so a recorded run is the run it would have been.
     */
    void record(Ctx ctx, String source, String format, Object[] args, boolean withStack) {
        if (!recording()) {
            return;
        }
        Object[] safe = new Object[args == null ? 0 : args.length];
        for (int i = 0; i < safe.length; i++) {
            safe[i] = renderable(args[i]);
        }
        List<String> stack = new ArrayList<>();
        if (withStack) {
            for (StackTraceElement e : machine.threads.stackTrace(ctx, machine.threads.currentThread(ctx))) {
                if (!e.getClassName().equals("java.lang.Thread")) {
                    stack.add(e.toString());
                }
            }
        }
        MachineConfig.RecordingConfig to = machine.config.recording();
        if (to.sink() != null) {
            to.sink()
                    .add(
                            ctx.now(),
                            machine.engine().choices(),
                            ctx.name(),
                            source,
                            format == null ? "null" : format,
                            safe,
                            stack);
        }
        if (to.notes() != null) {
            StringBuilder b = new StringBuilder(GuestRt.format(format == null ? "null" : format, safe));
            for (String frame : stack) {
                b.append("\n    at ").append(frame);
            }
            to.notes().accept(String.format("%d ms %s [%s] %s", ctx.now() / 1_000_000, ctx.name(), source, b));
        }
    }

    /**
     * A value that renders the same on any thread and in every run: immutable JDK values as they are, enums by name,
     * classes by name, any other object by a name stable within the run ({@code SimpleName#n}), never by its own
     * {@code toString}, which is the program's code.
     */
    String renderable(Object o) {
        if (o == null) {
            return "null";
        }
        if (o instanceof String
                || o instanceof Number && Program.definedName(o.getClass()).startsWith("java.lang.")
                || o instanceof Boolean
                || o instanceof Character) {
            return o.toString();
        }
        if (o instanceof Enum<?> e) {
            return e.name();
        }
        if (o instanceof Class<?> c) {
            return c.getName(); // A copy of a JDK class by the JDK's name (Program.isCopy).
        }
        return recordedNames.computeIfAbsent(o, k -> {
            String n = k.getClass().getName();
            int lambda = n.indexOf("$$Lambda");
            String simple = lambda >= 0
                    ? n.substring(0, lambda + "$$Lambda".length())
                    : n; // Not its address: each run's differs.
            simple = simple.substring(simple.lastIndexOf('.') + 1);
            String inner = simple.substring(simple.lastIndexOf('$') + 1);
            if (lambda < 0 && !inner.isEmpty() && !Character.isDigit(inner.charAt(0))) {
                simple = inner;
            }
            return simple + "#" + nameCounts.merge(simple, 1, Integer::sum);
        });
    }

    /**
     * Writes a report of the run's threads ({@link Threads#threadReport}) to {@code file} every {@code every} of real time
     * while the run lasts, replacing it each time, and appends each one's time to {@code file.log}. No file is written once
     * the run is over.
     */
    public void startSnapshots(Ctx main, Path file, Duration every) {
        Engine.Spi engine = main.engine();
        long start = System.nanoTime();
        CountDownLatch over = new CountDownLatch(1);
        Thread t = new Thread(
                () -> {
                    Path log = file.resolveSibling(file.getFileName() + ".log");
                    Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                    try {
                        Files.writeString(log, "");
                        while (!over.await(Math.max(1, every.toMillis()), TimeUnit.MILLISECONDS)) {
                            String report = null;
                            for (int tries = 0; report == null && tries < 5 && !engine.over(); tries++) {
                                try {
                                    report = machine.threads.threadReport(main, null);
                                } catch (RuntimeException e) {
                                    // A run's thread changed what the report read: again.
                                }
                            }
                            if (report == null) {
                                continue;
                            }
                            String when = "wall " + (System.nanoTime() - start) / 1_000_000 + " ms, virtual "
                                    + engine.now() / 1_000_000 + " ms";
                            try {
                                Files.writeString(tmp, when + "\n" + report);
                                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                                Files.writeString(log, when + "\n", StandardOpenOption.APPEND);
                            } catch (IOException e) {
                                // Windows doesn't replace a file that someone is reading: the next one may do.
                            }
                        }
                    } catch (InterruptedException | IOException e) {
                        // The snapshots stop; the run goes on.
                    }
                },
                "determino-snapshots");
        t.setDaemon(true);
        t.start();
        engine.whenOver(clean -> {
            over.countDown();
            try {
                t.join(5_000); // The file it is writing; not for ever, on a disk that hangs.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
