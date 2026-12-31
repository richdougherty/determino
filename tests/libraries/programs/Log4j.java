import org.apache.logging.log4j.*; import org.apache.logging.log4j.core.config.Configurator; import org.apache.logging.log4j.core.config.builder.api.*;
public class Log4j {
    public static void main(String[] a) {
        ConfigurationBuilder<?> b = ConfigurationBuilderFactory.newConfigurationBuilder(); b.setStatusLevel(Level.ERROR);
        b.add(b.newAppender("out", "Console").add(b.newLayout("PatternLayout").addAttribute("pattern", "%p %c{1} %m%n"))); b.add(b.newRootLogger(Level.INFO).add(b.newAppenderRef("out")));
        Configurator.initialize(b.build(false)); Logger l = LogManager.getLogger("a.b.C"); l.info("hello {}", 1); l.debug("no"); l.error("bad {}", () -> "lazy"); LogManager.shutdown(); System.out.println("over");
    }
}
