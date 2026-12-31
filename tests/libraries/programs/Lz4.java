import java.util.*;
import net.jpountz.lz4.*;
import net.jpountz.xxhash.XXHashFactory;

/** Packing in Java, without its native code. */
public class Lz4 {
    public static void main(String[] a) throws Exception {
        byte[] b = new byte[50_000]; Random r = new Random(1); for (int i = 0; i < b.length; i++) b[i] = (byte) (r.nextInt(4) + 'a');
        LZ4Factory f = LZ4Factory.fastestJavaInstance();
        byte[] c = f.fastCompressor().compress(b), h = f.highCompressor().compress(b);
        System.out.println(f + " " + c.length + " " + h.length + " " + Arrays.equals(b, f.safeDecompressor().decompress(c, b.length)));
        System.out.println(Integer.toHexString(XXHashFactory.fastestJavaInstance().hash32().hash(b, 0, b.length, 7)));
        var o = new java.io.ByteArrayOutputStream(); try (var z = new LZ4FrameOutputStream(o)) { z.write(b); }
        System.out.println(new LZ4FrameInputStream(new java.io.ByteArrayInputStream(o.toByteArray())).readAllBytes().length);
        System.out.println(LZ4Factory.fastestInstance().fastDecompressor().decompress(c, b.length).length);
    }
}
