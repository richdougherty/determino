package examples;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * What a program can tell of when {@code java.util.logging} started: {@code System.getLogger} starts it on a JVM, and a run
 * puts it off while keeping up the appearance.
 */
public class LoggerStart {
    static class Lib {
        static final System.Logger LOG = System.getLogger("lib");
        static volatile int x;
    }

    static class Bare {
        static volatile int x;
    }

    /** A logger in a static field, never used. */
    public static int unused() {
        return Lib.x;
    }

    public static int noLogger() {
        return Bare.x;
    }

    /** Used only for messages below the default level. */
    public static String belowTheLevel() {
        Lib.LOG.log(System.Logger.Level.DEBUG, "no");
        Lib.LOG.log(System.Logger.Level.TRACE, () -> {
            throw new AssertionError("built for nothing");
        });
        StringBuilder s = new StringBuilder(Lib.LOG.getName());
        for (System.Logger.Level l : System.Logger.Level.values()) {
            s.append(Lib.LOG.isLoggable(l) ? " +" : " -").append(l);
        }
        return s.toString();
    }

    private static final String FORMAT = "java.util.logging.SimpleFormatter.format";

    public static void messages() {
        System.setProperty(FORMAT, "%2$s %3$s %4$s %5$s%6$s%n");
        System.Logger log = System.getLogger("app");
        log.log(System.Logger.Level.INFO, "hello {0}", "world");
        log.log(System.Logger.Level.DEBUG, "dropped");
        log.log(System.Logger.Level.ERROR, () -> "supplied");
        Logger.getLogger("other").warning("directly");
    }

    /** Settings made between {@code getLogger} and the first message: a started logger doesn't look at them. */
    public static void changedAfterwards() throws IOException {
        System.setProperty(FORMAT, "%4$s %5$s%n");
        System.Logger log = System.getLogger("app");
        Path conf = Path.of(System.getProperty("java.home"), "conf", "logging.properties");
        System.out.println(Files.exists(conf));
        Files.writeString(conf, "handlers =\n.level = OFF\n");
        System.setProperty("java.util.logging.config.file", "/none");
        System.setProperty("java.util.logging.manager", Manager.class.getName());
        System.setProperty("java.home", "/elsewhere");
        log.log(System.Logger.Level.WARNING, "as it was");
        System.out.println(LogManager.getLogManager().getClass().getSimpleName() + " " + Files.readString(conf)
                + System.getProperty("java.util.logging.config.file") + " " + System.getProperty("java.home"));
    }

    /** As above, before {@code getLogger}: the settings count. */
    public static void changedBefore() throws IOException {
        System.setProperty(FORMAT, "%4$s %5$s%n");
        Path conf = Path.of(System.getProperty("java.home"), "conf", "logging.properties");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "handlers = java.util.logging.ConsoleHandler\n.level = SEVERE\n");
        System.Logger log = System.getLogger("app");
        log.log(System.Logger.Level.WARNING, "too low");
        log.log(System.Logger.Level.ERROR, "high enough");
    }

    public static class Manager extends LogManager {
        public Manager() {
            System.out.println("the program's manager");
        }
    }

    public static void ownManager() {
        System.setProperty("java.util.logging.manager", Manager.class.getName());
        System.getLogger("app");
        System.out.println("after getLogger");
    }

    public static List<String> names() {
        System.getLogger("b.c");
        System.Logger a = System.getLogger("a");
        System.getLogger("b.c");
        List<String> names = Collections.list(LogManager.getLogManager().getLoggerNames());
        Collections.sort(names);
        return names;
    }

    /** What {@code java.util.logging} sets shows in a logger asked for before it was used. */
    public static String levels() {
        System.Logger log = System.getLogger("app.part");
        boolean before = log.isLoggable(System.Logger.Level.DEBUG);
        Logger app = Logger.getLogger("app");
        app.setLevel(Level.ALL);
        StringBuilder seen = new StringBuilder();
        app.addHandler(new Handler() {
            @Override
            public void publish(LogRecord r) {
                seen.append(r.getLoggerName()).append(' ').append(r.getMessage()).append(' ').append(r.getSourceMethodName());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        app.setUseParentHandlers(false);
        log.log(System.Logger.Level.DEBUG, "fine");
        return before + " " + log.isLoggable(System.Logger.Level.DEBUG) + " " + seen;
    }

    /** The ids of threads made before and after, and what order the hooks start in. */
    public static String threads() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> hook("first")));
        long before = new Thread(() -> {}).threadId();
        System.Logger log = System.getLogger("app");
        long after = new Thread(() -> {}).threadId();
        Thread removed = new Thread(() -> hook("removed"));
        Runtime.getRuntime().addShutdownHook(removed);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> hook("last")));
        Runtime.getRuntime().removeShutdownHook(removed);
        return before + " " + after;
    }

    private static void hook(String name) {
        StringBuilder s = new StringBuilder();
        Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().startsWith("Logging"))
                .forEach(t -> s.append(' ').append(t.getName()).append(' ').append(t.threadId()));
        System.out.println(name + " hook" + (s.isEmpty() ? "" : " with" + s));
    }

    /** A message from a shutdown hook may come after logging's own hook has closed the handlers. */
    public static void messageFromAHook() {
        System.setProperty(FORMAT, "%5$s%n");
        System.Logger log = System.getLogger("app");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> log.log(System.Logger.Level.INFO, "bye")));
    }

    /** The same from a daemon thread, and no hook of the program's. */
    public static void messageFromADaemon() {
        System.setProperty(FORMAT, "%5$s%n");
        System.Logger log = System.getLogger("app");
        Thread t = new Thread(() -> log.log(System.Logger.Level.INFO, "bye"));
        t.setDaemon(true);
        t.start();
    }

    static int data;
    static System.Logger shared;

    /** Getting a logger orders what came before it with what others do after getting one. */
    public static String ordersThoseWhoGetOne() throws InterruptedException {
        Thread t = new Thread(() -> {
            data = 1;
            shared = System.getLogger("a");
        });
        t.start();
        System.getLogger("b");
        boolean got = shared != null;
        System.getLogger("c");
        String r = got ? "got " + data : "not yet";
        t.join();
        return r;
    }

    /** Two threads start it, one by getting a logger, one by {@code java.util.logging} itself. */
    public static String twoStarters() throws InterruptedException {
        Thread t = new Thread(() -> Logger.getLogger("t").setLevel(Level.FINE));
        t.start();
        System.Logger log = System.getLogger("t");
        String r = "debug " + log.isLoggable(System.Logger.Level.DEBUG);
        t.join();
        return r + " then " + log.isLoggable(System.Logger.Level.DEBUG);
    }

    static Logger kept;

    /** Whether a logger is there as another thread makes it: they meet only in the map that the logging keeps them in. */
    public static String lookedUpAsItIsMade() throws InterruptedException {
        LogManager logs = LogManager.getLogManager();
        logs.getLogger("");
        Thread t = new Thread(() -> kept = Logger.getLogger("t"));
        t.start();
        String r = logs.getLogger("t") == null ? "not there" : "there";
        t.join();
        return r;
    }

    static long other;

    /** Which of two threads' records is numbered first: they meet only in the counter that numbers them. */
    public static String recordsNumbered() throws InterruptedException {
        long before = new LogRecord(Level.INFO, "before").getSequenceNumber();
        Thread t = new Thread(() -> other = new LogRecord(Level.INFO, "t").getSequenceNumber());
        t.start();
        long own = new LogRecord(Level.INFO, "main").getSequenceNumber();
        t.join();
        return (own - before) + ", " + (other - before);
    }
}
