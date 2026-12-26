import java.util.logging.ConsoleHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/** The JDK's logging. */
public class Logs {
    static class Kept extends Handler {
        @Override
        public void publish(LogRecord r) {
            System.out.println(r.getSourceClassName() + " " + r.getSourceMethodName() + " " + r.getLevel() + " "
                + new SimpleFormatter().formatMessage(r) + " " + r.getLoggerName() + " " + r.getThrown());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {
            System.out.println("closed");
        }
    }

    public static void main(String[] args) {
        Logger log = Logger.getLogger("a.b");
        System.out.println(log.getParent().getName().isEmpty() + " " + log.getLevel() + " " + log.isLoggable(Level.FINE));
        log.addHandler(new Kept());
        log.setUseParentHandlers(false);
        log.info("begins");
        log.fine("not shown");
        log.log(Level.WARNING, "with {0} and {1}", new Object[] {1, "two"});
        log.log(Level.SEVERE, "thrown", new IllegalStateException("why"));
        Logger.getLogger("a").setLevel(Level.ALL);
        log.finest(() -> "made when it is needed");
        Logger other = Logger.getLogger("c");
        other.setUseParentHandlers(false);
        ConsoleHandler console = new ConsoleHandler();
        console.setFormatter(new Formatter() {
            @Override
            public String format(LogRecord r) {
                return r.getLevel().getLocalizedName() + ": " + formatMessage(r) + "\n";
            }
        });
        other.addHandler(console);
        other.warning("to the console");
        System.getLogger("d").log(System.Logger.Level.DEBUG, "not shown");
        LogManager.getLogManager().getLogger("a.b").info("the same one");
    }
}
