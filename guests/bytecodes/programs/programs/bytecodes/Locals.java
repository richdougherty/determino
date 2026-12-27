package programs.bytecodes;

/**
 * Locals of each kind in each place (JVMS 6.5: iload, lload, fload, dload, aload and their stores, each with an
 * index and as _0 to _3; iinc; {@code wide} for an index above 255, which javac makes for a method with that many
 * locals).
 */
public final class Locals {
    static String ints(int a, int b, int c, int d, int e) {
        int t = a;
        a = b;
        b = c;
        c = d;
        d = e;
        e = t;
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    static String references(String a, String b, String c, String d, String e) {
        String t = a;
        a = b;
        b = c;
        c = d;
        d = e;
        e = t;
        return a + b + c + d + e;
    }

    static String floats(float a, float b, float c, float d, float e) {
        float t = a;
        a = b;
        b = c;
        c = d;
        d = e;
        e = t;
        return a + "," + b + "," + c + "," + d + "," + e;
    }

    static String longsFromOne(int pad, long a, long b) {
        long t = a;
        a = b;
        b = t;
        return a + "," + b + "," + pad;
    }

    static String doubles(double a, double b, double c) {
        double t = a;
        a = b;
        b = c;
        c = t;
        return a + "," + b + "," + c;
    }

    static String doublesFromOne(int pad, double a, double b) {
        double t = a;
        a = b;
        b = t;
        return a + "," + b + "," + pad;
    }

    public static String intsGoRound() {
        return ints(1, 2, 3, 4, 5);
    }

    public static String referencesGoRound() {
        return references("a", "b", "c", "d", "e");
    }

    public static String floatsGoRound() {
        return floats(1f, 2f, 3f, 4f, 5f);
    }

    public static String longsAndDoublesAtOddAndEvenPlaces() {
        return longsFromOne(7, 1L << 40, -2) + ";" + doubles(1.5, 2.5, 3.5) + ";" + doublesFromOne(8, 0.25, -0.0);
    }

    static final class Thing {
        final int n;

        Thing(int n) {
            this.n = n;
        }

        int thisIsLocalNought(int a, long b, Thing c) {
            return n + a + (int) b + c.n;
        }
    }

    public static String thisIsTheFirstLocal() {
        return "" + new Thing(1).thisIsLocalNought(10, 100, new Thing(1000));
    }

    public static String moreThan255Locals() {
        // 130 longs take the places 0 to 259: the last few are reached with wide.
        long a00 = 0, a01 = 1, a02 = 2, a03 = 3, a04 = 4, a05 = 5, a06 = 6, a07 = 7, a08 = 8, a09 = 9;
        long a10 = 0, a11 = 1, a12 = 2, a13 = 3, a14 = 4, a15 = 5, a16 = 6, a17 = 7, a18 = 8, a19 = 9;
        long a20 = 0, a21 = 1, a22 = 2, a23 = 3, a24 = 4, a25 = 5, a26 = 6, a27 = 7, a28 = 8, a29 = 9;
        long a30 = 0, a31 = 1, a32 = 2, a33 = 3, a34 = 4, a35 = 5, a36 = 6, a37 = 7, a38 = 8, a39 = 9;
        long a40 = 0, a41 = 1, a42 = 2, a43 = 3, a44 = 4, a45 = 5, a46 = 6, a47 = 7, a48 = 8, a49 = 9;
        long a50 = 0, a51 = 1, a52 = 2, a53 = 3, a54 = 4, a55 = 5, a56 = 6, a57 = 7, a58 = 8, a59 = 9;
        long a60 = 0, a61 = 1, a62 = 2, a63 = 3, a64 = 4, a65 = 5, a66 = 6, a67 = 7, a68 = 8, a69 = 9;
        long a70 = 0, a71 = 1, a72 = 2, a73 = 3, a74 = 4, a75 = 5, a76 = 6, a77 = 7, a78 = 8, a79 = 9;
        long a80 = 0, a81 = 1, a82 = 2, a83 = 3, a84 = 4, a85 = 5, a86 = 6, a87 = 7, a88 = 8, a89 = 9;
        long a90 = 0, a91 = 1, a92 = 2, a93 = 3, a94 = 4, a95 = 5, a96 = 6, a97 = 7, a98 = 8, a99 = 9;
        long b00 = 0, b01 = 1, b02 = 2, b03 = 3, b04 = 4, b05 = 5, b06 = 6, b07 = 7, b08 = 8, b09 = 9;
        long b10 = 0, b11 = 1, b12 = 2, b13 = 3, b14 = 4, b15 = 5, b16 = 6, b17 = 7, b18 = 8, b19 = 9;
        long b20 = 0, b21 = 1, b22 = 2, b23 = 3, b24 = 4, b25 = 5, b26 = 6, b27 = 7, b28 = 8, b29 = 9;
        int i = 40;
        float f = 1.5f;
        double d = 2.5;
        String s = "s";
        long l = b29 + a00;
        i++;
        i += 1000;
        f = f + i;
        d = d + f;
        l = l + i;
        s = s + l;
        return i + "," + f + "," + d + "," + l + "," + s + "," + (a01 + a11 + a21 + a31 + a41 + a51 + a61 + a71 + a81 + a91 + b01 + b11 + b21)
                + (a02 + a12 + a22 + a32 + a42 + a52 + a62 + a72 + a82 + a92 + b02 + b12 + b22) + (a03 + a13 + a23 + a33 + a43 + a53 + a63 + a73 + a83 + a93 + b03 + b13 + b23)
                + (a04 + a14 + a24 + a34 + a44 + a54 + a64 + a74 + a84 + a94 + b04 + b14 + b24) + (a05 + a15 + a25 + a35 + a45 + a55 + a65 + a75 + a85 + a95 + b05 + b15 + b25)
                + (a06 + a16 + a26 + a36 + a46 + a56 + a66 + a76 + a86 + a96 + b06 + b16 + b26) + (a07 + a17 + a27 + a37 + a47 + a57 + a67 + a77 + a87 + a97 + b07 + b17 + b27)
                + (a08 + a18 + a28 + a38 + a48 + a58 + a68 + a78 + a88 + a98 + b08 + b18 + b28) + (a09 + a19 + a29 + a39 + a49 + a59 + a69 + a79 + a89 + a99 + b09 + b19 + b29)
                + (a10 + a20 + a30 + a40 + a50 + a60 + a70 + a80 + a90 + b00 + b10 + b20);
    }

    private Locals() {}
}
