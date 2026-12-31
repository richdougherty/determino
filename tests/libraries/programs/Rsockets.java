import io.rsocket.*; import io.rsocket.core.*; import io.rsocket.transport.netty.client.*; import io.rsocket.transport.netty.server.*; import io.rsocket.util.DefaultPayload; import reactor.core.publisher.*;
public class Rsockets {
    public static void main(String[] a) {
        CloseableChannel s = RSocketServer.create(SocketAcceptor.with(new RSocket() { public Mono<Payload> requestResponse(Payload p) { return Mono.just(DefaultPayload.create("re: " + p.getDataUtf8())); } public Flux<Payload> requestStream(Payload p) { return Flux.range(1, Integer.parseInt(p.getDataUtf8())).map(i -> DefaultPayload.create("i" + i)); } })).bindNow(TcpServerTransport.create("127.0.0.1", 0));
        RSocket c = RSocketConnector.connectWith(TcpClientTransport.create("127.0.0.1", s.address().getPort())).block(); System.out.println(c.requestResponse(DefaultPayload.create("a")).map(Payload::getDataUtf8).block()); System.out.println(c.requestStream(DefaultPayload.create("20")).limitRate(4).map(Payload::getDataUtf8).collectList().block()); c.dispose(); s.dispose(); s.onClose().block(); System.out.println("closed");
    }
}
