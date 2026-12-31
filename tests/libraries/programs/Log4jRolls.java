import java.nio.file.*;
import org.apache.logging.log4j.*;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.*;

/** Log4j read from XML, its loggers on a ring, files rolled by size and packed. */
public class Log4jRolls {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("log4j");
        Files.writeString(d.resolve("c.xml"), """
                <Configuration status="OFF"><Appenders><RollingFile name="F" fileName="DIR/a.log" filePattern="DIR/a-%i.log.gz">
                <PatternLayout pattern="%level %c{1} %X{who} %m%n"/><Policies><SizeBasedTriggeringPolicy size="2000"/></Policies><DefaultRolloverStrategy max="3"/></RollingFile></Appenders>
                <Loggers><AsyncRoot level="info"><AppenderRef ref="F"/></AsyncRoot></Loggers></Configuration>""".replace("DIR", d.toString().replace('\\', '/')));
        LoggerContext c = Configurator.initialize("x", null, d.resolve("c.xml").toUri());
        Logger l = LogManager.getLogger("x.Y");
        ThreadContext.put("who", "ann");
        for (int i = 0; i < 300; i++) l.info("line {}", i);
        l.debug("not this");
        c.stop();
        try (var s = Files.list(d)) { s.map(x -> x.getFileName().toString()).sorted().forEach(System.out::println); }
        System.out.println(Files.readAllLines(d.resolve("a.log")).getLast());
    }
}
