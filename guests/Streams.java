import java.io.*;
import java.util.Arrays;

/** java.io's files: what is written is read again, and what goes wrong says why. */
public class Streams {
    static void fails(String what, IOException e) {
        System.out.println(what + ": " + e.getClass().getName() + ": " + e.getMessage());
    }

    public static void main(String[] args) throws IOException {
        File dir = new File("/tmp/streams");
        System.out.println(dir.mkdir() + " " + dir.mkdir() + " " + dir.isDirectory() + " " + dir.isFile());
        File f = new File(dir, "a.txt");
        System.out.println(f + " " + f.exists() + " " + f.createNewFile() + " " + f.createNewFile() + " " + f.length());

        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write("one\ntwo\n".getBytes());
            out.write('3');
        }
        try (FileWriter out = new FileWriter(f, true)) {
            out.write(" three\né\n");
        }
        try (BufferedReader in = new BufferedReader(new FileReader(f))) {
            for (String line; (line = in.readLine()) != null; ) System.out.println("[" + line + "]");
        }
        try (FileInputStream in = new FileInputStream(f)) {
            System.out.println(in.available() + " " + in.skip(4) + " " + (char) in.read() + " " + in.available());
            byte[] b = new byte[100];
            int n = in.read(b, 10, 50);
            System.out.println(n + " " + b[10] + " " + b[9 + n] + " " + b[10 + n] + " " + in.read() + " " + in.read(b));
            System.out.println(in.read(b, 0, 0));
        }

        try (RandomAccessFile r = new RandomAccessFile(new File(dir, "b"), "rw")) {
            r.writeInt(0x01020304);
            r.writeLong(-2);
            r.writeUTF("text");
            System.out.println(r.length() + " " + r.getFilePointer());
            r.seek(4);
            System.out.println(r.readLong() + " " + r.readUTF() + " " + r.read());
            r.seek(20);
            r.write(7);
            System.out.println(r.length());
            r.setLength(5);
            System.out.println(r.length() + " " + r.getFilePointer());
            r.setLength(8);
            r.seek(0);
            byte[] all = new byte[8];
            r.readFully(all);
            System.out.println(Arrays.toString(all));
            try {
                r.readInt();
            } catch (EOFException e) {
                fails("end", e);
            }
            r.getFD().sync();
        }

        try {
            new FileInputStream("/tmp/streams/nope").close();
        } catch (IOException e) {
            fails("absent", e);
        }
        try {
            new FileInputStream(dir).close();
        } catch (IOException e) {
            fails("directory", e);
        }
        try {
            new FileOutputStream("/tmp/streams/nope/x").close();
        } catch (IOException e) {
            fails("no directory", e);
        }
        try {
            new RandomAccessFile("/tmp/streams/nope", "r").close();
        } catch (IOException e) {
            fails("only to read", e);
        }
        FileInputStream closed = new FileInputStream(f);
        closed.close();
        closed.close();
        try {
            closed.read();
        } catch (IOException e) {
            fails("closed", e);
        }

        File c = new File(dir, "c");
        System.out.println(f.renameTo(c) + " " + f.exists() + " " + c.length() + " " + f.renameTo(c));
        String[] names = dir.list();
        Arrays.sort(names);
        System.out.println(Arrays.toString(names) + " " + c.list());
        System.out.println(c.setLastModified(86_400_000L) + " " + c.lastModified());
        System.out.println(new File("/tmp/./streams/../streams/c").getCanonicalPath());
        System.out.println(dir.delete() + " " + c.delete() + " " + c.delete() + " " + new File(dir, "b").delete());

        // Whoever has it open still has it, after its name went to another.
        File d = new File(dir, "d");
        try (FileOutputStream out = new FileOutputStream(d); FileInputStream in = new FileInputStream(d)) {
            out.write(1);
            System.out.println(d.delete() + " " + d.exists());
            try (FileOutputStream other = new FileOutputStream(d)) {
                other.write(new byte[] {5, 6});
            }
            out.write(2);
            System.out.println(in.read() + " " + in.read() + " " + in.read() + " " + d.length());
        }
        System.out.println(d.delete() + " " + dir.delete() + " " + dir.exists());
    }
}
