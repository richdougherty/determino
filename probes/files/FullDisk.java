// flags: ; seconds: 400
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.file.StandardOpenOption.*;

/** What a program sees when the disk is full or nearly: on a small volume of its own, ext4, APFS or NTFS. */
public class FullDisk {
    interface Step { Object run() throws Exception; }

    static final String OS = System.getProperty("os.name");
    static Path at;

    static String tell(String... command) throws Exception {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String said = new String(p.getInputStream().readAllBytes()).trim();
        if (!p.waitFor(120, TimeUnit.SECONDS) || p.exitValue() != 0) System.out.println(List.of(command) + " " + said);
        return said;
    }

    static void volume() throws Exception {
        Path image = Files.createTempDirectory("full");
        if (OS.startsWith("Mac")) {
            tell("hdiutil", "create", "-size", "40m", "-fs", "APFS", "-volname", "fulldisk", image + "/a.dmg");
            tell("hdiutil", "attach", image + "/a.dmg");
            at = Path.of("/Volumes/fulldisk");
        } else if (OS.startsWith("Windows")) {
            Path script = image.resolve("make.txt");
            Files.writeString(script, "create vdisk file=\"" + image.resolve("a.vhdx") + "\" maximum=60 type=expandable\r\nattach vdisk\r\n"
                    + "create partition primary\r\nformat fs=ntfs quick label=full\r\nassign letter=X\r\n");
            tell("diskpart", "/s", script.toString());
            at = Path.of("X:\\");
        } else {
            tell("sh", "-c", "cd " + image + " && dd if=/dev/zero of=a bs=1M count=40 status=none && mkfs.ext4 -q -m 0 a && mkdir m && sudo mount -o loop a m && sudo chmod 777 m");
            at = image.resolve("m");
        }
    }

    static void say(String what, Step s) {
        String told;
        try {
            told = String.valueOf(s.run());
        } catch (Throwable e) {
            told = e.getClass().getName() + " \"" + e.getMessage() + "\"";
        }
        System.out.println("  " + what + ": " + told);
    }

    static long size(String name) {
        return at.resolve(name).toFile().length();
    }

    static long free() throws Exception {
        return Files.getFileStore(at).getUsableSpace();
    }

    /** Takes all room there is, with smaller and smaller writes. Says how the first of each size that doesn't go well ends. */
    static void fill(String name, boolean tells) throws Exception {
        try (FileChannel c = FileChannel.open(at.resolve(name), CREATE, WRITE, APPEND)) {
            for (int each = 1 << 20; each >= 1; each /= each > 4096 ? 16 : 4096) {
                String how = "";
                for (int i = 0; i < 5000 && how.isEmpty(); i++) {
                    try {
                        int n = c.write(ByteBuffer.allocate(each));
                        if (n < each) how = "wrote " + n;
                    } catch (Exception e) {
                        how = e.toString();
                    }
                }
                if (tells) System.out.println("  by " + each + ": " + how + ", " + c.size() + " in all, free " + free());
            }
            say("force", () -> { c.force(true); return "goes well"; });
        }
    }

    /** So many bytes are free again, more or less. */
    static void room(int bytes) throws Exception {
        try (RandomAccessFile f = new RandomAccessFile(at.resolve("fill").toFile(), "rw")) {
            f.setLength(f.length() - bytes);
            f.getFD().sync();
        }
        Thread.sleep(3000);
        System.out.println("Room for " + bytes + ": free " + free());
    }

