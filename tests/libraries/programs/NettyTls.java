import io.netty.bootstrap.*;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.*;
import io.netty.handler.codec.http.*;
import io.netty.handler.ssl.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

/** A web server and a client of Netty over TLS. */
public class NettyTls {
    public static void main(String[] a) throws Exception {
        Certificates c = new Certificates("EC", 256, "SHA256withECDSA");
        SslContext there = SslContextBuilder.forServer(c.key, c.certificate).sslProvider(SslProvider.JDK).build();
        SslContext here = SslContextBuilder.forClient().trustManager(c.certificate).sslProvider(SslProvider.JDK).build();
        EventLoopGroup g = new NioEventLoopGroup(2);
        Channel s = new ServerBootstrap().group(g).channel(NioServerSocketChannel.class).childHandler(new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel x) {
                x.pipeline().addLast(there.newHandler(x.alloc()), new HttpServerCodec(), new HttpObjectAggregator(100_000), new SimpleChannelInboundHandler<FullHttpRequest>() {
                    @Override protected void channelRead0(ChannelHandlerContext t, FullHttpRequest q) {
                        var r = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.copiedBuffer("hello " + q.uri(), StandardCharsets.UTF_8));
                        r.headers().set(HttpHeaderNames.CONTENT_LENGTH, r.content().readableBytes());
                        t.writeAndFlush(r);
                    }
                });
            }
        }).bind("127.0.0.1", 0).sync().channel();
        int port = ((InetSocketAddress) s.localAddress()).getPort();
        CompletableFuture<String> got = new CompletableFuture<>();
        Channel k = new Bootstrap().group(g).channel(NioSocketChannel.class).handler(new ChannelInitializer<Channel>() {
            @Override protected void initChannel(Channel x) {
                x.pipeline().addLast(here.newHandler(x.alloc(), "localhost", port), new HttpClientCodec(), new HttpObjectAggregator(100_000), new SimpleChannelInboundHandler<FullHttpResponse>() {
                    @Override protected void channelRead0(ChannelHandlerContext t, FullHttpResponse r) { got.complete(r.status() + " " + r.content().toString(StandardCharsets.UTF_8)); }
                    @Override public void exceptionCaught(ChannelHandlerContext t, Throwable e) { got.completeExceptionally(e); }
                });
            }
        }).connect("127.0.0.1", port).sync().channel();
        var q = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/x");
        q.headers().set(HttpHeaderNames.HOST, "localhost");
        k.writeAndFlush(q);
        System.out.println(got.get());
        System.out.println(k.pipeline().get(SslHandler.class).engine().getSession().getProtocol());
        k.close().sync();
        s.close().sync();
        g.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS).sync();
        System.out.println(g.isTerminated());
    }
}
