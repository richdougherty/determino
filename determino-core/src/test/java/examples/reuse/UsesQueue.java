package examples.reuse;

import java.net.http.HttpClient;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TransferQueue;

/** One thread hands another a number, or an HTTP client is made: what the JDK keeps in statics for them is no run's. */
public final class UsesQueue {
    private UsesQueue() {}

    public static int run(String used) throws Exception {
        return switch (used) {
            case "LinkedTransferQueue" -> {
                TransferQueue<Integer> q = new LinkedTransferQueue<>();
                new Thread(() -> q.add(1)).start();
                yield q.take();
            }
            case "SynchronousQueue" -> {
                SynchronousQueue<Integer> q = new SynchronousQueue<>();
                new Thread(() -> {
                    try {
                        q.put(1);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }).start();
                yield q.take();
            }
            case "cached pool" -> {
                try (ExecutorService pool = Executors.newCachedThreadPool()) {
                    yield pool.submit(() -> 1).get();
                }
            }
            case "HttpClient" -> HttpClient.newHttpClient().version() == HttpClient.Version.HTTP_2 ? 1 : 0;
            default -> throw new IllegalArgumentException(used);
        };
    }
}
