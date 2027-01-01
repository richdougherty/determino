/** The bits of a remainder where an operand isn't a number, or infinite, or 0. Java leaves them open. */
public class Remainders {
    static final long[] DOUBLES = {
        0x7ff8000000000000L, 0xfff8000000000001L, 0x7ff8000000000123L, 0xfff8000000000456L, 0x7ff0000000000001L,
        0xfff4000000000777L, 0x3ff0000000000000L, 0xbff0000000000000L, 0x7ff0000000000000L, 0xfff0000000000000L, 0L
    };
    static final int[] FLOATS = {
        0x7fc00000, 0xffc00001, 0x7fc00123, 0xffc00456, 0x7f800001, 0xffa00777, 0x3f800000, 0xbf800000, 0x7f800000,
        0xff800000, 0
    };

    public static void main(String[] args) {
        for (long a : DOUBLES) {
            StringBuilder line = new StringBuilder(Long.toHexString(a)).append(" %");
            for (long b : DOUBLES) {
                double rest = Double.longBitsToDouble(a) % Double.longBitsToDouble(b);
                line.append(' ').append(Long.toHexString(Double.doubleToRawLongBits(rest)));
            }
            System.out.println(line);
        }
        for (int a : FLOATS) {
            StringBuilder line = new StringBuilder(Integer.toHexString(a)).append(" %");
            for (int b : FLOATS) {
                float rest = Float.intBitsToFloat(a) % Float.intBitsToFloat(b);
                line.append(' ').append(Integer.toHexString(Float.floatToRawIntBits(rest)));
            }
            System.out.println(line);
        }
    }
}
