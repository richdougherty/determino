package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import nz.rd.determino.Guest;

/** With Sandbox.Builder.diskWriteback(30 s), unsynced data written long before a crash survives it; recent data may not. */
public class CrashWriteback {
    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> {
            Guest.setHost("n1");
            try {
                new File("/n1").mkdirs();
                try (FileOutputStream a = new FileOutputStream("/n1/old")) {
                    a.write("written long ago".getBytes(StandardCharsets.UTF_8));
                }
                Thread.sleep(40_000);
                try (FileOutputStream b = new FileOutputStream("/n1/recent")) {
                    b.write("just written".getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "writer");
        t.start();
        t.join();
        Guest.setHost("other");
        Guest.powerOff("n1", "/n1");
        System.out.println("old: " + (!new File("/n1/old").exists() ? "gone" : new String(Files.readAllBytes(new File("/n1/old").toPath()), StandardCharsets.UTF_8)));
        if (!new File("/n1/recent").exists()) {
            System.out.println("recent: gone");
            return;
        }
        String recent = new String(Files.readAllBytes(new File("/n1/recent").toPath()), StandardCharsets.UTF_8);
        System.out.println("recent: " + (recent.equals("just written") ? "kept" : recent.isEmpty() ? "lost" : "torn"));
    }
}
