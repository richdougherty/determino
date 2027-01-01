import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Files that nobody closes are closed once nobody can come to them, and the others stay as they are. */
public class Dropped {
    static FileOutputStream kept;

    static void drop() throws IOException {
        new FileOutputStream("a").write('a');
        new FileInputStream("a").read();
        new RandomAccessFile("b", "rw").write('b');
        kept = new FileOutputStream("c");
        FileOutputStream closed = new FileOutputStream("d");
        closed.write('d');
        closed.close();
    }

    public static void main(String[] args) throws Exception {
        drop();
        System.out.println("dropped");
        System.gc();
        Thread.sleep(50);
        System.out.println("collected");
        kept.write('c');
        // It may have the number of one that was closed.
        try (FileOutputStream next = new FileOutputStream("e")) {
            System.gc();
            Thread.sleep(50);
            next.write('e');
        }
        kept.close();
        for (String name : new String[] { "a", "b", "c", "d", "e" }) {
            try (FileInputStream in = new FileInputStream(name)) {
                System.out.print((char) in.read());
            }
        }
        System.out.println();
    }
}
