import java.util.concurrent.*;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.http.javadsl.*;
import org.apache.pekko.http.javadsl.model.*;
import org.apache.pekko.http.javadsl.server.*;
import org.apache.pekko.stream.Materializer;
import org.apache.pekko.stream.javadsl.*;

/** Streams, and a web server and client made of them. */
public class PekkoHttp extends AllDirectives {
    public static void main(String[] a) throws Exception {
        ActorSystem s = ActorSystem.create("s", com.typesafe.config.ConfigFactory.parseString("pekko.loglevel = OFF").withFallback(com.typesafe.config.ConfigFactory.load()));
        System.out.println(Source.range(1, 100).filter(x -> x % 3 == 0).mapAsync(4, x -> CompletableFuture.supplyAsync(() -> x * 2)).grouped(10).map(l -> l.stream().mapToInt(i -> i).sum()).runWith(Sink.seq(), s).toCompletableFuture().get());
        PekkoHttp p = new PekkoHttp();
        Route r = p.concat(p.path(PathMatchers.segment("hello").slash(PathMatchers.segment()), n -> p.get(() -> p.complete("hello " + n))), p.path("up", () -> p.post(() -> p.entity(org.apache.pekko.http.javadsl.unmarshalling.Unmarshaller.entityToString(), t -> p.complete(t.toUpperCase())))));
        ServerBinding b = Http.get(s).newServerAt("127.0.0.1", 0).bind(r).toCompletableFuture().get();
        String at = "http://127.0.0.1:" + b.localAddress().getPort();
        for (HttpRequest q : new HttpRequest[] {HttpRequest.GET(at + "/hello/ann"), HttpRequest.POST(at + "/up").withEntity("small"), HttpRequest.GET(at + "/none")}) {
            HttpResponse x = Http.get(s).singleRequest(q).toCompletableFuture().get();
            System.out.println(x.status().intValue() + " " + x.entity().toStrict(3000, Materializer.matFromSystem(s)).toCompletableFuture().get().getData().utf8String());
        }
        b.unbind().toCompletableFuture().get();
        s.terminate(); s.getWhenTerminated().toCompletableFuture().get();
        System.exit(0);
    }
}
