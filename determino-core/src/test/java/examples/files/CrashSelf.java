package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import nz.rd.determino.Guest;

/** Guest.powerOff from a thread on the crashing host (a fault hook): that thread stops too, at the call, running nothing more. */
public class CrashSelf {
    public static void main(String[] args) throws Exception {
        Thread other = new Thread(() -> {
            Guest.setHost("n1");
            try {
                while (true) {
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                System.out.println("other interrupted (it must not be)");
            } finally {
                System.out.println("other's finally ran (it must not)");
            }
        }, "other");
        other.start();
        Thread hook = new Thread(() -> {
            Guest.setHost("n1");
            try {
                new File("/n1").mkdirs();
                FileOutputStream out = new FileOutputStream("/n1/log");
                out.write("synced|".getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
                out.write("unsynced".getBytes(StandardCharsets.UTF_8));
                Guest.powerOff("n1", "/n1");
                System.out.println("crash returned (it must not)");
            } catch (Throwable t) {
                System.out.println("hook caught " + t + " (it must not)");
            } finally {
                System.out.println("hook's finally ran (it must not)");
            }
        }, "hook");
        hook.start();
        hook.join();
        other.join();
        String log = new String(Files.readAllBytes(new File("/n1/log").toPath()), StandardCharsets.UTF_8);
        System.out.println("both gone; log ok=" + (log.equals("synced|") || log.equals("synced|unsynced") || log.equals("synced|unsy")));
    }
}
