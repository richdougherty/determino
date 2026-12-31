import org.slf4j.*; import ch.qos.logback.classic.*; import ch.qos.logback.classic.spi.ILoggingEvent; import ch.qos.logback.classic.encoder.PatternLayoutEncoder; import ch.qos.logback.core.ConsoleAppender;
public class Logback {
    public static void main(String[] a) {
        LoggerContext c = (LoggerContext) LoggerFactory.getILoggerFactory(); c.reset();
        PatternLayoutEncoder e = new PatternLayoutEncoder(); e.setContext(c); e.setPattern("%-5level %logger{10} [%thread] %X{k} %msg%n%nopex"); e.start();
        ConsoleAppender<ILoggingEvent> to = new ConsoleAppender<>(); to.setContext(c); to.setEncoder(e); to.start();
        ch.qos.logback.classic.Logger r = c.getLogger("ROOT"); r.setLevel(Level.INFO); r.addAppender(to);
        org.slf4j.Logger l = LoggerFactory.getLogger("some.where.Deep"); MDC.put("k", "v"); l.info("hello {} and {}", 1, "two"); l.debug("not this"); l.warn("bad", new IllegalStateException("x")); System.out.println(l.isDebugEnabled());
    }
}
