import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.util.List;
import java.util.concurrent.*;
import retrofit2.*;
import retrofit2.converter.gson.GsonConverterFactory;
import retrofit2.http.*;

/** An interface becomes a client; JSON by Gson; one call waits, one is called back. */
public class Retrofits {
    static class Book { String title; int year; }
    interface Books { @GET("books/{of}") Call<List<Book>> of(@Path("of") String who, @Query("n") int n); }

    public static void main(String[] a) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/books/", x -> { byte[] b = ("[{\"title\":\"" + x.getRequestURI() + "\",\"year\":1999}]").getBytes(); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        s.start();
        Books books = new Retrofit.Builder().baseUrl("http://127.0.0.1:" + s.getAddress().getPort() + "/").addConverterFactory(GsonConverterFactory.create()).build().create(Books.class);
        System.out.println(books.of("ann", 2).execute().body().get(0).title);
        CompletableFuture<String> got = new CompletableFuture<>();
        books.of("bob", 3).enqueue(new Callback<>() {
            @Override public void onResponse(Call<List<Book>> c, Response<List<Book>> r) { got.complete(r.code() + " " + r.body().get(0).year); }
            @Override public void onFailure(Call<List<Book>> c, Throwable e) { got.completeExceptionally(e); }
        });
        System.out.println(got.get());
        s.stop(0);
        System.exit(0);
    }
}
