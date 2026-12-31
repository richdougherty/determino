import java.io.*;
import java.util.*;
import org.apache.commons.compress.archivers.tar.*;
import org.apache.commons.compress.compressors.bzip2.*;
import org.apache.commons.compress.compressors.gzip.*;
import org.apache.commons.compress.compressors.lz4.*;

public class CommonsCompress {
    public static void main(String[] a) throws Exception {
        byte[] text = "the same again and again, ".repeat(200).getBytes();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(o)) {
            for (int i = 0; i < 3; i++) {
                TarArchiveEntry e = new TarArchiveEntry("d/f" + i);
                e.setSize(text.length); e.setModTime(0); t.putArchiveEntry(e); t.write(text); t.closeArchiveEntry();
            }
        }
        byte[] tar = o.toByteArray();
        System.out.println(tar.length);
        for (int k = 0; k < 3; k++) {
            ByteArrayOutputStream z = new ByteArrayOutputStream();
            try (OutputStream s = k == 0 ? new BZip2CompressorOutputStream(z) : k == 1 ? new GzipCompressorOutputStream(z) : new FramedLZ4CompressorOutputStream(z)) { s.write(tar); }
            var in = new ByteArrayInputStream(z.toByteArray());
            try (InputStream s = k == 0 ? new BZip2CompressorInputStream(in) : k == 1 ? new GzipCompressorInputStream(in) : new FramedLZ4CompressorInputStream(in); TarArchiveInputStream t = new TarArchiveInputStream(s)) {
                int n = 0;
                for (TarArchiveEntry e; (e = t.getNextEntry()) != null; ) if (Arrays.equals(t.readAllBytes(), text)) n++;
                System.out.println((z.size() < tar.length / 10) + " " + n);
            }
        }
    }
}
