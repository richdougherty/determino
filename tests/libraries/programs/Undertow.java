import io.undertow.util.Headers;
import java.net.InetSocketAddress;

public class Undertow {
    public static void main(String[] a) throws Exception {
        java.util.logging.LogManager.getLogManager().reset();
        io.undertow.Undertow s = io.undertow.Undertow.builder().addHttpListener(0, "127.0.0.1").setIoThreads(2).setWorkerThreads(2)
                .setHandler(x -> { x.getResponseHeaders().put(Headers.CONTENT_TYPE, "text/plain"); x.getResponseSender().send("hello " + x.getRequestPath()); }).build();
        s.start();
        int port = ((InetSocketAddress) s.getListenerInfo().get(0).getAddress()).getPort();
        System.out.println(Ask.get(port, "/x"));
        System.out.println(Ask.get(port, "/y"));
        s.stop();
        System.out.println("stopped");
        System.exit(0);
    }
}
