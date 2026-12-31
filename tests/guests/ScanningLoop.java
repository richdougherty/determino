import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Reads an array, a string and what was compressed, each long enough for the reads or writes to be a loop of their own. */
public class ScanningLoop {
    public static void main(String[] args) throws Exception {
        byte[] bytes = new byte[50_000], packed = new byte[1000];
        CRC32 sum = new CRC32();
        Deflater deflater = new Deflater();
        deflater.setInput(bytes);
        deflater.finish();
        Inflater inflater = new Inflater();
        inflater.setInput(packed, 0, deflater.deflate(packed));
        String text = new String(bytes, "ISO-8859-1");
        sum.update(bytes, 0, 50_000);
        System.out.println(text.hashCode());
        inflater.inflate(bytes);
        System.out.println(sum.getValue());
    }
}