    public static void main(String[] args) throws Exception {
        volume();
        System.out.println(OS + ", " + Files.getFileStore(at) + " " + Files.getFileStore(at).type() + ", free " + free());
        Files.write(at.resolve("old"), new byte[100_000]);
        Files.writeString(at.resolve("small"), "small");
        System.out.println("Filled by a channel");
        fill("fill", true);

        System.out.println("On the full disk");
        say("an empty file", () -> { Files.createFile(at.resolve("empty")); return "is made"; });
        say("one byte in it", () -> { Files.write(at.resolve("empty"), new byte[1]); return size("empty"); });
        say("its length", () -> size("empty"));
        say("5000 bytes by a stream into a new file", () -> { try (var o = new FileOutputStream(at.resolve("new").toFile())) { o.write(new byte[5000]); } return "goes well"; });
        say("its length", () -> size("new"));
        say("over what is there already, by a channel", () -> { try (FileChannel c = FileChannel.open(at.resolve("old"), WRITE)) { int n = c.write(ByteBuffer.wrap("other".repeat(4000).getBytes())); c.force(true); return n; } });
        say("over a small file's bytes", () -> { try (FileChannel c = FileChannel.open(at.resolve("small"), WRITE)) { return c.write(ByteBuffer.wrap("SMALL".getBytes())); } });
        say("setLength to 10 MB", () -> { try (var f = new RandomAccessFile(at.resolve("long").toFile(), "rw")) { f.setLength(10_000_000); return f.length(); } });
        say("and a byte at 5 MB of it", () -> { try (var f = new RandomAccessFile(at.resolve("long").toFile(), "rw")) { f.seek(5_000_000); f.write(1); return f.length(); } });
        say("a byte at 5 MB of an empty one", () -> { try (var f = new RandomAccessFile(at.resolve("far").toFile(), "rw")) { f.seek(5_000_000); f.write(1); return f.length(); } });
        say("a directory", () -> { int n = 0; try { for (; n < 200; n++) Files.createDirectory(at.resolve("d" + n)); } catch (Exception e) { return n + " and then " + e; } return n + " of them"; });
        say("a move over another", () -> { Files.writeString(at.resolve("small2"), ""); Files.move(at.resolve("small2"), at.resolve("small"), StandardCopyOption.ATOMIC_MOVE); return "goes well"; });
        say("a copy", () -> { Files.copy(at.resolve("old"), at.resolve("copy")); return size("copy"); });
        say("is there one", () -> Files.exists(at.resolve("copy")) + " " + size("copy"));
        say("a write of nothing", () -> { try (FileChannel c = FileChannel.open(at.resolve("old"), WRITE, APPEND)) { return c.write(ByteBuffer.allocate(0)); } });

        for (int i = 0; i < 200; i++) Files.deleteIfExists(at.resolve("d" + i));
        for (String n : List.of("new", "long", "far", "copy", "small2", "empty")) Files.deleteIfExists(at.resolve(n));
        room(300_000);
        say("100 bytes by a channel", () -> { try (FileChannel c = FileChannel.open(at.resolve("s"), CREATE, WRITE)) { return c.write(ByteBuffer.allocate(100)); } });
        say("1 MB by a channel", () -> { try (FileChannel c = FileChannel.open(at.resolve("a"), CREATE, WRITE)) { return c.write(ByteBuffer.allocate(1 << 20)); } });
        say("its length", () -> size("a") + ", free " + free());
        Files.deleteIfExists(at.resolve("a"));
        room(1);
        say("1 MB by a stream", () -> { try (var o = new FileOutputStream(at.resolve("b").toFile())) { o.write(new byte[1 << 20]); } return "goes well"; });
        say("its length", () -> size("b") + ", free " + free());
        Files.deleteIfExists(at.resolve("b"));
        room(1);
        say("1 MB by eight buffers", () -> { ByteBuffer[] all = new ByteBuffer[8]; for (int i = 0; i < 8; i++) all[i] = ByteBuffer.allocate(1 << 17); try (FileChannel c = FileChannel.open(at.resolve("c"), CREATE, WRITE)) { return c.write(all); } });
        say("its length", () -> size("c") + ", free " + free());
        Files.deleteIfExists(at.resolve("c"));
        room(1);
        say("Files.write of 1 MB", () -> Files.write(at.resolve("d"), new byte[1 << 20]));
        say("its length", () -> size("d") + ", free " + free());
        fill("fill", false);
        System.out.println("Full again");
        say("a mapping that makes the file longer", () -> {
            try (FileChannel c = FileChannel.open(at.resolve("mapped"), CREATE, READ, WRITE)) {
                MappedByteBuffer b = c.map(FileChannel.MapMode.READ_WRITE, 0, 100_000);
                System.out.println("  is made, and the file has " + c.size());
                System.out.flush();
                b.put(50_000, (byte) 1);
                System.out.println("  a store in it goes well");
                b.force();
                return "and its force";
            }
        });
    }
}
