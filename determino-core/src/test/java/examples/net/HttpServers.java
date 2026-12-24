package examples.net;

import com.sun.net.httpserver.BasicAuthenticator;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import com.sun.net.httpserver.SimpleFileServer;
import examples.security.TlsAccess;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.net.ssl.SSLContext;

/** The JDK's own HTTP server, as tests use it: each says the same on a JVM. */
public final class HttpServers {
    private HttpServers() {}

    private static HttpServer server() throws IOException {
        return HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    }

    private static void answer(HttpExchange x, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    /** What a client on a plain socket is sent: the status line and the body, or what went wrong. */
    private static String get(HttpServer s, String path) throws IOException {
        try (Socket c = new Socket(InetAddress.getLoopbackAddress(), s.getAddress().getPort())) {
            c.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: here\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            String all = new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return all.isEmpty() ? "nothing" : all.lines().findFirst().orElseThrow() + " " + all.substring(all.indexOf("\r\n\r\n") + 4);
        }
    }

    public static String plain() throws Exception {
        HttpServer s = server();
        s.createContext("/hello", x -> answer(x, 200, x.getRequestMethod() + " " + x.getRequestURI().getPath()));
        s.start();
        try {
            return get(s, "/hello/you") + ", " + get(s, "/other").lines().findFirst().orElseThrow();
        } finally {
            s.stop(0);
        }
    }

    public static String client() throws Exception {
        HttpServer s = server();
        s.createContext("/", x -> answer(x, 201, new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8) + "!"));
        s.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + s.getAddress().getPort() + "/");
            HttpResponse<String> r = HttpClient.newHttpClient()
                    .send(HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofString("hi")).build(), HttpResponse.BodyHandlers.ofString());
            return r.statusCode() + " " + r.body() + " " + r.headers().firstValue("Date").isPresent();
        } finally {
            s.stop(0);
        }
    }

    /** Two requests that are only answered once both are there. */
    public static String twoAtOnce() throws Exception {
        HttpServer s = server();
        ExecutorService handlers = Executors.newFixedThreadPool(2), clients = Executors.newFixedThreadPool(2);
        CyclicBarrier both = new CyclicBarrier(2);
        Set<String> seen = new ConcurrentSkipListSet<>();
        s.setExecutor(handlers);
        s.createContext("/", x -> {
            try {
                both.await();
            } catch (Exception e) {
                throw new IOException(e);
            }
            seen.add(x.getRequestURI().getPath());
            answer(x, 200, x.getRequestURI().getPath());
        });
        s.start();
        try {
            Callable<String> a = () -> get(s, "/a"), b = () -> get(s, "/b");
            Future<String> fa = clients.submit(a), fb = clients.submit(b);
            return fa.get() + ", " + fb.get() + ", " + seen;
        } finally {
            s.stop(0);
            handlers.shutdown();
            clients.shutdown();
        }
    }

    /** A server stopped while it answers a request lets it finish within the time given; a new one isn't taken. */
    public static String stoppedInFlight() throws Exception {
        HttpServer s = server();
        ExecutorService threads = Executors.newCachedThreadPool();
        CountDownLatch in = new CountDownLatch(1);
        s.setExecutor(threads);
        s.createContext("/", x -> {
            in.countDown();
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            answer(x, 200, "done");
        });
        s.start();
        Future<String> f = threads.submit(() -> get(s, "/"));
        in.await();
        s.stop(5);
        String after;
        try {
            after = get(s, "/");
        } catch (IOException e) {
            after = e.getClass().getSimpleName();
        }
        threads.shutdown();
        return f.get() + ", then " + after;
    }

    public static String handlerThrows() throws Exception {
        HttpServer s = server();
        s.createContext("/bad", x -> {
            throw new IllegalStateException("bad");
        });
        s.createContext("/good", x -> answer(x, 200, "good"));
        s.start();
        try {
            return get(s, "/bad") + ", " + get(s, "/good");
        } finally {
            s.stop(0);
        }
    }

    /** {@code https}, by the certificate in {@code p12}, which the client trusts. */
    public static String secure(byte[] p12) throws Exception {
        SSLContext tls = TlsAccess.context(p12);
        HttpsServer s = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.setHttpsConfigurator(new HttpsConfigurator(tls));
        s.createContext("/", x -> answer(x, 200, ((HttpsExchange) x).getSSLSession().getProtocol()));
        s.start();
        try {
            URI uri = URI.create("https://localhost:" + s.getAddress().getPort());
            return HttpClient.newBuilder()
                    .sslContext(tls)
                    .build()
                    .send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString())
                    .body();
        } finally {
            s.stop(0);
        }
    }

    /** The JDK's file server, on the run's disk: a file, a directory's list, and a name that isn't there. */
    public static String files() throws Exception {
        Path dir = Files.createTempDirectory("served").toRealPath();
        Files.writeString(dir.resolve("a.txt"), "text");
        HttpServer s = SimpleFileServer.createFileServer(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), dir, SimpleFileServer.OutputLevel.NONE);
        s.start();
        try {
            return get(s, "/a.txt") + ", " + get(s, "/").contains("<a href=\"a.txt\">") + ", "
                    + get(s, "/b.txt").contains("404 Not Found <!DOCTYPE html>");
        } finally {
            s.stop(0);
        }
    }

    /** What the server knows of a request besides its path: a filter's word, who asks, and how. */
    public static String filteredAndAuthenticated() throws Exception {
        HttpServer s = server();
        HttpContext c = s.createContext(
                "/", x -> answer(x, 200, x.getAttribute("by") + " " + x.getPrincipal().getUsername() + " " + x.getProtocol()));
        c.getFilters().add(Filter.beforeHandler("says who", x -> x.setAttribute("by", "filter")));
        c.setAuthenticator(new BasicAuthenticator("here") {
            @Override
            public boolean checkCredentials(String user, String password) {
                return user.equals("u") && password.equals("p");
            }
        });
        s.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.getAddress().getPort()));
            int without = client.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            b.header("Authorization", "Basic " + Base64.getEncoder().encodeToString("u:p".getBytes(StandardCharsets.UTF_8)));
            return without + " " + client.send(b.build(), HttpResponse.BodyHandlers.ofString()).body();
        } finally {
            s.stop(0);
        }
    }

    /** A body of no known length, in chunks, from a virtual thread. */
    public static String chunked() throws Exception {
        HttpServer s = server();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            s.setExecutor(threads);
            s.createContext("/", x -> {
                x.sendResponseHeaders(200, 0);
                try (OutputStream out = x.getResponseBody()) {
                    for (int i = 0; i < 3; i++) {
                        out.write(("part" + i).getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                }
            });
            s.start();
            URI uri = URI.create("http://127.0.0.1:" + s.getAddress().getPort());
            try {
                return HttpClient.newHttpClient()
                        .send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString())
                        .body();
            } finally {
                s.stop(0);
            }
        }
    }

    /** A limit read from a property as the server's classes are initialised: this process's, not the last one's. */
    public static String limited(String headers) throws Exception {
        System.setProperty("sun.net.httpserver.maxReqHeaders", headers);
        return plain().startsWith("HTTP/1.1 200") ? "answered" : "refused";
    }

    /** What a test that forgets to stop its server leaves. */
    public static String neverStopped() throws Exception {
        HttpServer s = server();
        s.createContext("/", x -> answer(x, 200, "up"));
        s.start();
        return get(s, "/");
    }

    /** The test returns while a handler, on the server's own thread, waits for what never comes. */
    public static String handlerStuck() throws Exception {
        HttpServer s = server();
        CountDownLatch in = new CountDownLatch(1);
        s.createContext("/", x -> {
            in.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        });
        s.start();
        Thread client = new Thread(() -> {
            try {
                get(s, "/");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        client.setDaemon(true);
        client.start();
        in.await();
        return "x";
    }

    /** A bug: two requests at once each add 10 to a count without a lock. */
    public static String lostCount() throws Exception {
        HttpServer s = server();
        ExecutorService threads = Executors.newFixedThreadPool(4);
        int[] count = new int[1];
        CyclicBarrier both = new CyclicBarrier(2);
        s.setExecutor(threads);
        s.createContext("/", x -> {
            try {
                both.await();
            } catch (Exception e) {
                throw new IOException(e);
            }
            for (int i = 0; i < 10; i++) {
                count[0]++;
            }
            answer(x, 200, "");
        });
        s.start();
        Future<String> a = threads.submit(() -> get(s, "/")), b = threads.submit(() -> get(s, "/"));
        a.get();
        b.get();
        s.stop(0);
        threads.shutdown();
        return "" + count[0];
    }
}
