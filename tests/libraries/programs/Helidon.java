import io.helidon.webserver.*; import io.helidon.webserver.http.*; import java.net.*; import java.net.http.HttpClient; import java.net.http.HttpRequest; import java.net.http.HttpResponse;
public class Helidon {
    public static void main(String[] a) throws Exception {
        java.util.logging.LogManager.getLogManager().reset(); WebServer s = WebServer.builder().host("127.0.0.1").port(0).shutdownHook(false).routing(r -> r.get("/hello/{n}", (q, p) -> p.send("hello " + q.path().pathParameters().get("n") + " " + Thread.currentThread().isVirtual())).post("/echo", (q, p) -> p.send(q.content().as(String.class).toUpperCase())).get("/bad", (q, p) -> { throw new IllegalStateException("bad"); })).build().start();
        HttpClient c = HttpClient.newHttpClient(); String u = "http://127.0.0.1:" + s.port(); System.out.println(c.send(HttpRequest.newBuilder(URI.create(u + "/hello/7")).build(), HttpResponse.BodyHandlers.ofString()).body()); System.out.println(c.send(HttpRequest.newBuilder(URI.create(u + "/echo")).POST(HttpRequest.BodyPublishers.ofString("abc")).build(), HttpResponse.BodyHandlers.ofString()).body());
        System.out.println(c.send(HttpRequest.newBuilder(URI.create(u + "/bad")).build(), HttpResponse.BodyHandlers.ofString()).statusCode() + " " + c.send(HttpRequest.newBuilder(URI.create(u + "/none")).build(), HttpResponse.BodyHandlers.ofString()).statusCode()); s.stop(); System.out.println("stopped"); System.exit(0);
    }
}
