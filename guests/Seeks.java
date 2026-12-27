import java.io.IOException;
import java.io.RandomAccessFile;

/** Two threads write their words to places of their own through one RandomAccessFile, which has one position for both. */
public class Seeks {
    public static void main(String[] args) throws Exception {
        RandomAccessFile file = new RandomAccessFile("/tmp/words", "rw");
        file.write("----------".getBytes());
        Thread a = new Thread(() -> write(file, 0, "left"), "A");
        Thread b = new Thread(() -> write(file, 5, "right"), "B");
        a.start();
        b.start();
        a.join();
        b.join();
        file.seek(0);
        System.out.println(file.readLine());
    }

    static void write(RandomAccessFile file, int at, String word) {
        try {
            file.seek(at);
            file.write(word.getBytes());
        } catch (IOException e) {
            System.out.println(e.getMessage());
        }
    }
}
