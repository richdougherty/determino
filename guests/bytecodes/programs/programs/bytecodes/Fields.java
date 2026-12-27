package programs.bytecodes;

/**
 * Fields and objects (JVMS 6.5: new, getfield, putfield, getstatic, putstatic). A field of each kind begins at
 * nought, false or null; a field is found in the class that declares it, which may be above the one named; a
 * class's static fields are set by its initializer the first time the class is used.
 */
public final class Fields {
    static class Every {
        boolean z;
        byte b;
        char c;
        short s;
        int i;
        long l;
        float f;
        double d;
        Object o;
        int[] a;
    }

    static int id(int x) { return x; }

    public static String beginAtNought() {
        Every e = new Every();
        return e.z + "," + e.b + "," + (int) e.c + "," + e.s + "," + e.i + "," + e.l + "," + e.f + "," + e.d + "," + e.o + "," + (e.a == null);
    }

    public static String holdEachKind() {
        Every e = new Every();
        e.z = true;
        e.b = (byte) id(-100);
        e.c = (char) id(65535);
        e.s = (short) id(-30000);
        e.i = id(Integer.MIN_VALUE);
        e.l = Long.MIN_VALUE;
        e.f = -0f;
        e.d = Double.MIN_VALUE;
        e.o = e;
        e.a = new int[] {4};
        return e.z + "," + e.b + "," + (int) e.c + "," + e.s + "," + e.i + "," + e.l + "," + e.f + "," + e.d + "," + (e.o == e) + "," + e.a[0];
    }

    static class Statics {
        static boolean z = true;
        static byte b = -1;
        static char c = 'c';
        static short s = -2;
        static int i = 100_000;
        static long l = 1L << 50;
        static float f = 0.5f;
        static double d = 1e-3;
        static Object o;
        static String text = "text";
        static int unset;
    }

    public static String staticsOfEachKind() {
        Statics.i += 1;
        Statics.l *= 2;
        Statics.f += 1;
        Statics.d -= 1;
        Statics.z = !Statics.z;
        Statics.b++;
        Statics.c++;
        Statics.s--;
        return Statics.z + "," + Statics.b + "," + Statics.c + "," + Statics.s + "," + Statics.i + "," + Statics.l + "," + Statics.f + "," + Statics.d + "," + Statics.o + ","
                + Statics.text + "," + Statics.unset;
    }

    static class Base {
        int shared = 1;
        int hidden = 10;
        static int count = 100;
    }

    static class Derived extends Base {
        int hidden = 20;
        int own = 30;
    }

    public static String foundInTheClassAbove() {
        Derived d = new Derived();
        Base asBase = d;
        d.shared++;
        Derived.count++;
        return d.shared + "," + d.hidden + "," + asBase.hidden + "," + d.own + "," + Base.count + "," + ((Base) d).shared;
    }

    static class Constants {
        static final int FOLDED = 42;
        static final int NOT_FOLDED = id(43);
        static final String TEXT = "folded";
        final int perObject = 7;
        final int given;

        Constants(int given) {
            this.given = given;
        }
    }

    public static String finals() {
        Constants c = new Constants(9);
        return Constants.FOLDED + "," + Constants.NOT_FOLDED + "," + Constants.TEXT + "," + c.perObject + "," + c.given;
    }

    static String log = "";

    static class First {
        static int value = note("First", 1);
    }

    static class Second extends First {
        static int value = note("Second", 2);
        static final int CONSTANT = 5;
    }

    interface Marked {
        int VALUE = note("Marked", 3);
    }

    static class Third implements Marked {
        static int value = note("Third", 4);
    }

    static int note(String who, int v) {
        log += who + " ";
        return v;
    }

    public static String initializedAtFirstUse() {
        log = "";
        log += "start ";
        int constant = Second.CONSTANT;
        log += "constant ";
        int second = Second.value;
        log += "second ";
        int third = Third.value;
        log += "third ";
        int marked = Marked.VALUE;
        return log + constant + second + third + marked;
    }

    static class Counter {
        static int made;
        final int number;
        int twice;

        {
            twice = 2 * (made + 1);
        }

        Counter() {
            number = ++made;
        }
    }

    public static String newObjectsAreApart() {
        Counter a = new Counter(), b = new Counter();
        a.twice += 100;
        return a.number + "," + b.number + "," + a.twice + "," + b.twice + "," + Counter.made + "," + (a == b);
    }

    static String ofNull(Every e) {
        try {
            return "" + e.i;
        } catch (NullPointerException ex) {
            return "null";
        }
    }

    static String intoNull(Every e) {
        try {
            e.l = 5;
            return "stored";
        } catch (NullPointerException ex) {
            return "null";
        }
    }

    public static String aFieldOfNull() {
        return ofNull(new Every()) + "," + ofNull(null) + "," + intoNull(new Every()) + "," + intoNull(null);
    }

    private Fields() {}
}
