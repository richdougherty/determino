package determino.replace.java.util.logging;

import java.util.ResourceBundle;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import nz.rd.determino.internal.sandbox.Jul;

/**
 * {@code System.getLogger}, in a run: a {@code System.Logger} over the process's own {@code java.util.logging} logger
 * of that name, as the JDK's own finder gives one over the JVM's ({@code sun.util.logging.internal.LoggingProviderImpl}).
 */
public final class DeterminoLogging {
    private DeterminoLogging() {}

    public static System.Logger systemLogger(String name) {
        return systemLogger(name, null);
    }

    public static System.Logger systemLogger(String name, ResourceBundle bundle) {
        if (name != null) {
            Lazy lazy = new Lazy(name, bundle);
            if (Jul.defer(lazy)) {
                return lazy;
            }
        }
        return new Adapter(Logger.getLogger(name), bundle);
    }

    private static Level level(System.Logger.Level level) {
        return switch (level) {
            case ALL -> Level.ALL;
            case TRACE -> Level.FINER;
            case DEBUG -> Level.FINE;
            case INFO -> Level.INFO;
            case WARNING -> Level.WARNING;
            case ERROR -> Level.SEVERE;
            case OFF -> Level.OFF;
        };
    }

    private record Adapter(Logger logger, ResourceBundle bundle) implements System.Logger {
        @Override
        public String getName() {
            return logger.getName();
        }

        @Override
        public boolean isLoggable(System.Logger.Level level) {
            return logger.isLoggable(level(level));
        }

        @Override
        public void log(System.Logger.Level level, ResourceBundle rb, String msg, Throwable thrown) {
            logger.logrb(level(level), rb != null ? rb : bundle, msg, thrown);
        }

        @Override
        public void log(System.Logger.Level level, ResourceBundle rb, String format, Object... params) {
            logger.logrb(level(level), rb != null ? rb : bundle, format, params);
        }

        @Override
        public void log(System.Logger.Level level, Supplier<String> msgSupplier) {
            if (isLoggable(level)) {
                logger.log(level(level), msgSupplier.get());
            }
        }

        @Override
        public void log(System.Logger.Level level, Supplier<String> msgSupplier, Throwable thrown) {
            if (isLoggable(level)) {
                logger.log(level(level), msgSupplier.get(), thrown);
            }
        }
    }

    /**
     * A logger whose {@code java.util.logging} one is made when that starts, put off until something looks ({@code
     * LoggingStart}): until then it has the default level.
     */
    private static final class Lazy implements System.Logger, Jul.Deferred {
        private final String name;
        private final ResourceBundle bundle;
        private Adapter made;

        Lazy(String name, ResourceBundle bundle) {
            this.name = name;
            this.bundle = bundle;
        }

        @Override
        public void make() {
            made = new Adapter(Logger.getLogger(name), bundle);
        }

        @Override
        public void start() {
            LogManager.getLogManager();
        }

        private Adapter made() {
            Adapter a = made;
            if (a == null) {
                start();
                a = made;
            }
            if (a == null) {
                a = new Adapter(Logger.getLogger(name), bundle); // Made, but not seen by this thread: the same logger.
            }
            return a;
        }

        private static boolean byDefault(System.Logger.Level level) {
            return level.getSeverity() >= System.Logger.Level.INFO.getSeverity();
        }

        private boolean dropped(System.Logger.Level level) {
            return !byDefault(level) && Jul.pending(this);
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean isLoggable(System.Logger.Level level) {
            return Jul.pending(this) ? byDefault(level) : made().isLoggable(level);
        }

        @Override
        public void log(System.Logger.Level level, ResourceBundle rb, String msg, Throwable thrown) {
            if (!dropped(level)) {
                made().log(level, rb, msg, thrown);
            }
        }

        @Override
        public void log(System.Logger.Level level, ResourceBundle rb, String format, Object... params) {
            if (!dropped(level)) {
                made().log(level, rb, format, params);
            }
        }

        @Override
        public void log(System.Logger.Level level, Supplier<String> msgSupplier) {
            if (!dropped(level)) {
                made().log(level, msgSupplier);
            }
        }

        @Override
        public void log(System.Logger.Level level, Supplier<String> msgSupplier, Throwable thrown) {
            if (!dropped(level)) {
                made().log(level, msgSupplier, thrown);
            }
        }
    }
}
