package watched;

/** Expressions, and what each of them is in Java: a real JVM prints that, and a debugger evaluates them in {@link #main} at {@link #here}. */
public class Meanings extends Labelled {
    static String label = "ours";

    static class Parent {
        int shared = 33;

        String says() {
            return "parent";
        }
    }

    static class Child extends Parent {
        int shared = 44;
        int only = 6;

        @Override
        String says() {
            return "child";
        }
    }

    static String takes(int n) {
        return "int";
    }

    static String takes(long n) {
        return "long";
    }

    static String takes(Integer n) {
        return "Integer";
    }

    static String takes(Object o) {
        return "Object";
    }

    static String takes(int... all) {
        return "all " + all.length;
    }

    static void here() {}

    static void says(String expression, Object value) {
        System.out.println(expression + " -> " + value);
    }

    public static void main(String[] args) {
        int n = 5, zero = 0, max = 2147483647;
        byte small = 3;
        boolean one = true, off = false;
        Integer boxed = 7;
        Long far = 1L << 40, far2 = 1L << 40;
        String[] names = {"x", "yz"};
        Child child = new Child();
        Parent parent = child;
        here();
        says("(true ? 7 : 2L) / 2", (true ? 7 : 2L) / 2);
        says("(true ? 1 : 2.0) / 2", (true ? 1 : 2.0) / 2);
        says("(one ? max : 0L) + 1", (one ? max : 0L) + 1);
        says("takes(one ? 1 : 2L)", takes(one ? 1 : 2L));
        says("takes(3)", takes(3));
        says("takes(3L)", takes(3L));
        says("takes('c')", takes('c'));
        says("takes(small)", takes(small));
        says("takes(boxed)", takes(boxed));
        says("takes((Object) boxed)", takes((Object) boxed));
        says("takes(1, 2)", takes(1, 2));
        says("takes()", takes());
        says("boxed == 7", boxed == 7);
        says("boxed == Integer.valueOf(7)", boxed == Integer.valueOf(7));
        says("far == far2", far == far2);
        says("far.equals(far2)", far.equals(far2));
        says("far <= far2", far <= far2);
        says("(\"a\" + n) == \"a5\"", ("a" + n) == "a5");
        says("(\"a\" + 5) == \"a5\"", ("a" + 5) == "a5");
        says("(\"a\" + n).equals(\"a5\")", ("a" + n).equals("a5"));
        says("(\"a\" + n).intern() == \"a5\"", ("a" + n).intern() == "a5");
        says("0x1.8p2 == 6.0", 0x1.8p2 == 6.0);
        says("'\\141' == 'a'", '\141' == 'a');
        says("\"\\uD83D\\uDE00\".length()", "\uD83D\uDE00".length());
        says("\"\" + (char) 0xd83d + (char) 0xde00", "" + (char) 0xd83d + (char) 0xde00);
        says("off && 1 / zero > 0", off && 1 / zero > 0);
        says("-2147483648 / -1", -2147483648 / -1);
        says("1 << 33L", 1 << 33L);
        says("(int) 1e30", (int) 1e30);
        says("(byte) 300", (byte) 300);
        says("(char) 98 + 1", (char) 98 + 1);
        says("\"\" + (char) 98 + 1", "" + (char) 98 + 1);
        says("0.0 / 0.0 != 0.0 / 0.0", 0.0 / 0.0 != 0.0 / 0.0);
        says("1_000 * 0b11", 1_000 * 0b11);
        says("names instanceof Object[]", names instanceof Object[]);
        says("child.shared", child.shared);
        says("parent.shared", parent.shared);
        says("((Parent) child).shared", ((Parent) child).shared);
        says("parent.says()", parent.says());
        says("parent instanceof Child c && c.only == 6", parent instanceof Child c && c.only == 6);
        { int m = n; says("n++ + ++n", m++ + ++m); }
        { int m = n; says("n = 9", m = 9); }
        { int m = n; says("n += 2.7", m += 2.7); }
        says("new int[3].length", new int[3].length);
        says("new int[][] {{1}, {2, 3}}[1][1]", new int[][] {{1}, {2, 3}}[1][1]);
        says("java.util.Arrays.stream(names).map(s -> s + n).toList()", java.util.Arrays.stream(names).map(s -> s + n).toList());
        says("java.util.stream.IntStream.range(0, n).sum()", java.util.stream.IntStream.range(0, n).sum());
        says("switch (n) { case 5 -> \"five\"; default -> \"more\"; }", switch (n) { case 5 -> "five"; default -> "more"; });
        says("((java.util.function.IntUnaryOperator) x -> x * n).applyAsInt(3)", ((java.util.function.IntUnaryOperator) x -> x * n).applyAsInt(3));
        says("new Object() { int twice() { return 2 * n; } }.twice()", new Object() { int twice() { return 2 * n; } }.twice());
        says("java.util.List.of(names).get(1).length()", java.util.List.of(names).get(1).length());
        says("Long.MAX_VALUE + 1", Long.MAX_VALUE + 1);
        says("5 / 2 * 2.0f", 5 / 2 * 2.0f);
        says("(short) 70000 >>> 1", (short) 70000 >>> 1);
        says("~n & 0xff ^ 3", ~n & 0xff ^ 3);
        says("label", label);
    }
}

/** What it hides is hidden from an expression in the other class too. */
class Labelled {
    private static String label = "theirs";
}
