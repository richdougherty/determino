import java.nio.*; import java.util.*;
public class Memories { public static void main(String[] a) {
  for (ByteOrder o : new ByteOrder[]{ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) for (boolean direct : new boolean[]{true,false}) {
    ByteBuffer b = (direct ? ByteBuffer.allocateDirect(96) : ByteBuffer.allocate(96)).order(o);
    b.put((byte)1).putShort((short)0x1234).putChar('\u20ac').putInt(0x12345678).putLong(0x1122334455667788L).putFloat(1.5f).putDouble(Math.PI).put(new byte[]{9,8,7});
    System.out.println(o + " " + direct + " " + b.position()); ((Buffer) b).flip(); byte[] all = new byte[b.remaining()]; b.duplicate().get(all); System.out.println(Arrays.toString(all));
    b.order(o); ByteBuffer c = b.duplicate().order(o); System.out.println(c.get() + " " + c.getShort() + " " + c.getChar() + " " + c.getInt() + " " + Long.toHexString(c.getLong()) + " " + c.getFloat() + " " + c.getDouble() + " " + c.get());
    ByteBuffer d = (direct ? ByteBuffer.allocateDirect(64) : ByteBuffer.allocate(64)).order(o);
    long[] l = {1, -2, 0x0102030405060708L}; d.asLongBuffer().put(l, 0, 3); long[] l2 = new long[3]; d.asLongBuffer().get(l2); System.out.println(Arrays.toString(l2) + " " + d.get(23) + d.get(16));
    int[] n = {5, -6, 0x01020304, 9}; d.asIntBuffer().put(n, 1, 3); int[] n2 = new int[4]; d.asIntBuffer().get(n2, 0, 4); System.out.println(Arrays.toString(n2));
    short[] s = {5, -6, 0x0102}; d.asShortBuffer().put(s); short[] s2 = new short[3]; d.asShortBuffer().get(s2); System.out.println(Arrays.toString(s2));
    char[] h = {'a', '\u00e9', '\ud800'}; d.asCharBuffer().put(h); char[] h2 = new char[3]; d.asCharBuffer().get(h2); System.out.println((int) h2[0] + " " + (int) h2[1] + " " + (int) h2[2] + " " + d.asCharBuffer().get(2));
    float[] f = {1, Float.NaN, -0f}; d.asFloatBuffer().put(f); float[] f2 = new float[3]; d.asFloatBuffer().get(f2); System.out.println(Arrays.toString(f2));
    double[] e = {1, Double.NaN, -0d}; d.asDoubleBuffer().put(e); double[] e2 = new double[3]; d.asDoubleBuffer().get(e2); System.out.println(Arrays.toString(e2));
    ((Buffer) d).position(3); d.put(b.duplicate()); System.out.println(d.position() + " " + d.hashCode() + " " + d.compareTo(b)); ((Buffer) d).position(2); d.limit(20); d.compact(); System.out.println(d + " " + d.get(0) + d.get(1) + d.get(2)); ByteBuffer g = d.slice(); System.out.println(g + " " + g.get(5) + " " + g.isDirect());
  }
  System.getenv().keySet().stream().filter(k -> k.startsWith("ANDROID") || k.equals("PATH") || k.endsWith("_STORAGE") || k.startsWith("ASEC")).sorted().forEach(k -> System.out.println(k + "=" + System.getenv(k)));
} }
