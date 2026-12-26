package programs.bytecodes;

import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * invokedynamic (JVMS 6.5, 5.4.3.6) as javac uses it in Java 21: a lambda or method reference
 * ({@code LambdaMetafactory}), a string concatenation ({@code StringConcatFactory}), a record's toString, equals
 * and hashCode ({@code ObjectMethods}), a switch on patterns ({@code SwitchBootstraps}).
 */
public final class Dynamic {
    interface IntOp {
        int apply(int a, int b);
    }

    interface Maker<T> {
        T make();
    }

    interface Text<T> {
        String of(T t);
    }

    interface LongOp {
        long apply(long a, double b);
    }

    static int id(int x) { return x; }

    public static String aLambdaThatCapturesNothing() {
        IntOp add = (a, b) -> a + b;
        IntOp times = (a, b) -> a * b;
        return add.apply(2, 3) + "," + times.apply(2, 3) + "," + add.apply(times.apply(4, 5), 1);
    }

    public static String aLambdaThatCapturesLocals() {
        int i = id(10);
        long l = 1L << 40;
        double d = 0.5;
        String s = "s";
        int[] counter = {0};
        Maker<String> all = () -> i + "," + l + "," + d + "," + s + "," + ++counter[0];
        return all.make() + ";" + all.make();
    }

    final int field;

    private Dynamic(int field) {
        this.field = field;
    }

    IntOp addsField() {
        return (a, b) -> a + b + field;
    }

    public static String aLambdaThatCapturesThis() {
        return "" + new Dynamic(100).addsField().apply(1, 2);
    }

    public static String aLambdaWithWideArguments() {
        long base = 1L << 33;
        LongOp op = (a, b) -> base + a + (long) b;
        return "" + op.apply(5, 2.9);
    }

    static int staticTimes(int a, int b) { return a * b; }
    int minusField(int a, int b) { return a - b - field; }
    String describe() { return "dynamic " + field; }

    public static String referencesToMethods() {
        Dynamic d = new Dynamic(7);
        IntOp aStatic = Dynamic::staticTimes;
        IntOp bound = d::minusField;
        Text<Dynamic> unbound = Dynamic::describe;
        return aStatic.apply(6, 7) + "," + bound.apply(10, 1) + "," + unbound.of(d);
    }

    static class Made {
        final String how;

        Made() {
            how = "no arguments";
        }

        Made(String how) {
            this.how = how;
        }
    }

    interface MadeFrom {
        Made from(String s);
    }

    interface Sized {
        int[] of(int n);
    }

    public static String referencesToConstructors() {
        Maker<Made> plain = Made::new;
        MadeFrom from = Made::new;
        Sized array = int[]::new;
        return plain.make().how + "," + from.from("a text").how + "," + array.of(3).length + "," + (plain.make() == plain.make());
    }

    static class Base {
        String who() { return "base"; }
    }

    static class Derived extends Base {
        @Override String who() { return "derived"; }
        Maker<String> above() { return super::who; }
        Maker<String> own() { return this::who; }
    }

    public static String referencesToSuperAndThis() {
        Derived d = new Derived();
        return d.above().make() + "," + d.own().make();
    }

    interface Shape {
        String name();
        default String shout() { return name() + "!"; }
    }

    public static String aLambdaForAnInterfaceWithDefaults() {
        Shape s = () -> "square";
        Text<Shape> t = Shape::shout;
        return s.name() + "," + s.shout() + "," + t.of(s);
    }

    public static String aBoundReferenceToNull() {
        Dynamic none = null;
        try {
            IntOp op = none::minusField;
            return "made";
        } catch (NullPointerException e) {
            return "null when it is made";
        }
    }

    static IntOp counterFrom(int start) {
        int[] next = {start};
        return (a, b) -> next[0] += a + b;
    }

    public static String eachEvaluationHasItsOwnCaptures() {
        IntOp one = counterFrom(0), two = counterFrom(100);
        one.apply(1, 1);
        two.apply(1, 1);
        return one.apply(0, 0) + "," + two.apply(0, 0);
    }

    public static String lambdasInLambdas() {
        int base = id(3);
        Maker<Maker<IntOp>> deep = () -> () -> (a, b) -> a * b + base;
        return "" + deep.make().make().apply(4, 5);
    }

    public static String theJdksOwnFunctionTypes() {
        Supplier<String> supplier = () -> "supplied";
        Runnable[] ran = new Runnable[1];
        String[] out = {""};
        ran[0] = () -> out[0] += "ran";
        ran[0].run();
        IntBinaryOperator op = (a, b) -> a - b;
        IntFunction<String> text = n -> "n" + n;
        return supplier.get() + "," + out[0] + "," + op.applyAsInt(5, 7) + "," + text.apply(4);
    }

