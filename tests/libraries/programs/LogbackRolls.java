import ch.qos.logback.classic.*;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.*;
import ch.qos.logback.core.util.FileSize;
import java.nio.file.*;
import org.slf4j.LoggerFactory;

/** A log that is rolled by size, the old ones packed. */
public class LogbackRolls {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("logback");
        LoggerContext c = (LoggerContext) LoggerFactory.getILoggerFactory(); c.reset();
        RollingFileAppender<ILoggingEvent> f = new RollingFileAppender<>(); f.setContext(c); f.setFile(d.resolve("a.log").toString());
        FixedWindowRollingPolicy p = new FixedWindowRollingPolicy(); p.setContext(c); p.setParent(f); p.setFileNamePattern(d.resolve("a.%i.log.gz").toString()); p.setMinIndex(1); p.setMaxIndex(3); p.start();
        SizeBasedTriggeringPolicy<ILoggingEvent> t = new SizeBasedTriggeringPolicy<>(); t.setContext(c); t.setMaxFileSize(new FileSize(2000)); t.setCheckIncrement(ch.qos.logback.core.util.Duration.buildByMilliseconds(0)); t.start();
        PatternLayoutEncoder e = new PatternLayoutEncoder(); e.setContext(c); e.setPattern("%level %logger{0} %msg%n"); e.start();
        f.setRollingPolicy(p); f.setTriggeringPolicy(t); f.setEncoder(e); f.start();
        Logger l = c.getLogger("x.Y"); l.addAppender(f); l.setAdditive(false);
        for (int i = 0; i < 300; i++) l.info("line {}", i);
        c.stop();
        try (var s = Files.list(d)) { s.map(x -> x.getFileName().toString()).sorted().forEach(System.out::println); }
        System.out.println(Files.readAllLines(d.resolve("a.log")).getLast());
        try (var in = new java.util.zip.GZIPInputStream(Files.newInputStream(d.resolve("a.1.log.gz")))) { System.out.println(new String(in.readAllBytes()).startsWith("INFO Y line ")); }
    }
}
