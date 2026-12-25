package probe.grid;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Casts and instanceof over every kind of type, array stores and bounds, array copies, clones, what a Class says of
 * itself, strings and switches, and the ways an exception travels. One line for each cell; no threads.
 */
public class Objects {
    static StringBuilder log;

    static void say(String cell, Object what) {
        log.append(cell).append(": ").append(what).append('\n');
    }

    interface Shape { }
    interface Round extends Shape { }
    static class Base implements Shape, Cloneable {
        int n = 1;
        int[] kept = {1, 2};
        @Override public Base clone() throws CloneNotSupportedException { return (Base) super.clone(); }
    }
    static class Circle extends Base implements Round { }
    static final class Square extends Base { }
    static class NoClone { Object copy() throws CloneNotSupportedException { return super.clone(); } }
    enum Colour { RED, GREEN { @Override String shade() { return "leaf"; } }, BLUE; String shade() { return "plain"; } }
    record Point(int x, int y) { }

    static String name(Object o) {
        return o == null ? "null" : o.getClass().getName();
    }

    // ---- casts and instanceof ----
    static void casts() {
        Object[] values = {null, new Object(), new Base(), new Circle(), new Square(), "s", 1, 1L, new int[1], new long[1], new Object[1], new String[1], new Base[1], new Circle[1], new int[1][1],
                new Shape[1], new Round[1], Colour.GREEN, new Point(1, 2), new ArrayList<String>(), new Circle[1][1], new byte[0], new boolean[0], new char[0]};
        Class<?>[] types = {Object.class, Base.class, Circle.class, Square.class, Shape.class, Round.class, String.class, Number.class, Integer.class, Comparable.class, Cloneable.class, Serializable.class,
                int[].class, long[].class, Object[].class, String[].class, Base[].class, Circle[].class, Shape[].class, int[][].class, Object[][].class, Base[][].class, Enum.class, Colour.class, Record.class, List.class,
                CharSequence.class, byte[].class, Cloneable[].class, Serializable[].class};
        for (Object v : values) {
            StringBuilder b = new StringBuilder();
            for (Class<?> c : types) {
                b.append(c.isInstance(v) ? '1' : '0');
                boolean cast;
                try {
                    c.cast(v);
                    cast = true;
                } catch (ClassCastException e) {
                    cast = false;
                }
                b.append(cast ? 'c' : '-');
            }
            say("isInstance and cast, " + name(v), b);
        }
        for (Class<?> a : types) {
            StringBuilder b = new StringBuilder();
            for (Class<?> c : types) {
                b.append(a.isAssignableFrom(c) ? '1' : '0');
            }
            say("isAssignableFrom, " + a.getName(), b);
        }
        Object o = new Circle();
        say("instanceof by instruction", (o instanceof Base) + " " + (o instanceof Round) + " " + (o instanceof Shape) + " " + (o instanceof Square) + " " + (o instanceof Cloneable) + " " + (null instanceof Object));
        Object arr = new Circle[2];
        say("instanceof by instruction, arrays", (arr instanceof Base[]) + " " + (arr instanceof Shape[]) + " " + (arr instanceof Object[]) + " " + (arr instanceof Round[]) + " " + (arr instanceof Square[]) + " " + (arr instanceof Cloneable) + " " + (arr instanceof Serializable) + " " + (arr instanceof Object[][]));
        try {
            Square s = (Square) o;
            say("checkcast that fails", "passed");
        } catch (ClassCastException e) {
            say("checkcast that fails", e.getMessage());
        }
        try {
            String[] s = (String[]) (Object) new Object[1];
            say("checkcast of an array that fails", "passed");
        } catch (ClassCastException e) {
            say("checkcast of an array that fails", e.getMessage());
        }
        try {
            Integer i = (Integer) (Object) "s";
        } catch (ClassCastException e) {
            say("checkcast of a String to Integer", e.getMessage());
        }
        say("checkcast of null", (String) null);
    }

