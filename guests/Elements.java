import java.lang.reflect.Array;
/** Every getter and setter of java.lang.reflect.Array, on every kind of array, within it and outside. */
public class Elements {
    interface T { Object run() throws Throwable; }
    static String of = "";
    static void say(String w, T t) {
        String[] parts = w.split(" ", 2);
        if (!parts[0].equals(of)) { System.out.print("\n" + parts[0] + ":"); of = parts[0]; }
        String got;
        try { got = "" + t.run(); } catch (ArrayIndexOutOfBoundsException e) { got = "outside"; } catch (Throwable e) { got = e.toString(); }
        System.out.print(" " + (parts.length > 1 ? parts[1] : "") + "=" + got.replace("java.lang.IllegalArgumentException", "wrong").replace("java.lang.NullPointerException", "null").replace("wrong: argument type mismatch", "type"));
    }
    public static void main(String[] x) {
        Object[] all = { new boolean[1], new byte[]{1}, new char[]{'c'}, new short[]{2}, new int[]{3}, new long[]{4}, new float[]{5}, new double[]{6}, new String[]{"s"}, new int[1][1], "none", null };
        Object[] values = { true, (byte) 7, 'v', (short) 8, 9, 10L, 11f, 12d, "text", null, new int[2] };
        for (Object a : all) {
            String n = a == null ? "null" : a.getClass().getSimpleName();
            say(n + " length", () -> Array.getLength(a));
            for (int i : new int[] {0, 1, -1}) {
                say(n + " get " + i, () -> { Object o = Array.get(a, i); return o == null || !o.getClass().isArray() ? o : "array"; });
                say(n + " getBoolean " + i, () -> Array.getBoolean(a, i));
                say(n + " getByte " + i, () -> Array.getByte(a, i));
                say(n + " getChar " + i, () -> Array.getChar(a, i));
                say(n + " getShort " + i, () -> Array.getShort(a, i));
                say(n + " getInt " + i, () -> Array.getInt(a, i));
                say(n + " getLong " + i, () -> Array.getLong(a, i));
                say(n + " getFloat " + i, () -> Array.getFloat(a, i));
                say(n + " getDouble " + i, () -> Array.getDouble(a, i));
                for (Object v : values) {
                    say(n + " set " + i + " " + (v instanceof int[] ? "ints" : v) + (v == null ? "" : v.getClass().getSimpleName()), () -> { Array.set(a, i, v); Object o = Array.get(a, 0); return o == null || !o.getClass().isArray() ? o : "array"; });
                }
                say(n + " setBoolean", () -> { Array.setBoolean(a, i, true); return Array.get(a, 0); });
                say(n + " setByte", () -> { Array.setByte(a, i, (byte) 21); return Array.get(a, 0); });
                say(n + " setChar", () -> { Array.setChar(a, i, 'w'); return Array.get(a, 0); });
                say(n + " setShort", () -> { Array.setShort(a, i, (short) 22); return Array.get(a, 0); });
                say(n + " setInt", () -> { Array.setInt(a, i, 23); return Array.get(a, 0); });
                say(n + " setLong", () -> { Array.setLong(a, i, 24); return Array.get(a, 0); });
                say(n + " setFloat", () -> { Array.setFloat(a, i, 25); return Array.get(a, 0); });
                say(n + " setDouble", () -> { Array.setDouble(a, i, 26); return Array.get(a, 0); });
            }
        }
        say("negative", () -> Array.newInstance(int.class, -1));
        say("void", () -> Array.newInstance(void.class, 1));
        say("two", () -> ((int[][]) Array.newInstance(int.class, 2, 3))[1].length);
        say("deep", () -> java.util.Arrays.deepToString((Object[]) Array.newInstance(String[].class, 2, 1, 2)));
        say("empty", () -> Array.newInstance(int.class));
        say("negative later", () -> Array.newInstance(int.class, 0, -2));
        say("one of many", () -> Array.newInstance(int.class, new int[] {4}).getClass());
        say("null", () -> Array.newInstance(null, 3));
        System.out.println();
    }
}
