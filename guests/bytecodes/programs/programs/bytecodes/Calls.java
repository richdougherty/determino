package programs.bytecodes;

/**
 * Calls and returns (JVMS 6.5: invokestatic, invokevirtual, invokespecial, invokeinterface, and ireturn, lreturn,
 * freturn, dreturn, areturn, return; 5.4.6 for which method an object's class has; 2.11.10 for synchronized
 * methods; monitorenter and monitorexit for a block).
 */
public final class Calls {
    static String log;

    static class Animal {
        final String name;

        Animal(String name) {
            this.name = name;
            log += "Animal(" + describe() + ") ";
        }

        Animal() {
            this("unnamed");
        }

        String sound() { return "..."; }
        String describe() { return "animal " + name; }
        final String twice() { return sound() + sound(); }
        private String secret() { return "animal's secret"; }
        String tellSecret() { return secret(); }
        static String kind() { return "Animal.kind"; }
    }

    static class Dog extends Animal {
        int barks = 5;

        Dog(String name) {
            super(name);
            log += "Dog ";
        }

        @Override String sound() { return "woof"; }
        @Override String describe() { return "dog " + name + " " + barks + " over " + super.describe(); }
        private String secret() { return "dog's secret"; }
        String tellBoth() { return secret() + " and " + tellSecret(); }
        static String kind() { return "Dog.kind"; }
    }

    static class Puppy extends Dog {
        Puppy() {
            super("pup");
        }

        @Override String sound() { return "yip"; }
        String parents() { return super.sound() + " " + super.describe(); }
    }

    public static String theObjectsClassChooses() {
        log = "";
        Animal a = new Animal("a"), d = new Dog("d"), p = new Puppy();
        return a.sound() + "," + d.sound() + "," + p.sound() + "," + a.twice() + "," + p.twice();
    }

    public static String constructorsRunFromTheTop() {
        // The method called from Animal's constructor is the object's own class's, run before that class's fields are set.
        log = "";
        new Dog("rex");
        new Animal();
        return log;
    }

    public static String superCallsTheClassAbove() {
        log = "";
        Puppy p = new Puppy();
        return p.parents() + ";" + p.describe();
    }

    public static String privateMethodsAreNotOverridden() {
        log = "";
        Dog d = new Dog("d");
        return d.tellBoth() + ";" + d.tellSecret();
    }

    public static String staticMethodsGoByTheNamedClass() {
        return Animal.kind() + "," + Dog.kind() + "," + Puppy.kind();
    }

    interface Shape {
        double area();
        default String describe() { return "a " + name() + " of " + area(); }
        default String name() { return "shape"; }
        static Shape unit() { return new Square(1); }
        private String hidden() { return "hidden in Shape"; }
        default String reveal() { return hidden(); }
    }

    interface Named {
        default String name() { return "named"; }
    }

    static class Square implements Shape {
        final double side;

        Square(double side) {
            this.side = side;
        }

        @Override public double area() { return side * side; }
        @Override public String name() { return "square"; }
    }

    static class Blob implements Shape {
        @Override public double area() { return 0.5; }
    }

    static class Both implements Shape, Named {
        @Override public double area() { return 2; }
        @Override public String name() { return Shape.super.name() + "+" + Named.super.name(); }
    }

    static abstract class Rounded implements Shape {
        @Override public String name() { return "rounded"; }
    }

    static class Circle extends Rounded {
        @Override public double area() { return 3; }
    }

    public static String interfaceMethods() {
        Shape s = new Square(3), b = new Blob(), c = new Circle();
        return s.area() + "," + s.describe() + "," + b.describe() + "," + c.describe();
    }

    public static String defaultStaticAndPrivateInInterfaces() {
        return Shape.unit().describe() + "," + new Blob().reveal() + "," + new Both().name() + "," + new Both().describe();
    }

    static String onNull(Animal a, Shape s) {
        String out = "";
        try {
            out += a.sound();
        } catch (NullPointerException e) {
            out += "virtual on null";
        }
        try {
            out += s.area();
        } catch (NullPointerException e) {
            out += ", interface on null";
        }
        try {
            out += a.tellSecret();
        } catch (NullPointerException e) {
            out += ", again";
        }
        return out;
    }

    public static String callsOnNull() {
        return onNull(null, null);
    }

    static boolean z(boolean x) { return !x; }
    static byte b(byte x) { return (byte) (x + 1); }
    static char c(char x) { return (char) (x + 1); }
    static short s(short x) { return (short) (x + 1); }
    static int i(int x) { return x + 1; }
    static long l(long x) { return x + 1; }
    static float f(float x) { return x + 1; }
    static double d(double x) { return x + 1; }
    static Object o(Object x) { return x; }
    static void v() { log += "v"; }

