import java.lang.invoke.*;
import java.lang.constant.*;
import java.util.*;
import java.util.function.*;
import java.io.*;
/** What the compiler makes invokedynamic for, beyond the plain cases; hidden classes. */
public class Dyn {
    interface Marked extends Function<Object, String>, Serializable {}
    enum Color { RED, GREEN }
    sealed interface T permits A, B {}
    record A(int x, long[] y) implements T {}
    record B(String s, A a, float f) implements T {}
    static String sw(Object o) {
        return switch (o) {
            case null -> "null";
            case Integer i when i > 10 -> "big " + i;
            case Integer i -> "int " + i;
            case Color c when c == Color.RED -> "red";
            case Color c -> "color " + c;
            case B(String s, A(int x, var y), float f) -> s + x + y.length + f;
            case A a -> "A" + a.x();
            default -> o.getClass().getSimpleName();
        };
    }
    static String en(Color c) { return switch (c) { case RED -> "r"; case GREEN -> "g"; }; }
    static class Kept { public static String hello(Object o) { return "hidden " + o; } }
    public static void main(String[] args) throws Throwable {
        Marked m = o -> "m" + o; System.out.println(m.apply(3));
        Runnable r = (Runnable & Serializable) () -> System.out.println("ran " + args.length); r.run();
        Comparator<String> c = Comparator.comparing((Function<String, Integer> & Serializable) String::length); System.out.println(c.compare("a", "bb"));
        DoubleUnaryOperator w = Dyn::half; System.out.println(w.applyAsDouble(3));
        IntToLongFunction g = Dyn::same; System.out.println(g.applyAsLong(7));
        Function<Integer, Object> boxed = Dyn::same; System.out.println(boxed.apply(8));
        ToDoubleFunction<Integer> td = i -> i; System.out.println(td.applyAsDouble(4));
        for (Object o : new Object[] {null, 5, 50, Color.RED, Color.GREEN, new A(1, null), new B("s", new A(2, new long[3]), 1f), "t"}) System.out.println(sw(o));
        System.out.println(en(Color.GREEN) + new B("q", null, 2f) + new A(3, null).equals(new A(3, null)));
        String all = "" + 1 + 'c' + 2L + 3f + 4d + true + null + (byte) 5 + args + Color.RED;
        System.out.println(all.replaceAll("@\\w+", "@"));
        byte[] of; try (InputStream in = Dyn.class.getResourceAsStream("Dyn$Kept.class")) { of = in.readAllBytes(); }
        MethodHandles.Lookup l = MethodHandles.lookup().defineHiddenClass(of, true, MethodHandles.Lookup.ClassOption.NESTMATE);
        Class<?> k = l.lookupClass();
        System.out.println(k.isHidden() + " " + k.getName().startsWith("Dyn$Kept/0x") + " " + (k != Kept.class) + " " + (k.getNestHost() == Dyn.class));
        System.out.println(l.findStatic(k, "hello", MethodType.methodType(String.class, Object.class)).invoke("x"));
        System.out.println(k.getMethod("hello", Object.class).invoke(null, 9));
        MethodHandles.Lookup data = MethodHandles.lookup().defineHiddenClassWithClassData(of, List.of(1, 2), true);
        System.out.println((Object) MethodHandles.classData(data, "_", List.class));
        Class<?> plain = Class.forName("Dyn$Color"); System.out.println(plain.isHidden() + " " + T.class.isSealed() + Arrays.toString(T.class.getPermittedSubclasses()));
        System.out.println(MethodHandleProxies.asInterfaceInstance(IntBinaryOperator.class, MethodHandles.lookup().findStatic(Math.class, "max", MethodType.methodType(int.class, int.class, int.class))).applyAsInt(4, 9));
    }
    static double half(double d) { return d / 2; }
    static int same(int i) { return i; }
}
