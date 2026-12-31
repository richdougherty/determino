import io.netty.bootstrap.*; import io.netty.buffer.*; import io.netty.channel.*; import io.netty.channel.nio.NioEventLoopGroup; import io.netty.channel.socket.SocketChannel; import io.netty.channel.socket.nio.*; import java.net.*; import java.nio.charset.StandardCharsets; import java.util.concurrent.*;
public class NettyEcho {
    public static void main(String[] a) throws Exception {
        NioEventLoopGroup g = new NioEventLoopGroup(2); CompletableFuture<String> got = new CompletableFuture<>();
        Channel s = new ServerBootstrap().group(g).channel(NioServerSocketChannel.class).childHandler(new ChannelInitializer<SocketChannel>() { protected void initChannel(SocketChannel c) { c.pipeline().addLast(new ChannelInboundHandlerAdapter() { public void channelRead(ChannelHandlerContext x, Object m) { x.writeAndFlush(m); } }); } }).bind(InetAddress.getLoopbackAddress(), 0).sync().channel();
        Channel c = new Bootstrap().group(g).channel(NioSocketChannel.class).handler(new SimpleChannelInboundHandler<ByteBuf>() { final StringBuilder t = new StringBuilder(); protected void channelRead0(ChannelHandlerContext x, ByteBuf b) { t.append(b.toString(StandardCharsets.UTF_8)); if (t.length() == 5) { got.complete(t.toString()); } } }).connect(s.localAddress()).sync().channel();
        c.writeAndFlush(Unpooled.copiedBuffer("hello", StandardCharsets.UTF_8)).sync(); System.out.println("echo " + got.get(30, TimeUnit.SECONDS)); c.close().sync(); s.close().sync(); g.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync(); System.out.println("closed");
    }
}
