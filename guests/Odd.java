import java.lang.reflect.*;
import java.util.*;

/** Arrays by reflection: their modifiers, their names, and which there can't be; and texts, numbers and casts that are odd. */
public class Odd {
    private static class Hid {} protected static class Pro {} static class Pack {} interface I {} private enum E { A }
    static abstract class Abs {}
    static volatile int nan = 0x7f812345; static volatile long wide = 0x7ff0123456789abcL;
    static int finals;
    public static void main(String[] a) throws Throwable {
        String one = new String(new char[] {'a', '\ud800'}), two = new String(new char[] {'a', '\ud800'}), three = new String(new char[] {'a', '\ud801'});
        System.out.println((one.intern() == two.intern()) + " " + (one.intern() == three.intern()) + " " + (one.intern() == "a\ud800") + " " + (int) one.intern().charAt(1) + " " + ("a\ud801" == three.intern()) + " " + ("a?" == one.intern()));
        System.out.println(("\0b" == new String(new char[] {0, 'b'}).intern()) + " " + "\0b".length());
        for (Class<?> c : new Class<?>[] {Hid.class, Pro.class, Pack.class, I.class, E.class, Abs.class, int.class, Odd.class, Hid[].class, Pro[].class, Pack[].class, I[][].class, E[].class, Abs[].class, int[].class, Odd[].class, Map.Entry[].class})
            System.out.println(c + " " + Modifier.toString(c.getModifiers()) + " " + Integer.toHexString(c.getModifiers()));
        System.out.println(Integer.toHexString(Float.floatToRawIntBits(Float.intBitsToFloat(nan))) + " " + Long.toHexString(Double.doubleToRawLongBits(Double.longBitsToDouble(wide))));
        System.out.println(Long.toHexString(Double.doubleToRawLongBits((double) Float.intBitsToFloat(nan))) + " " + Integer.toHexString(Float.floatToRawIntBits((float) Double.longBitsToDouble(wide))));
        System.out.println(Long.toHexString(Double.doubleToRawLongBits((double) Float.intBitsToFloat(nan | 1 << 31))) + " " + Integer.toHexString(Float.floatToRawIntBits((float) Double.longBitsToDouble(wide | 1L << 63))));
        try { new Object().notify(); } catch (IllegalMonitorStateException e) { System.out.println(e.getMessage()); }
        try { new Object().wait(1); } catch (IllegalMonitorStateException e) { System.out.println(e.getMessage()); }
        for (Object o : new Object[] {new int[0], new Odd[0], new Hid[0][0]}) {
            Class<?> c = o.getClass(); System.out.println(c.getSuperclass() + " " + Arrays.toString(c.getInterfaces()) + " " + c.getPackageName() + " " + c.getSimpleName() + " " + c.getTypeName() + " " + c.isSynthetic() + " " + c.isMemberClass() + " " + c.getEnclosingClass() + " " + c.getDeclaredMethods().length + " " + c.isAnonymousClass());
        }
        try { Object[] x = new Integer[1]; x[0] = "s"; } catch (ArrayStoreException e) { System.out.println(e); }
        try { Object x = new Hid[0]; var y = (Pro[]) x; } catch (ClassCastException e) { System.out.println(e.getMessage().replaceAll("@[0-9a-f]+", "@")); }
        try { int[] x = new int[-1]; } catch (NegativeArraySizeException e) { System.out.println(e); }
        try { Array.newInstance(void.class, 1); } catch (IllegalArgumentException e) { System.out.println(e); }
        try { Array.newInstance(int.class, new int[256]); } catch (IllegalArgumentException e) { System.out.println(e); }
        try { Class.forName("[Lnone;"); } catch (ClassNotFoundException e) { System.out.println(e); }
        try { Class.forName("int"); } catch (ClassNotFoundException e) { System.out.println(e); }
        try { Class.forName("java/lang/String"); } catch (Throwable e) { System.out.println(e); }
        System.out.println(Class.forName("[[I") + " " + (Class.forName("[[Ljava.lang.String;") == String[][].class));
        System.out.println(Math.min(-0.0f, 0.0f) + " " + (5.5 % -2.5) + " " + (-5.5f % 2.5f) + " " + (1.0 % 0) + " " + (int) Double.NaN + " " + (long) 1e30 + " " + (int) (char) -1.5 + " " + (byte) 300.7 + " " + (Integer.MIN_VALUE / -1) + " " + (Long.MIN_VALUE % -1) + " " + (1 << 33) + " " + (1L << 65) + " " + (-1 >>> 33) + " " + (float) Long.MAX_VALUE + " " + (float) 16777217 + " " + (float) 1e-46 + " " + (float) 1.17549429e-38);
        named();
        nested();
    }

    static void t(String n, ClassLoader l) { try { System.out.println(Class.forName(n, false, l)); } catch (Throwable t) { System.out.println(n + " -> " + t + " cause " + t.getCause()); } }

    static void named() throws Exception {
        ClassLoader app = Odd.class.getClassLoader(), pl = app.getParent();
 for (ClassLoader l : new ClassLoader[] {app, pl, null, new ClassLoader(app) {}}) for (String n : new String[] {"[Lnone;", "[[Lno.ne;", "no.ne", "[Lnone", "[none;", "[", "", "[Q", "[LOdd;", "[[J", "F;", "[V", "[L;", "[Lno/ne;"}) t(n, l);
 Class<?> c = int.class; for (int i = 0; i < 255; i++) c = Array.newInstance(c, 0).getClass(); System.out.println(c.getName().length()); try { Array.newInstance(c, 0); } catch (Throwable t) { System.out.println(t); } try { c.arrayType(); } catch (Throwable t) { System.out.println(t); }
 try { System.out.println(Class.forName("[".repeat(256) + "I")); } catch (Throwable t) { System.out.println(t.getClass() + " " + t.getMessage().length()); }
    }

    static void nested() {
        int[] d = new int[256]; java.util.Arrays.fill(d, 1); int n=0; for (Object[] q : new Object[][] {{int.class, new int[256]}, {int.class, d}, {int.class, new int[0]}, {void.class, new int[]{1}}, {int[].class, new int[255]}, {int[].class, new int[254]}, {null, new int[1]}, {int.class, null}, {int.class, new int[]{1,-1}}, {int.class, new int[]{0,-1}}}) try { System.out.println(n++ + " " + Array.newInstance((Class<?>) q[0], (int[]) q[1]).getClass().getName().length()); } catch (Throwable t) { System.out.println(t); }
    }
}
