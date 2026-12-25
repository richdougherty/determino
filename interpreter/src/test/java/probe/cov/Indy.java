package probe.cov;

import java.util.function.*;

/** invokedynamic shapes: pattern switch, enum switch on a sealed type, capturing lambdas, serializable lambdas, string concat of every kind. */
public class Indy {
    sealed interface S permits A, B, C {}
    record A(int x) implements S {}
    record B(String s) implements S {}
    enum C implements S { ONE, TWO }
    static String sw(Object o) {
        return switch (o) {
            case null -> "null";
            case A a when a.x() > 5 -> "bigA";
            case A a -> "A" + a.x();
            case B(String s) -> "B" + s;
            case C c -> "C" + c;
            case Integer i -> "int" + i;
            case String s -> "str" + s.length();
            default -> "other";
        };
    }
    interface Ser extends java.io.Serializable, Supplier<String> {}

    public static Object run() {
        StringBuilder b = new StringBuilder();
        for (Object o : new Object[] {null, new A(9), new A(1), new B("q"), C.TWO, 3, "abc", 2.0}) b.append(sw(o)).append(',');
        int base = 10; long big = 1L << 40; double d = 2.5; char c = 'x'; boolean z = true; Object n = null; float fl = 1.5f; byte by = 3; short sh = 4;
        b.append("" + base + big + d + c + z + n + fl + by + sh + new A(2) + 'c' + 1 + 2).append(' ');
        IntBinaryOperator add = (x, y) -> x + y + base; Function<String, Integer> len = String::length; Supplier<StringBuilder> mk = StringBuilder::new; BiFunction<String, Integer, Character> at = String::charAt; Function<Integer, int[]> arr = int[]::new; Ser ser = () -> "ser" + base; UnaryOperator<String> up = String::toUpperCase; Runnable r = b::length; ToLongFunction<A> tl = A::x;
        r.run();
        b.append(add.applyAsInt(1, 2)).append(len.apply("four")).append(mk.get().append("m")).append(at.apply("xyz", 1)).append(arr.apply(3).length).append(ser.get()).append(up.andThen(s -> s + "!").apply("a")).append(tl.applyAsLong(new A(4))).append(' ');
        b.append(new A(1).equals(new A(1))).append(new B("s").hashCode() == new B("s").hashCode()).append(new B("t"));
        return b.toString();
    }
}
