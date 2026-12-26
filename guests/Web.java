import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The JDK's own server and clients for HTTP, and its channels that call back. */
public class Web {
    static final InetAddress HERE = InetAddress.getLoopbackAddress();

    static void asynchronous() throws Exception {
        try (AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open()) {
            server.bind(new InetSocketAddress(HERE, 0));
            CountDownLatch done = new CountDownLatch(1);
            server.accept(null, new CompletionHandler<AsynchronousSocketChannel, Void>() {
                public void completed(AsynchronousSocketChannel c, Void v) {
                    ByteBuffer b = ByteBuffer.allocate(10);
                    c.read(b, null, new CompletionHandler<Integer, Void>() {
                        public void completed(Integer n, Void v) {
                            b.flip();
                            System.out.println("read " + n + ", " + b.get(0));
                            c.write(b, null, new CompletionHandler<Integer, Void>() {
                                public void completed(Integer n, Void v) {
                                    try {
                                        c.close();
                                    } catch (IOException e) {
                                        System.out.println(e);
                                    }
                                }

                                public void failed(Throwable e, Void v) {
                                    System.out.println(e);
                                }
                            });
                        }

                        public void failed(Throwable e, Void v) {
                            System.out.println(e);
                        }
                    });
                }

                public void failed(Throwable e, Void v) {
                    System.out.println(e);
                }
            });
            try (AsynchronousSocketChannel c = AsynchronousSocketChannel.open()) {
                c.connect(server.getLocalAddress()).get();
                System.out.println("wrote " + c.write(ByteBuffer.wrap(new byte[] {7, 8, 9})).get());
                ByteBuffer b = ByteBuffer.allocate(10);
                System.out.println("back " + c.read(b).get());
                System.out.println("end " + c.read(b).get());
            }
        }
    }

    public static void main(String[] args) throws Exception {
        asynchronous();
        HttpServer server = HttpServer.create(new InetSocketAddress(HERE, 0), 0);
        server.createContext("/", e -> {
            byte[] body = (e.getRequestMethod() + " " + e.getRequestURI() + " "
                    + new String(e.getRequestBody().readAllBytes())).getBytes();
            e.sendResponseHeaders(e.getRequestURI().getPath().equals("/none") ? 404 : 200, body.length);
            e.getResponseBody().write(body);
            e.close();
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        server.setExecutor(pool);
        server.start();
        String at = "http://127.0.0.1:" + server.getAddress().getPort();
        System.out.println(new String(URI.create(at + "/old").toURL().openStream().readAllBytes()));
        HttpClient client = HttpClient.newHttpClient();
        for (String path : new String[] {"/one?a=b", "/none"}) {
            HttpRequest r = HttpRequest.newBuilder(URI.create(at + path))
                    .POST(HttpRequest.BodyPublishers.ofString("a body")).build();
            HttpResponse<String> a = client.send(r, HttpResponse.BodyHandlers.ofString());
            System.out.println(a.statusCode() + " " + a.body() + " " + a.version());
        }
        System.out.println(client.sendAsync(HttpRequest.newBuilder(URI.create(at + "/later")).build(),
                HttpResponse.BodyHandlers.ofString()).thenApply(HttpResponse::body).get());
        server.stop(0);
        pool.shutdown();
    }
}
