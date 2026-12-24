package determino.replace.sun.util.logging;

/**
 * The JDK's own logger, for its classes inside ({@code HttpURLConnection}'s client): over the process's
 * {@code java.util.logging}, where the JDK's would log to the host JVM's.
 */
public class PlatformLogger {
    /** The levels, by the JDK's names. */
    public enum Level {
        ALL(System.Logger.Level.ALL),
        FINEST(System.Logger.Level.TRACE),
        FINER(System.Logger.Level.TRACE),
        FINE(System.Logger.Level.DEBUG),
        CONFIG(System.Logger.Level.DEBUG),
        INFO(System.Logger.Level.INFO),
        WARNING(System.Logger.Level.WARNING),
        SEVERE(System.Logger.Level.ERROR),
        OFF(System.Logger.Level.OFF);

        final System.Logger.Level system;

        Level(System.Logger.Level system) {
            this.system = system;
        }
    }

    private final System.Logger logger;

    private PlatformLogger(System.Logger logger) {
        this.logger = logger;
    }

    public static PlatformLogger getLogger(String name) {
        return new PlatformLogger(System.getLogger(name));
    }

    public String getName() {
        return logger.getName();
    }

    public boolean isLoggable(Level level) {
        return logger.isLoggable(level.system);
    }

    public boolean isEnabled() {
        return logger.isLoggable(System.Logger.Level.ERROR);
    }

    public void severe(String msg) {
        logger.log(Level.SEVERE.system, msg);
    }

    public void severe(String msg, Throwable t) {
        logger.log(Level.SEVERE.system, msg, t);
    }

    public void severe(String msg, Object... params) {
        logger.log(Level.SEVERE.system, msg, params);
    }

    public void warning(String msg) {
        logger.log(Level.WARNING.system, msg);
    }

    public void warning(String msg, Throwable t) {
        logger.log(Level.WARNING.system, msg, t);
    }

    public void warning(String msg, Object... params) {
        logger.log(Level.WARNING.system, msg, params);
    }

    public void info(String msg) {
        logger.log(Level.INFO.system, msg);
    }

    public void info(String msg, Throwable t) {
        logger.log(Level.INFO.system, msg, t);
    }

    public void info(String msg, Object... params) {
        logger.log(Level.INFO.system, msg, params);
    }

    public void config(String msg) {
        logger.log(Level.CONFIG.system, msg);
    }

    public void config(String msg, Throwable t) {
        logger.log(Level.CONFIG.system, msg, t);
    }

    public void config(String msg, Object... params) {
        logger.log(Level.CONFIG.system, msg, params);
    }

    public void fine(String msg) {
        logger.log(Level.FINE.system, msg);
    }

    public void fine(String msg, Throwable t) {
        logger.log(Level.FINE.system, msg, t);
    }

    public void fine(String msg, Object... params) {
        logger.log(Level.FINE.system, msg, params);
    }

    public void finer(String msg) {
        logger.log(Level.FINER.system, msg);
    }

    public void finer(String msg, Throwable t) {
        logger.log(Level.FINER.system, msg, t);
    }

    public void finer(String msg, Object... params) {
        logger.log(Level.FINER.system, msg, params);
    }

    public void finest(String msg) {
        logger.log(Level.FINEST.system, msg);
    }

    public void finest(String msg, Throwable t) {
        logger.log(Level.FINEST.system, msg, t);
    }

    public void finest(String msg, Object... params) {
        logger.log(Level.FINEST.system, msg, params);
    }
}