    public static String returnsOfEveryKind() {
        log = "";
        v();
        Object same = log;
        return z(true) + "," + b((byte) 127) + "," + c('a') + "," + s((short) 32767) + "," + i(Integer.MAX_VALUE) + "," + l(Long.MAX_VALUE) + "," + f(0.5f) + "," + d(0.5) + ","
                + (o(same) == same) + "," + o(null) + "," + log;
    }

    static String many(int a, long b, float c, double d, Object e, byte f, char g, short h, boolean i, long j, double k, int[] l) {
        return a + "|" + b + "|" + c + "|" + d + "|" + e + "|" + f + "|" + g + "|" + h + "|" + i + "|" + j + "|" + k + "|" + l[0];
    }

    public static String manyArgumentsOfEveryKind() {
        return many(1, 2L << 40, 3.5f, 4.5, "five", (byte) -6, 'g', (short) -8, true, -10, -0.0, new int[] {12});
    }

    static String argumentsLeftToRight() {
        log = "";
        return many(i(note(0)), note(1), note(2), note(3), "e", (byte) note(5), 'g', (short) note(7), note(8) > 0, note(9), note(10), new int[] {note(11)}) + " " + log;
    }

    static int note(int n) {
        log += n + ".";
        return n;
    }

    public static String argumentsAreWorkedOutLeftToRight() {
        return argumentsLeftToRight();
    }

    static int sum(int... xs) {
        int total = 0;
        for (int x : xs) {
            total += x;
        }
        return total * 10 + xs.length;
    }

    public static String anyNumberOfArguments() {
        return sum() + "," + sum(1) + "," + sum(1, 2, 3);
    }

    static int factorial(int n) { return n <= 1 ? 1 : n * factorial(n - 1); }
    static long fibonacci(int n) { return n < 2 ? n : fibonacci(n - 1) + fibonacci(n - 2); }
    static boolean even(int n) { return n == 0 || odd(n - 1); }
    static boolean odd(int n) { return n != 0 && even(n - 1); }

    public static String callsItself() {
        return factorial(10) + "," + factorial(13) + "," + fibonacci(15) + "," + even(10) + "," + odd(7) + "," + even(7);
    }

    static class Account {
        private int balance;
        private static int accounts;

        synchronized int deposit(int amount) {
            balance += amount;
            return Thread.holdsLock(this) ? balance : -1;
        }

        synchronized int twice(int amount) {
            // The lock is this thread's already: it enters again.
            return deposit(amount) + deposit(amount);
        }

        static synchronized int opened() {
            return Thread.holdsLock(Account.class) ? ++accounts : -1;
        }
    }

    public static String synchronizedMethods() {
        Account a = new Account();
        return a.deposit(5) + "," + a.twice(10) + "," + Thread.holdsLock(a) + "," + Account.opened() + "," + Account.opened() + "," + Thread.holdsLock(Account.class);
    }

    public static String synchronizedBlocks() {
        Object lock = new Object(), other = new Object();
        String out = "" + Thread.holdsLock(lock);
        synchronized (lock) {
            out += "," + Thread.holdsLock(lock) + Thread.holdsLock(other);
            synchronized (other) {
                synchronized (lock) {
                    out += "," + Thread.holdsLock(lock) + Thread.holdsLock(other);
                }
                out += "," + Thread.holdsLock(lock);
            }
            out += "," + Thread.holdsLock(other);
        }
        return out + "," + Thread.holdsLock(lock);
    }

    static abstract class Template {
        final String run() { return before() + step() + after(); }
        String before() { return "<"; }
        abstract String step();
        String after() { return ">"; }
    }

    public static String anonymousAndLocalClasses() {
        int captured = Ints.id(4);
        class Local extends Template {
            @Override String step() { return "local" + captured; }
        }
        Template anonymous = new Template() {
            @Override String step() { return "anonymous" + captured; }
            @Override String after() { return "!" + super.after(); }
        };
        return new Local().run() + anonymous.run();
    }

    class Inner {
        String outers() { return "inner of " + label; }
    }

    final String label;

    private Calls(String label) {
        this.label = label;
    }

    public static String innerClassesHoldTheirOuter() {
        Calls outer = new Calls("outer");
        Inner inner = outer.new Inner();
        return inner.outers();
    }

    public static String objectsOwnMethods() {
        Object o = new Object();
        Dog d = null;
        log = "";
        d = new Dog("d");
        Shape s = new Blob();
        return o.equals(o) + "," + o.equals(d) + "," + d.equals(d) + "," + (o.hashCode() == o.hashCode()) + "," + s.equals(s) + "," + (d.getClass() == Dog.class) + ","
                + (s.getClass() == Shape.class);
    }

    private Calls() {
        this("");
    }
}
