import java.io.IOException;
import java.io.RandomAccessFile;

/** One thread reads while another, with the same RandomAccessFile, changes the file's length. */
public class Lengths {
    public static void main(String[] args) throws IOException {
        RandomAccessFile file = new RandomAccessFile("/tmp/file", "rw");
        file.write("abcdef".getBytes());
        file.seek(0);
        new Thread(() -> {
            try {
                file.setLength(4);
            } catch (IOException e) {
                System.out.println(e.getMessage());
            }
        }).start();
        new Thread(() -> {
            try {
                System.out.println((char) file.read());
                System.out.println((char) file.read());
            } catch (IOException e) {
                System.out.println(e.getMessage());
            }
        }).start();
    }
}
