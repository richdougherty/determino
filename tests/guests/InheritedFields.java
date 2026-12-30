import java.lang.reflect.Field;
import java.util.stream.*;
import java.util.*;
/** The public fields that a class has and inherits, in the order in which reflection gives them. */
public class InheritedFields {
  interface I { int x = 1; int i = 2; }
  interface J extends I { int j = 3; int j2 = 4; }
  interface K { int k = 5; int x = 6; }
  interface L extends K, J { int l = 7; }
  interface M { int m = 1; }
  static class A implements M { public int x; public static int s; public int a; int hidden; }
  static class B extends A implements J { public int b; public static int bs; public int x2; }
  static class C extends B implements K { public int c; public int a; }
  static class D extends A implements L, I { public int d; }
  static class E extends A implements I { }
  static abstract class F implements K, J, M { public int f; }
  static class G extends F implements I { public int g; }
  public static void main(String[] a) throws Exception {
    for (Class<?> c : List.of(I.class, J.class, L.class, A.class, B.class, C.class, D.class, E.class, F.class, G.class, int[].class, int.class)) {
      System.out.println(c.getSimpleName() + ": " + Stream.of(c.getFields()).map(f -> f.getDeclaringClass().getSimpleName() + "." + f.getName()).collect(Collectors.joining(" ")));
      try { Field f = c.getField("x"); System.out.println("  x of " + f.getDeclaringClass().getSimpleName()); } catch (NoSuchFieldException e) { System.out.println("  " + e.getMessage()); }
    }
  }
}
