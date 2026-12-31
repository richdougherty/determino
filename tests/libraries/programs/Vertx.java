import io.vertx.core.*; import io.vertx.core.buffer.Buffer; import java.util.concurrent.*;
public class Vertx {
    public static void main(String[] a) throws Exception {
        io.vertx.core.Vertx v = io.vertx.core.Vertx.vertx(new VertxOptions().setEventLoopPoolSize(1).setWorkerPoolSize(1)); CompletableFuture<String> r = new CompletableFuture<>();
        v.eventBus().<String>consumer("up", m -> m.reply(m.body().toUpperCase())); v.eventBus().<String>request("up", "hello").onSuccess(m -> r.complete(m.body())); System.out.println(r.get(30, TimeUnit.SECONDS));
        CompletableFuture<Long> t = new CompletableFuture<>(); v.setTimer(20, t::complete); t.get(30, TimeUnit.SECONDS); System.out.println("timer " + v.executeBlocking(() -> 42).toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS)); System.out.println(Buffer.buffer().appendInt(5).appendString("x").length()); v.close().toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS); System.out.println("closed");
    }
}
