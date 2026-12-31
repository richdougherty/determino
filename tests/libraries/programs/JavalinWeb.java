import io.javalin.Javalin;
import java.net.URI;
import java.net.http.*;
import java.net.http.HttpClient;
import java.util.concurrent.*;

/** Routes, a wrong one, an error of the program, and a web socket. */
public class JavalinWeb {
    public static void main(String[] a) throws Exception {
        Javalin s = Javalin.create(c -> c.showJavalinBanner = false)
                .get("/hello/{name}", x -> x.result("hello " + x.pathParam("name") + " " + x.queryParam("q")))
                .get("/bad", x -> { throw new IllegalStateException("no"); })
                .exception(IllegalStateException.class, (e, x) -> x.status(418).result("" + e.getMessage()))
                .ws("/talk", w -> { w.onMessage(m -> m.send("you said " + m.message())); })
                .start("127.0.0.1", 0);
        System.out.println(Ask.get(s.port(), "/hello/ann?q=1"));
        System.out.println(Ask.get(s.port(), "/bad"));
        System.out.println(Ask.get(s.port(), "/none"));
        BlockingQueue<String> got = new LinkedBlockingQueue<>();
        WebSocket w = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + s.port() + "/talk"), new WebSocket.Listener() {
            @Override public CompletionStage<?> onText(WebSocket x, CharSequence t, boolean last) { got.add(t + " " + last); x.request(1); return null; }
        }).get();
        w.sendText("one", true).get();
        System.out.println(got.take());
        w.sendText("two", true).get();
        System.out.println(got.take());
        w.sendClose(WebSocket.NORMAL_CLOSURE, "").get();
        s.stop();
        System.exit(0);
    }
}
