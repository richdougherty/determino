import okhttp3.*;
import okhttp3.mockwebserver.*;

/** A client and its server for tests: a get, a post, a header, a connection used again. */
public class OkHttp {
    public static void main(String[] a) throws Exception {
        try (MockWebServer s = new MockWebServer()) {
            java.util.logging.Logger.getLogger(MockWebServer.class.getName()).setLevel(java.util.logging.Level.OFF);
            for (int i = 0; i < 3; i++) s.enqueue(new MockResponse().setBody("answer " + i).addHeader("X-N", i));
            s.start();
            OkHttpClient c = new OkHttpClient();
            for (int i = 0; i < 3; i++) {
                Request.Builder b = new Request.Builder().url(s.url("/p" + i + "?q=ü"));
                if (i == 1) b.post(RequestBody.create("sent", MediaType.get("text/plain")));
                try (Response r = c.newCall(b.build()).execute()) {
                    System.out.println(r.code() + " " + r.header("X-N") + " " + r.body().string());
                }
                RecordedRequest q = s.takeRequest();
                System.out.println(q.getMethod() + " " + q.getPath() + " " + q.getSequenceNumber() + " " + q.getBody().readUtf8());
            }
            c.dispatcher().executorService().shutdown();
            c.connectionPool().evictAll();
        }
        System.exit(0);
    }
}
