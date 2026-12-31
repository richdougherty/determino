import reactor.core.publisher.*; import reactor.netty.*; import reactor.netty.http.client.*; import reactor.netty.http.server.*;
public class ReactorNetty {
    public static void main(String[] a) {
        DisposableServer s = HttpServer.create().host("127.0.0.1").port(0).route(r -> r.get("/hello/{n}", (q, p) -> p.sendString(Mono.just("hello " + q.param("n")))).post("/echo", (q, p) -> p.send(q.receive().retain())).ws("/ws", (in, out) -> out.sendString(in.receive().asString().map(String::toUpperCase)))).bindNow();
        reactor.netty.http.client.HttpClient c = reactor.netty.http.client.HttpClient.create().host("127.0.0.1").port(s.port()); System.out.println(c.get().uri("/hello/7").responseContent().aggregate().asString().block()); System.out.println(c.post().uri("/echo").send(ByteBufFlux.fromString(Flux.just("a", "b", "c"))).responseContent().aggregate().asString().block()); System.out.println(c.get().uri("/none").response().block().status());
        System.out.println(c.websocket().uri("/ws").handle((in, out) -> out.sendString(Mono.just("up")).then().thenMany(in.receive().asString().take(1))).blockLast()); s.disposeNow(); System.out.println("closed");
    }
}
