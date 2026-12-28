import java.time.Instant;

/** Reads the wall clock twice, as an Instant, while there is another thread. */
public class Instants {
    public static void main(String[] args) {
        new Thread(() -> {}).start();
        Instant one = Instant.now();
        Instant two = Instant.now();
        System.out.println(two.getEpochSecond() - one.getEpochSecond());
    }
}
