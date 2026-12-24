package examples.net;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** {@code http:} URLs opened against the JDK's own server: each says the same on a JVM. */
public final class UrlConnections {
    private UrlConnections() {}

    private interface Client {
        String use(HttpServer server) throws Exception;
    }

    private static void answer(HttpExchange x, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    private static String text(InputStream in) throws IOException {
        try (in) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static URL url(HttpServer s, String path) throws IOException {
        return URI.create("http://127.0.0.1:" + s.getAddress().getPort() + path).toURL();
    }

    private static HttpURLConnection open(HttpServer s, String path) throws IOException {
        return (HttpURLConnection) url(s, path).openConnection();
    }

    private static String with(Client client) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ExecutorService threads = Executors.newCachedThreadPool();
        s.setExecutor(threads);
        s.createContext("/", x -> answer(x, 200, x.getRequestMethod() + "(" + text(x.getRequestBody()) + ")"));
        s.createContext("/who", x -> answer(x, 200, x.getRequestHeaders().getFirst("Cookie") + ""));
        s.createContext("/port", x -> answer(x, 200, "" + x.getRemoteAddress().getPort()));
        s.createContext("/moved", x -> {
            x.getResponseHeaders().add("Location", "/new");
            answer(x, 302, "");
        });
        s.createContext("/cookie", x -> {
            x.getResponseHeaders().add("Set-Cookie", "a=b");
            answer(x, 200, "set");
        });
        s.createContext("/slow", x -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            answer(x, 200, "slow");
        });
        s.createContext("/secret", x -> {
            if (x.getRequestHeaders().containsKey("Authorization")) {
                answer(x, 200, "secret");
            } else {
                x.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"r\"");
                answer(x, 401, "no");
            }
        });
        s.start();
        try {
            return client.use(s);
        } finally {
            s.stop(0);
            threads.shutdown();
        }
    }

    public static String get() throws Exception {
        return with(s -> {
            HttpURLConnection c = open(s, "/x");
            return c.getResponseCode() + " " + c.getResponseMessage() + " " + c.getContentLength() + " " + c.getHeaderField(0) + " "
                    + text(c.getInputStream()) + " " + text(url(s, "/x").openStream());
        });
    }

    public static String post() throws Exception {
        return with(s -> {
            HttpURLConnection c = open(s, "/x");
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setChunkedStreamingMode(3);
            try (OutputStream out = c.getOutputStream()) {
                out.write("a longer body".getBytes(StandardCharsets.UTF_8));
            }
            return text(c.getInputStream());
        });
    }

    public static String redirected() throws Exception {
        return with(s -> {
            HttpURLConnection c = open(s, "/moved");
            String followed = text(c.getInputStream()) + c.getURL().getPath();
            HttpURLConnection.setFollowRedirects(false);
            try {
                return followed + " " + open(s, "/moved").getResponseCode();
            } finally {
                HttpURLConnection.setFollowRedirects(true);
            }
        });
    }

    public static String errors() throws Exception {
        return with(s -> {
            HttpURLConnection c = open(s, "/secret");
            int code = c.getResponseCode();
            String thrown;
            try {
                thrown = text(c.getInputStream());
            } catch (IOException e) {
                thrown = e.getMessage().replaceAll("\\d{4,}", "N");
            }
            return code + " " + thrown + " " + text(c.getErrorStream());
        });
    }

    public static String timedOut() throws Exception {
        return with(s -> {
            HttpURLConnection c = open(s, "/slow");
            c.setReadTimeout(100);
            try {
                return text(c.getInputStream());
            } catch (SocketTimeoutException e) {
                return e.getMessage();
            }
        });
    }

    /** The process's own cookies and password, which a JVM keeps in statics. */
    public static String defaults() throws Exception {
        CookieHandler.setDefault(new CookieManager());
        Authenticator.setDefault(new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication("u", "p".toCharArray());
            }
        });
        try {
            return with(s -> text(url(s, "/who").openStream()) + " " + text(url(s, "/cookie").openStream()) + " "
                    + text(url(s, "/who").openStream()) + " " + text(url(s, "/secret").openStream()));
        } finally {
            CookieHandler.setDefault(null);
            Authenticator.setDefault(null);
        }
    }

    /** The server is asked as a proxy, which is given the whole URL. */
    public static String proxied() throws Exception {
        return with(s -> {
            Proxy p = new Proxy(Proxy.Type.HTTP, s.getAddress());
            HttpURLConnection c = (HttpURLConnection)
                    URI.create("http://127.0.0.2/x").toURL().openConnection(p);
            return c.getResponseCode() + " " + c.usingProxy() + " " + text(c.getInputStream());
        });
    }

    /** One request after another shares a connection; two at once don't. */
    public static String keptAlive() throws Exception {
        return with(s -> {
            Set<String> ports = ConcurrentHashMap.newKeySet();
            for (int i = 0; i < 3; i++) {
                ports.add(text(url(s, "/port").openStream()));
            }
            return "" + ports.size();
        });
    }

    public static String twoAtOnce() throws Exception {
        return with(s -> {
            ExecutorService two = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(2);
            Future<String> a = two.submit(() -> {
                go.countDown();
                go.await();
                return text(url(s, "/a").openStream());
            });
            Future<String> b = two.submit(() -> {
                go.countDown();
                go.await();
                return text(url(s, "/b").openStream());
            });
            try {
                return a.get() + b.get();
            } finally {
                two.shutdown();
            }
        });
    }

    public static String refused() throws Exception {
        int port;
        try (java.net.ServerSocket closed = new java.net.ServerSocket(0)) {
            port = closed.getLocalPort();
        }
        try {
            return text(URI.create("http://127.0.0.1:" + port + "/").toURL().openStream());
        } catch (java.net.ConnectException e) {
            return "refused";
        }
    }
}
