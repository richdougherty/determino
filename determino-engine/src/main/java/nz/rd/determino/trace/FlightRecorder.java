package nz.rd.determino.trace;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A flight recorder for a real JVM (no sandbox): an in-memory ring of {@link TraceEvent}s, cheap
 * enough to leave on while you look for a race. A console log formats and writes every line as
 * it happens, which can shift the timing enough to hide the race; this stores the format string and
 * the arguments, and renders nothing until you {@link #snapshot()} it. Dump it when the condition
 * you look for turns up:
 *
 * <pre>{@code
 * FlightRecorder rec = FlightRecorder.global();
 * rec.captureReactor();                        // Reactor / Reactor Netty debug logs, into the ring
 * rec.captureJul("org.eclipse.jetty", Level.FINE);
 * ...
 * rec.record("app", "cancel t={}", t);         // your own events
 * rec.recordStack("spy", "close() on {}", ch); // with the caller's stack
 * ...
 * if (failed) rec.snapshot().matching(channelId).dump(Path.of("failure.log"));
 * }</pre>
 *
 * <p>Inside a sandbox, use {@code Guest.note} and the sandbox's own recording instead: it records
 * on the host side without changing the run, and in virtual time (see {@code Scenario.recording}).
 * Arguments are kept as they are and rendered at dump time, so pass immutable values (or strings)
 * for anything that changes.
 */
public final class FlightRecorder {
    private final int mask;
    private final AtomicReferenceArray<TraceEvent> ring;
    private final AtomicLong next = new AtomicLong();
    private final long t0 = System.nanoTime();
    private volatile boolean on = true;

    /** A recorder keeping the last {@code capacity} events (rounded up to a power of two). */
    public FlightRecorder(int capacity) {
        int size = Integer.highestOneBit(Math.max(2, capacity - 1)) << 1;
        this.mask = size - 1;
        this.ring = new AtomicReferenceArray<>(size);
    }

    /** One recorder for the whole JVM: what the capture methods and most callers use. */
    public static FlightRecorder global() {
        return Global.RECORDER;
    }

    /** Made on first use: the ring of a million events isn't allocated by merely loading the class. */
    private static final class Global {
        static final FlightRecorder RECORDER = new FlightRecorder(1 << 20);
    }

    public void on(boolean on) {
        this.on = on;
    }

    public boolean isOn() {
        return on;
    }

    public void record(String source, String format, Object... args) {
        if (on) {
            put(source, format, args, List.of());
        }
    }

    /** Records with the calling thread's stack (cheap enough for rare events such as a close). */
    public void recordStack(String source, String format, Object... args) {
        if (on) {
            put(source, format, args, stack(new Throwable().getStackTrace(), 1, 40));
        }
    }

    private void put(String source, String format, Object[] args, List<String> stack) {
        long s = next.getAndIncrement();
        ring.set(
                (int) (s & mask),
                new TraceEvent(
                        s, System.nanoTime() - t0, -1, Thread.currentThread().getName(), source, format, args == null ? null : java.util.Arrays.asList(args), stack));
    }

    /** The events still in the ring, oldest first. */
    public Trace snapshot() {
        long end = next.get();
        List<TraceEvent> out = new ArrayList<>();
        for (long s = Math.max(0, end - ring.length()); s < end; s++) {
            TraceEvent e = ring.get((int) (s & mask));
            if (e != null && e.seq() == s) {
                out.add(e);
            }
        }
        return new Trace(out);
    }

    /** Forgets everything recorded so far. */
    public void clear() {
        for (int i = 0; i < ring.length(); i++) {
            ring.set(i, null);
        }
    }

    static List<String> stack(StackTraceElement[] frames, int skip, int max) {
        List<String> out = new ArrayList<>();
        for (int i = skip; i < frames.length && out.size() < max; i++) {
            out.add(frames[i].toString());
        }
        return out;
    }

    // ---- capture: route libraries' logging into the ring ----

    /** A parameter's place in a java.util.logging message. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d{1,4})}");
    /** The loggers captured: java.util.logging holds a logger weakly, and one collected loses its handler and level. */
    private final Set<Logger> captured = ConcurrentHashMap.newKeySet();

    /**
     * Routes a {@code java.util.logging} logger (and its children) into the ring from {@code level}
     * up, instead of its usual handlers. Returns the handler, to remove later if wanted
     * ({@code Logger.getLogger(loggerName).removeHandler(handler)}).
     */
    public Handler captureJul(String loggerName, Level level) {
        Logger logger = Logger.getLogger(loggerName);
        captured.add(logger);
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (on && isLoggable(r)) {
                    Object[] params = r.getParameters();
                    String msg = r.getMessage() == null ? "" : r.getMessage();
                    if (params != null && params.length > 0) {
                        // JUL's {0}-style placeholders become ours, and the parameters go in the order they name.
                        List<Object> named = new ArrayList<>();
                        StringBuilder ours = new StringBuilder();
                        Matcher m = PLACEHOLDER.matcher(msg);
                        while (m.find()) {
                            int i = Integer.parseInt(m.group(1));
                            boolean given = i < params.length;
                            if (given) {
                                named.add(params[i]);
                            }
                            m.appendReplacement(ours, given ? "{}" : Matcher.quoteReplacement(m.group()));
                        }
                        msg = m.appendTail(ours).toString();
                        params = named.isEmpty() ? params : named.toArray();
                    }
                    put(
                            r.getLoggerName(),
                            msg + (r.getThrown() == null ? "" : "  [" + r.getThrown() + "]"),
                            params,
                            List.of());
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        h.setLevel(level);
        logger.setLevel(level);
        logger.setUseParentHandlers(false);
        logger.addHandler(h);
        return h;
    }

    /**
     * Routes reactor-core's loggers (so Reactor Netty's too) into the ring at DEBUG, through
     * {@code reactor.util.Loggers.useCustomLoggers}. Call it before the code under test creates its
     * loggers (they are cached per class). Reactor must be on the class path of
     * {@code loader}; nothing here depends on it at compile time.
     */
    public void captureReactor(ClassLoader loader) {
        try {
            Class<?> loggerType = Class.forName("reactor.util.Logger", true, loader);
            Class<?> loggers = Class.forName("reactor.util.Loggers", true, loader);
            Function<String, Object> factory = name -> Proxy.newProxyInstance(
                    loader, new Class<?>[] {loggerType}, new ReactorLogger(name.substring(name.lastIndexOf('.') + 1)));
            loggers.getMethod("useCustomLoggers", Function.class).invoke(null, factory);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("reactor-core isn't usable from " + loader, e);
        }
    }

    public void captureReactor() {
        captureReactor(Thread.currentThread().getContextClassLoader());
    }

    /** reactor.util.Logger: trace off; debug and up into the ring. */
    private final class ReactorLogger implements InvocationHandler {
        private final String name;

        ReactorLogger(String name) {
            this.name = name;
        }

        @Override
        public Object invoke(Object proxy, Method m, Object[] a) {
            String n = m.getName();
            switch (n) {
                case "getName":
                    return name;
                case "isTraceEnabled":
                    return false;
                case "isDebugEnabled", "isInfoEnabled", "isWarnEnabled", "isErrorEnabled":
                    return on;
                case "toString":
                    return "FlightRecorder logger " + name;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == a[0];
                case "trace":
                    return null;
                case "debug", "info", "warn", "error":
                    if (!on || a == null || a.length == 0) {
                        return null;
                    }
                    String format = String.valueOf(a[0]);
                    if (a.length == 2 && a[1] instanceof Throwable t) {
                        put(name, format + "  [" + t + "]", null, List.of());
                    } else if (a.length == 2 && a[1] instanceof Object[] args) {
                        put(name, format, args.clone(), List.of());
                    } else {
                        put(name, format, a.length > 1 ? Arrays.copyOfRange(a, 1, a.length) : null, List.of());
                    }
                    return null;
                default:
                    // default methods such as infoOrDebug: let them call back into the ones above
                    if (m.isDefault()) {
                        try {
                            return InvocationHandler.invokeDefault(proxy, m, a);
                        } catch (Throwable t) {
                            throw new IllegalStateException(t);
                        }
                    }
                    return null;
            }
        }
    }
}
