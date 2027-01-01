import java.lang.reflect.*;
/** What reflection gives for a primitive, and what it says of arguments that don't fit. */
public class InvokedBoxes {
  static class C { static { System.out.println("C"); } public static int f(int x){return x;} void g(){} }
  static class D { static { System.out.println("D"); } void g(){} void h(int i){} }
  public static void main(String[] a) throws Exception {
    Method m = C.class.getDeclaredMethod("f", int.class); m.setAccessible(true);
    try { m.invoke(null,(Object)null); } catch(Exception e){ System.out.println(e); }
    try { m.invoke(null,"x"); } catch(Exception e){ System.out.println(e); }
    Method n = Integer.class.getMethod("intValue"); System.out.println(n.invoke(5)==n.invoke(5));
    Method b = Boolean.class.getMethod("booleanValue"); System.out.println(b.invoke(true)==Boolean.TRUE);
    System.out.println(Array.get(new int[]{5},0)==Array.get(new int[]{5},0));
    Method g = D.class.getDeclaredMethod("g"); g.setAccessible(true);
    try { g.invoke(null); } catch(Exception e){ System.out.println(e); }
    Method h = D.class.getDeclaredMethod("h",int.class); 
    try { h.invoke(null); } catch(Exception e){ System.out.println(e); }
  }
}
