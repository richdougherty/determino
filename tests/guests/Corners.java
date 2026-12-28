import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.CountDownLatch;

/** What seldom happens, each by its name: the console is what a real JVM prints. */
public class Corners {
    record Pair(Loud a, Loud b) {}

    record With$Dollar(int i) {}

    /** Says when it is compared. */
    static class Loud {
        final String name;

        Loud(String name) {
            this.name = name;
        }

        public boolean equals(Object o) {
            System.out.println("equals " + name);
            return true;
        }
    }

    static class Lazy {
        static int x = 1;
    }

    static class Loads extends ClassLoader {
        void load(byte[] bytes) {
            defineClass(null, bytes, 0, bytes.length);
        }
    }

    static final char LETTER = Integer.toString(9).charAt(0);
    static final int[] SOME = {1, 2, 3};
    static SoftReference<WeakReference<Object>> soft;

    static void makeSoft() {
        soft = new SoftReference<>(new WeakReference<>(new Object()));
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "record" -> {
                System.out.println(new Pair(new Loud("a"), new Loud("b")).equals(new Pair(new Loud("c"), new Loud("d"))));
                System.out.println(new With$Dollar(1));
            }
            case "too large" -> {
                try {
                    Array.newInstance(byte.class, 1 << 28);
                } catch (OutOfMemoryError e) {
                    System.out.println(e.getMessage());
                }
            }
            case "soft" -> {
                makeSoft();
                System.gc();
                System.out.println(soft.get().get());
            }
            case "far" -> far(File.createTempFile("far", null));
            case "load" -> {
                try {
                    System.out.println(Class.forName(args[1]));
                } catch (Throwable e) {
                    System.out.println(e);
                }
            }
            case "names itself" -> {
                byte[] bytes = {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0, 0, 0, 65, 0, 2, 7, 0, 1, 0, 0x21, 0, 1,
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
                try {
                    new Loads().load(bytes);
                } catch (ClassFormatError e) {
                    System.out.println("ClassFormatError");
                }
            }
            case "times" -> times(Files.createTempFile("times", null));
            case "initialize" -> initialize();
        }
    }

    static void far(File f) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
            r.setLength(5_000_000_000L);
        }
        try (FileInputStream in = new FileInputStream(f)) {
            System.out.println(in.available() + " " + in.skip(3_000_000_000L) + " " + in.available() + " " + in.skip(-1));
        }
        f.delete();
    }

    static void times(Path f) throws Exception {
        FileTime before = Files.getLastModifiedTime(f);
        Files.getFileAttributeView(f, BasicFileAttributeView.class).setTimes(null, FileTime.fromMillis(1000), null);
        System.out.println(Files.getLastModifiedTime(f).equals(before));
        Files.delete(f);
    }

    /** Both threads want the class at the same moment: one waits for the other, and then holds nothing. */
    static void initialize() throws Exception {
        CountDownLatch done = new CountDownLatch(2), stay = new CountDownLatch(1);
        Thread[] all = new Thread[2];
        for (int i = 0; i < 2; i++) {
            all[i] = new Thread(() -> {
                int x = Lazy.x;
                done.countDown();
                try {
                    stay.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        for (Thread t : all) {
            t.start();
        }
        done.await();
        for (Thread t : all) {
            long[] id = {t.threadId()};
            System.out.println(ManagementFactory.getThreadMXBean().getThreadInfo(id, true, false)[0].getLockedMonitors().length);
        }
        stay.countDown();
    }
}
