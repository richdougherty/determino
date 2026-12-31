import java.time.Duration;
import java.util.concurrent.*;
import org.apache.pekko.actor.*;
import org.apache.pekko.pattern.Patterns;

public class Pekko {
    static class Counter extends AbstractActor {
        int n;
        @Override public Receive createReceive() {
            return receiveBuilder().match(Integer.class, i -> n += i).matchEquals("fail", x -> { throw new IllegalStateException("no"); }).matchEquals("get", x -> getSender().tell(n, getSelf())).build();
        }
        @Override public void postRestart(Throwable t) { n = 1000; }
    }

    public static void main(String[] a) throws Exception {
        ActorSystem s = ActorSystem.create("s", com.typesafe.config.ConfigFactory.parseString("pekko.loglevel = OFF\npekko.stdout-loglevel = OFF").withFallback(com.typesafe.config.ConfigFactory.load()));
        ActorRef c = s.actorOf(Props.create(Counter.class, Counter::new), "counter");
        for (int i = 1; i <= 100; i++) c.tell(i, ActorRef.noSender());
        System.out.println(Patterns.ask(c, "get", Duration.ofSeconds(60)).toCompletableFuture().get());
        c.tell("fail", ActorRef.noSender());
        c.tell(5, ActorRef.noSender());
        System.out.println(Patterns.ask(c, "get", Duration.ofSeconds(60)).toCompletableFuture().get());
        s.scheduler().scheduleOnce(Duration.ofMillis(50), c, 7, s.dispatcher(), ActorRef.noSender());
        Thread.sleep(500);
        System.out.println(Patterns.ask(c, "get", Duration.ofSeconds(60)).toCompletableFuture().get());
        s.terminate();
        s.getWhenTerminated().toCompletableFuture().get();
        System.out.println(c.path());
    }
}