    public static String boxedInAndOut() {
        Function<Integer, Integer> twice = x -> x * 2;
        BiFunction<Long, Double, String> both = (l, d) -> l + "/" + d;
        Function<Integer, Function<Integer, Integer>> adder = a -> b -> a + b;
        return twice.apply(21) + "," + both.apply(5L, 0.5) + "," + twice.andThen(adder.apply(1)).apply(10);
    }

    public static String joinsEveryKind() {
        boolean z = id(1) == 1;
        byte b = (byte) id(-5);
        char c = (char) id(99);
        short s = (short) id(-300);
        int i = id(-7);
        long l = Long.MIN_VALUE;
        float f = 1.5f;
        double d = -0.0;
        Object none = null;
        String text = "text";
        return "z" + z + " b" + b + " c" + c + " s" + s + " i" + i + " l" + l + " f" + f + " d" + d + " " + none + " " + text + " " + new Named();
    }

    static class Named {
        @Override public String toString() { return "a Named"; }
    }

    static class Nameless {
        @Override public String toString() { return null; }
    }

    public static String joinsOddTexts() {
        String none = null;
        String marks = "\u0001 and \u0002";
        char one = (char) id(1);
        return none + "|" + marks + "|" + (int) ("" + one + one).charAt(1) + "|" + new Nameless() + "|" + "" + "|" + none + none;
    }

    public static String joinsInALoop() {
        String out = "";
        for (int i = 0; i < 5; i++) {
            out += i;
            out += i % 2 == 0 ? "e" : "o";
        }
        return out;
    }

    record Point(int x, long y) {}

    record Line(Point from, Point to, String label, double width, boolean dashed) {}

    public static String aRecordsText() {
        return new Point(1, -2) + ";" + new Line(new Point(0, 0), null, "l", 0.5, true);
    }

    public static String aRecordsEquals() {
        Point a = new Point(1, 2), b = new Point(1, 2), c = new Point(2, 1);
        Line l = new Line(a, c, "x", 1, false), m = new Line(b, c, "x", 1, false), n = new Line(b, c, "x", Double.NaN, false);
        return a.equals(b) + "," + a.equals(c) + "," + a.equals(null) + "," + a.equals("a") + "," + l.equals(m) + "," + n.equals(n) + "," + (a.hashCode() == b.hashCode()) + ","
                + (l.hashCode() == m.hashCode()) + "," + a.x() + "," + a.y();
    }

    sealed interface Expr permits Num, Add, Neg {}
    record Num(int value) implements Expr {}
    record Add(Expr left, Expr right) implements Expr {}
    record Neg(Expr of) implements Expr {}

    static int eval(Expr e) {
        return switch (e) {
            case Num n -> n.value();
            case Add a -> eval(a.left()) + eval(a.right());
            case Neg n -> -eval(n.of());
        };
    }

    public static String aSwitchOnPatterns() {
        return "" + eval(new Add(new Num(5), new Neg(new Add(new Num(1), new Num(2)))));
    }

    static String classify(Object o) {
        return switch (o) {
            case null -> "null";
            case Point p when p.x() == 0 -> "a point on the axis";
            case Point(int x, long y) -> "a point " + x + "," + y;
            case String s -> "a text " + s;
            case int[] a -> "ints " + a.length;
            default -> "something";
        };
    }

    public static String aSwitchOnPatternsWithGuardsAndNull() {
        return classify(null) + ";" + classify(new Point(0, 5)) + ";" + classify(new Point(1, 5)) + ";" + classify("t") + ";" + classify(new int[2]) + ";" + classify(new Named());
    }

    enum Level { LOW, MID, HIGH }

    static String level(Level l) {
        return switch (l) {
            case LOW -> "low";
            case MID -> "mid";
            case HIGH -> "high";
        };
    }

    public static String aSwitchOverAllOfAnEnum() {
        return level(Level.LOW) + level(Level.MID) + level(Level.HIGH) + Level.MID + Level.HIGH.ordinal() + Level.valueOf("LOW").name();
    }

    static String instanceOfPattern(Object o) {
        return o instanceof Point(int x, long y) && x > 0 ? "point " + (x + y) : o instanceof String s ? "text " + s : "other";
    }

    public static String instanceofWithPatterns() {
        return instanceOfPattern(new Point(1, 2)) + "," + instanceOfPattern(new Point(-1, 2)) + "," + instanceOfPattern("s") + "," + instanceOfPattern(null);
    }

    private Dynamic() {
        this(0);
    }
}
