import java.math.*; import java.util.*;
public class LargeNumbers { static void say(Object o) { String s = String.valueOf(o); System.out.println(s.length() > 120 ? s.length() + " " + s.hashCode() + " " + s.substring(0, 60) : s); }
  public static void main(String[] a) throws Exception {
  Random r = new Random(7); BigInteger one = BigInteger.ONE;
  for (int n : new int[]{1, 31, 32, 33, 64, 200, 511, 512, 513, 1024, 2049, 5000}) { BigInteger x = new BigInteger(n, r), y = new BigInteger(n / 2 + 1, r).add(one), z = new BigInteger(n, r).setBit(0);
    say(n + " " + x.signum()); say(x.multiply(y)); say(x.negate().multiply(z)); say(x.divide(y)); say(x.negate().mod(y)); say(Arrays.toString(x.negate().divideAndRemainder(y))); say(x.multiply(y).multiply(z).divide(y.negate())); say(x.pow(3)); say(x.multiply(x)); say(x.gcd(y.multiply(z)));
    if (n <= 1024) { say(x.modPow(y, z)); say(x.modPow(y, z.add(one))); say(x.negate().modPow(y, z)); try { say(y.modInverse(z)); say(x.modPow(y.negate(), z)); } catch (ArithmeticException e) { say(e); } }
    say(x.isProbablePrime(20)); }
  for (Runnable q : new Runnable[]{() -> say(one.shiftLeft(3000).divide(BigInteger.ZERO)), () -> say(one.mod(one.negate())), () -> say(one.modPow(one, BigInteger.ZERO)), () -> say(one.shiftLeft(3000).mod(BigInteger.ZERO)), () -> say(BigInteger.TEN.modPow(one.negate(), BigInteger.valueOf(4)))}) try { q.run(); } catch (ArithmeticException e) { say(e); }
  say(new BigDecimal("1").divide(new BigDecimal("7"), 700, RoundingMode.HALF_UP));  say(new BigInteger("9".repeat(3000)).multiply(new BigInteger("8".repeat(3000)))); say(new BigInteger("2").pow(20000).toString(36)); say(new BigInteger(300, 20, r)); say(BigInteger.probablePrime(64, r).bitLength()); say(one.shiftLeft(5000).subtract(one).multiply(one.shiftLeft(4000).add(one)).bitCount());
} }
