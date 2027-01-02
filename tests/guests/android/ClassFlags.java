import java.lang.reflect.*;
public class ClassFlags { interface Mine {} static class S {} private static class P {} protected class Q {} enum E { A { void x(){} }, B } public @interface N {}
 static class Base { public void b(){} } public static class Pub extends Base { public int f; }
 static String flags(Class<?> c) throws Exception { Method m = Class.class.getMethod("getAccessFlags"); return c + " " + Integer.toHexString(c.getModifiers()) + " " + Integer.toHexString((Integer) m.invoke(c) & 0xffff); }
 public static void main(String[] a) throws Exception {
  Object p = Proxy.newProxyInstance(ClassFlags.class.getClassLoader(), new Class<?>[]{Runnable.class}, (x,y,z)->null);
  Runnable l = () -> {};
  for (Class<?> c : new Class<?>[]{Mine.class,S.class,P.class,Q.class,E.class,E.A.getClass(),E.B.getClass(),N.class,Pub.class,int.class,void.class,int[].class,S[].class,P[][].class,Mine[].class,N[].class,java.util.Map.Entry.class,java.util.Map.Entry[].class,String.class,String[].class,p.getClass(),l.getClass(),new Object(){}.getClass()})
   try { System.out.println(flags(c)); } catch (Throwable t) { System.out.println(t); }
  for (Field f : p.getClass().getDeclaredFields()) System.out.println(f + " " + f.getName());
  for (Method m : Pub.class.getMethods()) if (m.getName().equals("b")) System.out.println(m + " " + Integer.toHexString(m.getModifiers()));
 }}
