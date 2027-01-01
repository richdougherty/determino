/** The bits that a fused multiply-add and `rint` give for NaNs and infinities, and some sums rounded once. */
public class FusedNans {
  static void d(double a,double b,double c){ System.out.println(Long.toHexString(Double.doubleToRawLongBits(Math.fma(a,b,c)))); }
  static void f(float a,float b,float c){ System.out.println(Integer.toHexString(Float.floatToRawIntBits(Math.fma(a,b,c)))); }
  static double n(long l){ return Double.longBitsToDouble(0x7ff8000000000000L|l); }
  static float m(int l){ return Float.intBitsToFloat(0x7fc00000|l); }
  public static void main(String[] a) throws Exception {
    double i=Double.POSITIVE_INFINITY;
    d(i,1,-i); d(i,0,1); d(i,0,n(3)); d(n(1),1,1); d(1,n(2),1); d(1,1,n(3)); d(n(1),n(2),n(3)); d(n(1),n(2),1); d(n(1),1,n(3)); d(1,n(2),n(3)); d(Double.longBitsToDouble(0x7ff0000000000001L),1,1);
    d(0x1.0000000000001p0, 0x1.0000000000001p0, -0x1.0000000000002p0); d(0x1p-1000,0x1.8p-74,0x1p-1074); d(0x1.fffffffffffffp1023,2,-0x1.fffffffffffffp1023); d(-0.0,0,0.0); d(-0.0,1,-0.0);d(0x1p-537,0x1p-538,0x1p-1074);
    float j=Float.POSITIVE_INFINITY;
    f(j,1,-j); f(j,0,1); f(j,0,m(3)); f(m(1),m(2),m(3)); f(m(1),m(2),1); f(m(1),1,m(3)); f(1,m(2),m(3)); f(1,m(2),1);f(1,1,m(3));
    f(0x1.000002p0f,0x1.000002p0f,-0x1.000004p0f); f(0x1p-126f,0x1.8p-24f,0x1p-149f);
    System.out.println(Long.toHexString(Double.doubleToRawLongBits(Math.rint(Double.longBitsToDouble(0xfff0000000000001L)))));
  }
}
