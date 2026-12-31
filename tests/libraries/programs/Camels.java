import java.nio.file.*;
import java.util.concurrent.*;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;

/** Routes: a folder that is watched, a choice, a queue between threads, a timer. */
public class Camels {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("camel");
        BlockingQueue<String> got = new LinkedBlockingQueue<>();
        try (DefaultCamelContext c = new DefaultCamelContext()) {
            c.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("file:" + d.resolve("in").toString().replace('\\', '/') + "?initialDelay=0&delay=50&sortBy=file:name").choice().when(bodyAs(String.class).contains("big")).to("seda:big").otherwise().to("file:" + d.resolve("out").toString().replace('\\', '/')).to("seda:small");
                    from("seda:big").process(e -> got.add("big " + e.getIn().getHeader("CamelFileName")));
                    from("seda:small").process(e -> got.add("small " + e.getIn().getHeader("CamelFileName")));
                    from("timer:t?period=20&repeatCount=3&includeMetadata=true").setBody(simple("tick ${exchangeProperty.CamelTimerCounter}")).to("seda:ticks");
                    from("seda:ticks").aggregate(constant(true), (o, n) -> { if (o != null) n.getIn().setBody(o.getIn().getBody() + "," + n.getIn().getBody()); return n; }).completionSize(3).process(e -> got.add("" + e.getIn().getBody()));
                }
            });
            c.start();
            System.out.println(got.take());
            Files.writeString(d.resolve("in/a.txt"), "a big one"); System.out.println(got.take());
            Files.writeString(d.resolve("in/b.txt"), "small"); System.out.println(got.take());
            System.out.println(Files.readString(d.resolve("out/b.txt")));
        }
        System.exit(0);
    }
}