    // ---- arrays ----
    static void arrays() {
        Object[] objects = new String[2];
        try {
            objects[0] = 1;
            say("aastore of the wrong class", "stored");
        } catch (ArrayStoreException e) {
            say("aastore of the wrong class", e.getMessage());
        }
        objects[1] = null;
        say("aastore of null", objects[1]);
        Shape[] shapes = new Round[1];
        try {
            shapes[0] = new Base();
            say("aastore into an array of an interface", "stored");
        } catch (ArrayStoreException e) {
            say("aastore into an array of an interface", e.getMessage());
        }
        Object[][] nested = new String[1][];
        try {
            nested[0] = new Integer[1];
            say("aastore of the wrong array", "stored");
        } catch (ArrayStoreException e) {
            say("aastore of the wrong array", e.getMessage());
        }
        int[] ints = new int[3];
        for (int i : new int[] {-1, 3, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            try {
                ints[i] = 1;
            } catch (ArrayIndexOutOfBoundsException e) {
                say("iastore out of bounds", e.getMessage());
            }
            try {
                int x = ints[i];
            } catch (ArrayIndexOutOfBoundsException e) {
                say("iaload out of bounds", e.getMessage());
            }
        }
        try {
            int[] bad = new int[ints[0] - 1];
        } catch (NegativeArraySizeException e) {
            say("newarray of a negative size", e.getMessage());
        }
        try {
            Object[] bad = new Object[ints[0] - 2];
        } catch (NegativeArraySizeException e) {
            say("anewarray of a negative size", e.getMessage());
        }
        try {
            int[][] bad = new int[2][ints[0] - 3];
        } catch (NegativeArraySizeException e) {
            say("multianewarray of a negative size", e.getMessage());
        }
        int[][][] cube = new int[2][3][];
        say("multianewarray, the last left out", cube.length + " " + cube[1].length + " " + cube[1][2] + " " + cube.getClass().getName() + " " + cube[0].getClass().getName());
        long[][] grid = new long[2][2];
        grid[1][1] = Long.MIN_VALUE;
        say("multianewarray of longs", grid[1][1] + " " + grid[0][0] + " " + (grid[0] != grid[1]));
        byte[] bytes = new byte[2];
        bytes[0] = (byte) 200;
        boolean[] flags = new boolean[2];
        flags[1] = true;
        char[] chars = {'\uffff'};
        short[] shorts = {(short) 40000};
        say("bastore, baload of each small type", bytes[0] + " " + flags[1] + " " + (int) chars[0] + " " + shorts[0]);
        int[] none = null;
        try {
            int n = none.length;
        } catch (NullPointerException e) {
            say("arraylength of null", "NullPointerException");
        }
        say("the default values", (new int[1])[0] + " " + (new long[1])[0] + " " + (new double[1])[0] + " " + (new Object[1])[0] + " " + (new boolean[1])[0] + " " + (int) (new char[1])[0] + " " + (new float[1])[0] + " " + (new byte[1])[0] + " " + (new short[1])[0]);

        // System.arraycopy
        int[] a = {1, 2, 3, 4, 5};
        System.arraycopy(a, 0, a, 1, 4);
        say("arraycopy, overlapping forward", java.util.Arrays.toString(a));
        a = new int[] {1, 2, 3, 4, 5};
        System.arraycopy(a, 1, a, 0, 4);
        say("arraycopy, overlapping back", java.util.Arrays.toString(a));
        System.arraycopy(a, 0, a, 0, 0);
        System.arraycopy(a, 5, a, 5, 0);
        say("arraycopy of nothing at the end", "passed");
        Object[][] cases = {{a, -1, a, 0, 1}, {a, 0, a, -1, 1}, {a, 0, a, 0, -1}, {a, 3, a, 0, 3}, {a, 0, a, 3, 3}, {a, 6, a, 0, 0}, {a, 0, new long[5], 0, 1}, {a, 0, new Object[5], 0, 1},
                {new Object[1], 0, a, 0, 1}, {"s", 0, a, 0, 1}, {a, 0, "s", 0, 1}, {null, 0, a, 0, 1}, {a, 0, null, 0, 1}, {a, Integer.MAX_VALUE, a, 0, 1}, {a, 1, a, 0, Integer.MAX_VALUE}};
        for (Object[] c : cases) {
            try {
                System.arraycopy(c[0], (Integer) c[1], c[2], (Integer) c[3], (Integer) c[4]);
                say("arraycopy " + name(c[0]) + " " + c[1] + " " + name(c[2]) + " " + c[3] + " " + c[4], "passed");
            } catch (RuntimeException e) {
                say("arraycopy " + name(c[0]) + " " + c[1] + " " + name(c[2]) + " " + c[3] + " " + c[4], e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        Object[] mixed = {"a", "b", 3, "d"};
        String[] strings = new String[4];
        try {
            System.arraycopy(mixed, 0, strings, 0, 4);
        } catch (ArrayStoreException e) {
            say("arraycopy that fails part way", e.getMessage() + ", copied before it " + java.util.Arrays.toString(strings));
        }
        // clones
        int[] original = {1, 2, 3};
        int[] copy = original.clone();
        copy[0] = 9;
        int[][] deep = {{1}};
        say("clone of an array", original[0] + " " + copy[0] + " " + copy.getClass().getName() + " shallow " + (deep.clone()[0] == deep[0]));
        try {
            Base b = new Circle();
            Base c = b.clone();
            say("clone of an object", name(c) + " " + (c != b) + " fields shared " + (c.kept == b.kept) + " " + c.n);
        } catch (CloneNotSupportedException e) {
            say("clone of an object", "CloneNotSupportedException");
        }
        try {
            new NoClone().copy();
            say("clone of what is not Cloneable", "cloned");
        } catch (CloneNotSupportedException e) {
            say("clone of what is not Cloneable", e.getMessage());
        }
    }

    // ---- what a Class says of itself ----
    static void classes() {
        Class<?>[] types = {Object.class, Base.class, Circle.class, Square.class, Shape.class, Round.class, String.class, int.class, void.class, int[].class, Object[].class, Base[][].class, Colour.class, Colour.GREEN.getClass(),
                Point.class, Runnable.class, new Runnable() { public void run() { } }.getClass(), Objects.class, Thread.State.class, java.util.Map.Entry.class, boolean[].class, Integer.class, Override.class};
        for (Class<?> c : types) {
            StringBuilder b = new StringBuilder();
            b.append(c.getName()).append(" | ").append(c.getSimpleName()).append(" | ").append(c.getTypeName()).append(" | ").append(c.getCanonicalName()).append(" | ").append(c.toString());
            b.append(" | mods ").append(Integer.toHexString(c.getModifiers())).append(c.isInterface() ? " interface" : "").append(c.isArray() ? " array" : "").append(c.isPrimitive() ? " primitive" : "");
            b.append(c.isEnum() ? " enum" : "").append(c.isRecord() ? " record" : "").append(c.isAnonymousClass() ? " anonymous" : "").append(c.isMemberClass() ? " member" : "").append(c.isLocalClass() ? " local" : "").append(c.isAnnotation() ? " annotation" : "");
            b.append(" | super ").append(c.getSuperclass() == null ? null : c.getSuperclass().getName());
            b.append(" | component ").append(c.getComponentType() == null ? null : c.getComponentType().getName());
            b.append(" | interfaces ");
            for (Class<?> i : c.getInterfaces()) {
                b.append(i.getName()).append(' ');
            }
            b.append("| enclosing ").append(c.getEnclosingClass() == null ? null : c.getEnclosingClass().getName());
            b.append(" | declaring ").append(c.getDeclaringClass() == null ? null : c.getDeclaringClass().getName());
            b.append(" | package ").append(c.getPackageName());
            b.append(" | descriptor ").append(c.descriptorString());
            b.append(" | array of it ").append(c == void.class ? "none" : c.arrayType().getName());
            say("class", b);
        }
        for (String n : new String[] {"java.lang.String", "[I", "[Ljava.lang.String;", "[[J", "probe.grid.Objects$Base", "int", "java.lang.Nothing", "[Ljava.lang.Nothing;", "Ljava.lang.String;", "java/lang/String", ""}) {
            try {
                say("Class.forName " + n, Class.forName(n).getName());
            } catch (ClassNotFoundException e) {
                say("Class.forName " + n, "ClassNotFoundException: " + e.getMessage());
            }
        }
        say("identity of Class objects", (new int[0].getClass() == int[].class) + " " + (Integer.TYPE == int.class) + " " + ("s".getClass() == String.class) + " " + (new Circle().getClass().getSuperclass() == Base.class));
        say("enums", Colour.valueOf("GREEN").shade() + " " + Colour.RED.shade() + " " + java.util.Arrays.toString(Colour.values()) + " " + Colour.GREEN.ordinal() + " " + Colour.GREEN.getDeclaringClass().getName() + " " + Colour.GREEN.compareTo(Colour.BLUE) + " " + (Colour.values() != Colour.values()));
        try {
            Colour.valueOf("PINK");
        } catch (IllegalArgumentException e) {
            say("an enum constant that is not there", e.getMessage());
        }
        Point p = new Point(1, 2);
        say("a record", p + " " + p.equals(new Point(1, 2)) + " " + (p.hashCode() == new Point(1, 2).hashCode()) + " " + p.x() + " " + Point.class.getRecordComponents().length + " " + Point.class.getRecordComponents()[1].getName());
        Object one = new Object();
        int h = one.hashCode();
        say("an identity hash", (h == one.hashCode()) + " " + (h == System.identityHashCode(one)) + " " + (System.identityHashCode(null)) + " " + one.equals(one) + " " + one.toString().startsWith("java.lang.Object@"));
    }

    // ---- strings and switches ----
    static String onString(String s) {
        switch (s) {
            case "Aa": return "Aa";
            case "BB": return "BB (the same hash as Aa)";
            case "": return "empty";
            case "x": return "x";
            default: return "default";
        }
    }

    static String onInt(int i) {
        switch (i) {
            case -1: return "minus one";
            case 0: return "zero";
            case 1: return "one";
            case 3: return "three";
            default: return "default";
        }
    }

    static String onSparse(int i) {
        switch (i) {
            case Integer.MIN_VALUE: return "least";
            case -1000: return "minus a thousand";
            case 7: return "seven";
            case 1 << 20: return "a million";
            case Integer.MAX_VALUE: return "most";
            default: return "default";
        }
    }

    static String onEnum(Colour c) {
        return switch (c) {
            case RED -> "red";
            case GREEN -> "green";
            case BLUE -> "blue";
        };
    }

    static String onType(Object o) {
        return switch (o) {
            case null -> "null";
            case Integer i when i > 5 -> "a large Integer";
            case Integer i -> "an Integer";
            case String s -> "a String of " + s.length();
            case Point(int x, int y) -> "a Point " + (x + y);
            case int[] a -> "ints " + a.length;
            default -> "something else";
        };
    }

    static void strings() {
        for (String s : new String[] {"Aa", "BB", "", "x", "y", "C#"}) {
            say("switch on a String, " + s, onString(s));
        }
        for (int i : new int[] {-2, -1, 0, 1, 2, 3, 4, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            say("tableswitch, " + i, onInt(i));
        }
        for (int i : new int[] {Integer.MIN_VALUE, -1000, 0, 7, 8, 1 << 20, Integer.MAX_VALUE}) {
            say("lookupswitch, " + i, onSparse(i));
        }
        for (Colour c : Colour.values()) {
            say("switch on an enum, " + c, onEnum(c));
        }
        for (Object o : new Object[] {null, 3, 9, "four", new Point(2, 3), new int[2], 1L}) {
            say("switch on a type, " + name(o), onType(o));
        }
        String a = "con";
        String b = "stant";
        String joined = a + b;
        say("string identity", ("constant" == "con" + "stant") + " " + (joined == "constant") + " " + (joined.intern() == "constant") + " " + (new String("constant") == "constant") + " " + joined.equals("constant"));
        say("string hashes", "".hashCode() + " " + "Aa".hashCode() + " " + "BB".hashCode() + " " + "\u00e9\u4e2d".hashCode() + " " + "constant".hashCode());
        String wide = "a\u00e9\u4e2d\ud83d\ude00";
        say("string of every width", wide.length() + " " + wide.codePointCount(0, wide.length()) + " " + (int) wide.charAt(3) + " " + wide.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + " " + wide.toUpperCase() + " " + wide.indexOf('\u4e2d') + " " + new StringBuilder(wide).reverse().length() + " " + wide.substring(1, 3).equals("\u00e9\u4e2d"));
        say("string concatenation of every type", "" + 1 + 2L + 1.5f + 2.5d + 'c' + true + null + (Object) null + new int[0].length + (byte) -1 + (short) -2 + Double.NaN + -0.0 + Float.MIN_VALUE + Long.MIN_VALUE + (char) 65);
        say("string formatting", String.format("%5d|%-5s|%05.1f|%x|%c|%b|%,d|%e|%10.3e|%s", 42, "ab", 3.14159, 255, 'z', true, 1234567, 12345.678, 0.000123, List.of(1, 2)));
        say("parsing", Integer.parseInt("-2147483648") + " " + Long.parseLong("9223372036854775807") + " " + Double.parseDouble("1e-320") + " " + Float.parseFloat("3.4028235e38") + " " + Integer.parseInt("ff", 16) + " " + Double.toString(0.1 + 0.2) + " " + Double.toString(1e21) + " " + Double.toString(1e-5) + " " + Float.toString(1.0e10f) + " " + Double.toString(100.0) + " " + Double.toString(4.9e-324));
        try {
            Integer.parseInt("2147483648");
        } catch (NumberFormatException e) {
            say("parsing what is too large", e.getMessage());
        }
    }

    // ---- the ways an exception travels ----
    static int depth;

    static String finallyOrder() {
        StringBuilder b = new StringBuilder();
        try {
            try {
                b.append("try ");
                throw new IllegalStateException("inner");
            } finally {
                b.append("finally ");
            }
        } catch (IllegalStateException e) {
            b.append("caught ").append(e.getMessage());
        } finally {
            b.append(" outer-finally");
        }
        return b.toString();
    }

    @SuppressWarnings("finally")
    static String finallyWins() {
        try {
            throw new IllegalStateException("lost");
        } finally {
            return "the finally's return";
        }
    }

    static int finallyAfterReturn() {
        int x = 1;
        try {
            return x;
        } finally {
            x = 2;
        }
    }

    static class Resource implements AutoCloseable {
        final String name;
        final boolean failsOnClose;
        Resource(String name, boolean failsOnClose) { this.name = name; this.failsOnClose = failsOnClose; say("  open", name); }
        @Override public void close() {
            say("  close", name);
            if (failsOnClose) {
                throw new IllegalArgumentException("closing " + name);
            }
        }
    }

    static void recurse() {
        depth++;
        recurse();
    }

    static String trace(Throwable e, int n) {
        StringBuilder b = new StringBuilder();
        StackTraceElement[] st = e.getStackTrace();
        for (int i = 0; i < Math.min(n, st.length); i++) {
            b.append(st[i].getClassName()).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber()).append(' ');
        }
        return b.toString();
    }

    static void thrower(int kind) throws Exception {
        Object nothing = null;
        int[] none = null;
        int zero = 0;
        switch (kind) {
            case 0 -> throw new Exception("made here");
            case 1 -> nothing.toString();
            case 2 -> none[0] = 1;
            case 3 -> zero = 1 / zero;
            case 4 -> ((Object[]) new String[1])[0] = 1;
            case 5 -> { Object o = "s"; Integer i = (Integer) o; }
            case 6 -> new int[1][zero - 1].toString();
            case 7 -> throw null;
            case 8 -> { synchronized (nothing) { zero++; } }
            case 9 -> { Base b = null; b.n = 1; }
            case 10 -> { Base b = null; zero = b.kept.length; }
            default -> throw new Error("an Error");
        }
    }

    static void exceptions() {
        say("finally, in order", finallyOrder());
        say("a return in finally", finallyWins());
        say("finally after the value was taken", finallyAfterReturn());
        try (Resource a = new Resource("a", false); Resource b = new Resource("b", true)) {
            throw new IllegalStateException("body");
        } catch (IllegalStateException e) {
            say("try with resources", e.getMessage() + ", suppressed " + e.getSuppressed().length + " " + e.getSuppressed()[0].getMessage());
        }
        try (Resource c = new Resource("c", true)) {
            say("  body", "runs");
        } catch (IllegalArgumentException e) {
            say("try with resources, only close throws", e.getMessage() + ", suppressed " + e.getSuppressed().length);
        }
        for (int kind = 0; kind <= 11; kind++) {
            try {
                thrower(kind);
                say("thrower " + kind, "returned");
            } catch (Throwable e) {
                say("thrower " + kind, e.getClass().getName() + ": " + e.getMessage() + " at " + trace(e, 2));
            }
        }
        try {
            recurse();
        } catch (StackOverflowError e) {
            say("a stack overflow", "caught, deeper than a thousand " + (depth > 1000) + ", message " + e.getMessage() + ", top of its trace " + e.getStackTrace()[0].getMethodName());
        }
        Throwable cause = new IllegalStateException("cause");
        Exception wrapped = new RuntimeException("wrapped", cause);
        wrapped.addSuppressed(new Error("suppressed"));
        say("causes", wrapped.getCause().getMessage() + " " + wrapped.getSuppressed().length + " " + wrapped + " " + new RuntimeException(cause).getMessage() + " " + new Exception().getMessage() + " " + new Exception((String) null).getLocalizedMessage());
        java.io.StringWriter w = new java.io.StringWriter();
        wrapped.printStackTrace(new java.io.PrintWriter(w));
        String[] printed = w.toString().split("\\R"); // at any line end: the judge may be a JVM on Windows
        say("a printed trace", printed[0] + " / " + printed[1].trim() + " / lines " + (printed.length > 4));
        try {
            Object o = List.of(1).get(1);
        } catch (IndexOutOfBoundsException e) {
            say("from inside the library", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        try {
            throw new OutOfMemoryError("made by hand");
        } catch (OutOfMemoryError e) {
            say("an Error made by hand", e.getMessage());
        }
        try {
            Object o = new long[Integer.MAX_VALUE];
            say("an array larger than the heap", "made");
        } catch (OutOfMemoryError e) {
            say("an array larger than the heap", "OutOfMemoryError");
        }
    }

    public static Object run(String part) {
        log = new StringBuilder();
        switch (part) {
            case "casts" -> casts();
            case "arrays" -> arrays();
            case "classes" -> classes();
            case "strings" -> strings();
            default -> exceptions();
        }
        return log.toString();
    }
}
