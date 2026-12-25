package probe.cov;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strings, formatting, parsing, big numbers, math. The transcendental functions are asked of StrictMath: Math's may
 * differ in the last place on a host whose JIT has its own (the interpreter steps the JDK's code, which is StrictMath's).
 */
public class Text {
    public static Object run() {
        StringBuilder b = new StringBuilder();
        b.append(String.format("%5d|%-5s|%x|%c|%b|%s|%08d|%o", 42, "ab", 255, 'z', true, 1.5, -42, 8)).append(' ');
        b.append(Integer.parseInt("-123") + Long.parseLong("9000000000") + Integer.parseInt("ff", 16)).append(' ').append(Double.parseDouble("1e-3")).append(' ').append(Integer.valueOf(127) == Integer.valueOf(127)).append(' ');
        try { Integer.parseInt("x1"); } catch (NumberFormatException e) { b.append(e.getMessage()).append(' '); }
        b.append(String.join(",", "a,b,,c".split(","))).append(' ').append("  hi ".strip()).append("ab".repeat(3)).append("Hello".chars().sum()).append(' ').append("hello".toUpperCase()).append("a-b".replace('-', '+')).append("abc".indexOf("c")).append("abc".compareTo("abd")).append("x".equals(null)).append("AbC".equalsIgnoreCase("aBc")).append(' ');
        b.append("héllo wörld ✓".length()).append("héllo".getBytes(java.nio.charset.StandardCharsets.UTF_8).length).append(new String(new byte[] {104, 105}, java.nio.charset.StandardCharsets.US_ASCII)).append("é".codePointAt(0)).append(' ');
        Matcher m = Pattern.compile("(\\w+)@(\\w+)\\.com").matcher("mail bob@example.com and al@x.com");
        while (m.find()) b.append(m.group(1)).append('/').append(m.group(2)).append(';');
        b.append("a1b22c333".replaceAll("[0-9]+", "#")).append("x y  z".split("\\s+").length).append("abc".matches("a.c")).append(' ');
        BigInteger f = BigInteger.ONE; for (int i = 1; i <= 30; i++) f = f.multiply(BigInteger.valueOf(i));
        b.append(f).append(' ').append(f.mod(BigInteger.valueOf(1000007))).append(' ').append(new BigInteger("123456789012345678901234567890").pow(3).bitLength()).append(' ');
        b.append(new BigDecimal("1.10").add(new BigDecimal("2.205")).setScale(2, java.math.RoundingMode.HALF_UP)).append(' ').append(new BigDecimal("10").divide(new BigDecimal("3"), 5, java.math.RoundingMode.DOWN)).append(' ');
        b.append(Math.sqrt(2)).append(' ').append(StrictMath.sin(1)).append(' ').append(StrictMath.cos(1)).append(' ').append(StrictMath.pow(2, 0.5)).append(' ').append(StrictMath.exp(1)).append(' ').append(StrictMath.log(10)).append(' ').append(StrictMath.atan2(1, 2)).append(' ').append(Math.floor(-1.5)).append(Math.ceil(-1.5)).append(Math.round(2.5)).append(Math.round(-2.5)).append(Math.rint(2.5)).append(' ');
        b.append(Math.abs(-0.0)).append(Math.max(1, 2)).append(Math.min(-0.0, 0.0)).append(Math.fma(2.0, 3.0, 1.0)).append(Math.multiplyHigh(1L << 62, 8)).append(StrictMath.hypot(3, 4)).append(StrictMath.cbrt(27)).append(StrictMath.tan(0.5)).append(StrictMath.log10(1000)).append(Math.signum(-2.0)).append(' ');
        b.append(Integer.bitCount(255)).append(Long.numberOfTrailingZeros(64)).append(Integer.reverse(1)).append(Integer.highestOneBit(100)).append(Long.reverseBytes(1L)).append(Integer.rotateLeft(1, 33)).append(Character.isDigit('7')).append(Character.toUpperCase('q')).append(' ');
        try { Math.addExact(Integer.MAX_VALUE, 1); } catch (ArithmeticException e) { b.append(e.getMessage()).append(' '); }
        b.append(Double.toString(1e21)).append(Float.toString(1.1f)).append(Double.toString(100.0)).append(Long.toString(-255, 16)).append(Integer.toHexString(-1)).append(Double.toHexString(1.0)).append(' ');
        b.append(String.valueOf(new char[] {'o', 'k'})).append(new StringBuilder("abc").reverse().insert(1, 42).deleteCharAt(0)).append("%d%%".formatted(5)).append(String.format(java.util.Locale.ROOT, "%X %10s", 255, "r")).append(' ').append("abc".hashCode()).append(' ').append(java.util.Objects.hash(1, "a", null)).append(' ').append(java.util.Arrays.hashCode(new int[] {1, 2}));
        return b.toString();
    }
}
