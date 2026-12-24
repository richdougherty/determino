package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/** Random access, channels, sync, rename, list and delete on the sandbox's files. */
public class RandomAccess {
    public static void main(String[] args) throws Exception {
        File dir = new File("/d");
        System.out.println("mkdirs=" + dir.mkdirs() + " canWrite=" + dir.canWrite());

        try (RandomAccessFile raf = new RandomAccessFile(new File(dir, "log"), "rw")) {
            raf.writeInt(42);
            raf.write("abc".getBytes(StandardCharsets.UTF_8));
            raf.seek(10);
            raf.write('z');
            raf.seek(0);
            System.out.println("int=" + raf.readInt() + " len=" + raf.length() + " ptr=" + raf.getFilePointer());
            raf.setLength(7);
            System.out.println("after setLength len=" + raf.length());
        }

        try (FileOutputStream out = new FileOutputStream(new File(dir, "app"), true)) {
            out.write("hello ".getBytes(StandardCharsets.UTF_8));
            FileChannel ch = out.getChannel();
            ch.write(ByteBuffer.wrap("world".getBytes(StandardCharsets.UTF_8)));
            System.out.println("position=" + ch.position() + " size=" + ch.size());
            ch.force(false);
            out.getFD().sync();
        }
        System.out.println("app=" + new String(Files.readAllBytes(new File(dir, "app").toPath()), StandardCharsets.UTF_8)
                + " size=" + Files.size(new File(dir, "app").toPath()));

        try (RandomAccessFile raf = new RandomAccessFile("/d/pre", "rw")) {
            FileChannel ch = raf.getChannel();
            ch.write(ByteBuffer.wrap(new byte[] {1, 2, 3}), 5);
            ByteBuffer b = ByteBuffer.allocate(8);
            System.out.println("read=" + ch.read(b, 0) + " " + Arrays.toString(b.array()) + " size=" + ch.size());
            ch.truncate(6);
            System.out.println("truncated size=" + ch.size());
        }

        File tmp = new File(dir, "epoch.tmp"), dst = new File(dir, "epoch");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write('7');
        }
        System.out.println("rename=" + tmp.renameTo(dst) + " tmp=" + tmp.exists() + " dst=" + dst.exists()
                + " list=" + Arrays.toString(dir.list()));
        File[] logs = dir.listFiles((d, n) -> n.startsWith("l"));
        System.out.println("listFiles(l*)=" + logs.length + " " + logs[0].getName());
        System.out.println("delete dir=" + dir.delete() + " delete file=" + new File(dir, "log").delete()
                + " deleteIfExists=" + Files.deleteIfExists(new File(dir, "pre").toPath()) + " again="
                + Files.deleteIfExists(new File(dir, "pre").toPath()) + " list=" + Arrays.toString(dir.list()));
        try {
            new RandomAccessFile("/d/missing", "r");
        } catch (java.io.FileNotFoundException e) {
            System.out.println("missing: FileNotFoundException");
        }
        File made = new File("/d/made");
        System.out.println("createNewFile=" + made.createNewFile() + " again=" + made.createNewFile() + " exists=" + made.exists()
                + " length=" + made.length());
        try {
            new File("/nowhere/f").createNewFile();
        } catch (java.io.IOException e) {
            System.out.println("createNewFile without its directory: IOException");
        }
        System.out.println("lastModified=" + made.lastModified() + " set=" + made.setLastModified(5000) + " now=" + made.lastModified()
                + " missing=" + new File("/d/none").lastModified() + " readOnly=" + made.setReadOnly()
                + " canonical=" + new File("/d/./x/../made").getCanonicalPath());
    }
}
