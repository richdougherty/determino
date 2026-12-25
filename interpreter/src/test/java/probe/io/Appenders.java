package probe.io;

import java.io.FileInputStream;
import java.io.FileOutputStream;

/** Two threads append to one file, each with one write: the two writes land whole, in either order. */
public class Appenders {
    public static Object run() throws Exception {
        Thread[] ts = new Thread[2];
        for (int i = 0; i < 2; i++) {
            byte[] bytes = (i == 0 ? "aa" : "bb").getBytes();
            ts[i] = new Thread(() -> {
                try (FileOutputStream out = new FileOutputStream("log", true)) {
                    out.write(bytes);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            ts[i].start();
        }
        ts[0].join();
        ts[1].join();
        try (FileInputStream in = new FileInputStream("log")) {
            return new String(in.readAllBytes());
        }
    }
}
