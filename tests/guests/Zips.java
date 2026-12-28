import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Sums and compressed data, down to the bytes. */
public class Zips {
    static final byte[] TEXT = "she sells sea shells by the sea shore; the shells she sells are sea shells".getBytes();

    static String hex(byte[] b, int n) {
        return HexFormat.of().formatHex(b, 0, n);
    }

    static ByteBuffer direct(byte[] b) {
        return ByteBuffer.allocateDirect(b.length).put(b).flip();
    }

    static void sums() {
        for (var sum : new java.util.zip.Checksum[] {new CRC32(), new Adler32(), new CRC32C()}) {
            sum.update('a');
            long one = sum.getValue();
            sum.update(TEXT, 3, 20);
            sum.update(direct(TEXT).position(5));
            System.out.println(one + " " + sum.getValue());
        }
    }

    static void ways() throws DataFormatException {
        for (int level : new int[] {0, 1, 4, 6, 9}) {
            for (int strategy : new int[] {Deflater.DEFAULT_STRATEGY, Deflater.FILTERED, Deflater.HUFFMAN_ONLY}) {
                Deflater d = new Deflater(level, level == 4);
                d.setStrategy(strategy);
                d.setInput(level == 6 ? direct(TEXT) : ByteBuffer.wrap(TEXT));
                d.finish();
                byte[] out = new byte[200];
                int n = 0;
                if (level == 9) {
                    ByteBuffer to = ByteBuffer.allocateDirect(200);
                    while (!d.finished()) {
                        n += d.deflate(to);
                    }
                    to.flip().get(out, 0, n);
                } else {
                    // A little at a time.
                    while (!d.finished()) {
                        n += d.deflate(out, n, 30);
                    }
                }
                System.out.println(level + " " + strategy + " " + hex(out, n) + " " + d.getAdler() + " " + d.getTotalIn());
                d.end();
                Inflater i = new Inflater(level == 4);
                byte[] back = new byte[TEXT.length];
                if (level == 6) {
                    i.setInput(direct(out));
                    ByteBuffer to = ByteBuffer.allocateDirect(back.length);
                    i.inflate(to);
                    to.flip().get(back);
                } else {
                    i.setInput(out);
                    i.inflate(back);
                }
                System.out.println(Arrays.equals(back, TEXT) + " " + i.finished() + " " + i.getRemaining());
                i.end();
            }
        }
    }

    static void flushes() throws DataFormatException {
        Deflater d = new Deflater();
        Inflater i = new Inflater();
        byte[] out = new byte[200];
        byte[] back = new byte[200];
        for (int flush : new int[] {Deflater.NO_FLUSH, Deflater.SYNC_FLUSH, Deflater.FULL_FLUSH, Deflater.SYNC_FLUSH}) {
            d.setInput(TEXT);
            if (flush == Deflater.FULL_FLUSH) {
                d.setLevel(1);
            }
            int n = d.deflate(out, 0, out.length, flush);
            i.setInput(out, 0, n);
            int m = i.inflate(back);
            System.out.println(flush + " " + hex(out, n) + " " + m + " " + i.needsInput() + " " + d.needsInput());
        }
        d.reset();
        i.reset();
        System.out.println(d.getAdler() + " " + i.getAdler() + " " + d.getTotalOut());
        d.setDictionary("shells sea".getBytes());
        d.setInput(TEXT);
        d.finish();
        int n = d.deflate(out);
        i.setInput(out, 0, n);
        System.out.println(hex(out, n) + " " + i.inflate(back) + " " + i.needsDictionary() + " " + i.getAdler());
        try {
            i.setDictionary(TEXT);
        } catch (IllegalArgumentException e) {
            System.out.println(e);
        }
        i.setDictionary(direct("shells sea".getBytes()));
        System.out.println(i.inflate(back) + " " + i.finished());
        d.end();
        try {
            d.deflate(out);
        } catch (NullPointerException e) {
            System.out.println(e.getMessage());
        }
    }

    static void wrong() {
        for (String s : new String[] {"0000", "789d", "7f9c", "889c", "789c06", "789c0100000000", "789c05ffffffffff",
            "789c4b04000062006200", "789c4b030200", "789c4bfc0f"}) {
            Inflater i = new Inflater();
            byte[] in = HexFormat.of().parseHex(s);
            i.setInput(in);
            try {
                System.out.println(s + " " + i.inflate(new byte[20]) + " " + i.finished());
            } catch (DataFormatException e) {
                System.out.println(s + " " + e + " " + i.getTotalIn() + " " + i.getTotalOut() + " " + i.getRemaining());
                try {
                    i.setDictionary(in);
                } catch (IllegalArgumentException again) {
                    // It has the text of the earlier error.
                    System.out.println(again.getMessage());
                }
            }
        }
    }

    static void streams() throws IOException {
        byte[] much = new byte[5000];
        for (int i = 0; i < much.length; i++) {
            much[i] = (byte) (i * i >> 5);
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = new GZIPOutputStream(bytes)) {
            out.write(much);
        }
        System.out.println(bytes.size() + " " + Arrays.hashCode(bytes.toByteArray()));
        byte[] zipped = bytes.toByteArray();
        System.out.println(Arrays.equals(much, new GZIPInputStream(new ByteArrayInputStream(zipped)).readAllBytes()));
        zipped[zipped.length - 6]++;
        try {
            new GZIPInputStream(new ByteArrayInputStream(zipped)).readAllBytes();
        } catch (IOException e) {
            System.out.println(e);
        }
        bytes.reset();
        try (var out = new ZipOutputStream(bytes)) {
            out.setComment("all of it");
            for (int i = 0; i < 3; i++) {
                ZipEntry e = new ZipEntry("d/e" + i);
                e.setTimeLocal(java.time.LocalDateTime.of(2001, 2, 3, 4, 5, 6));
                if (i == 1) {
                    e.setMethod(ZipEntry.STORED);
                    e.setSize(TEXT.length);
                    CRC32 sum = new CRC32();
                    sum.update(TEXT);
                    e.setCrc(sum.getValue());
                }
                out.putNextEntry(e);
                out.write(TEXT);
                out.closeEntry();
            }
        }
        System.out.println(bytes.size() + " " + Arrays.hashCode(bytes.toByteArray()));
        try (var in = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                System.out.println(e + " " + e.getMethod() + " " + e.getSize() + " " + e.getTimeLocal() + " "
                    + new String(in.readAllBytes()).length() + " " + e.getCompressedSize());
            }
        }
    }

    public static void main(String[] args) throws Exception {
        sums();
        ways();
        flushes();
        wrong();
        streams();
    }
}
