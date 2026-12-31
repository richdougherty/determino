import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.asynchttpclient.*;

/** A client on Netty: some at once, a header, a time limit. */
public class AsyncHttp {
    public static void main(String[] a) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService e = Executors.newCachedThreadPool();
        s.setExecutor(e);
        s.createContext("/", x -> {
            if (x.getRequestURI().getPath().equals("/slow")) try { Thread.sleep(9000); } catch (InterruptedException i) { }
            byte[] b = (x.getRequestURI() + " " + x.getRequestHeaders().getFirst("X-N")).getBytes();
            try { x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); } catch (java.io.IOException gone) { }
            x.close();
        });
        s.start();
        String at = "http://127.0.0.1:" + s.getAddress().getPort();
        try (AsyncHttpClient c = Dsl.asyncHttpClient(Dsl.config().setRequestTimeout(4000))) {
            List<CompletableFuture<Response>> all = new ArrayList<>();
            for (int i = 0; i < 6; i++) all.add(c.prepareGet(at + "/" + i).addHeader("X-N", i).execute().toCompletableFuture());
            for (var f : all) System.out.println(f.get().getStatusCode() + " " + f.get().getResponseBody());
            try { c.prepareGet(at + "/slow").execute().get(); System.out.println("?"); } catch (ExecutionException x) { System.out.println(x.getCause().getClass().getName()); }
        }
        s.stop(0);
        System.exit(0);
    }
}
