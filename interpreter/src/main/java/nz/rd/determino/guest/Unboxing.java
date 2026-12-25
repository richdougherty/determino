package nz.rd.determino.guest;

/**
 * An object given where a handle's type has a primitive (the javadoc of MethodHandle.asType): what is in its box, made
 * wider if need be. The machine writes calls of these into its code for handles; they are left out of stack traces.
 */
public final class Unboxing {
    private Unboxing() {}

    static boolean toBoolean(Object o) {
        return o instanceof Boolean b ? b : (Boolean) refused(o, Boolean.class);
    }

    static byte toByte(Object o) {
        return o instanceof Byte b ? b : (Byte) refused(o, Byte.class);
    }

    static char toChar(Object o) {
        return o instanceof Character c ? c : (Character) refused(o, Character.class);
    }

    static short toShort(Object o) {
        return o instanceof Short s ? s : o instanceof Byte b ? b : (Short) refused(o, Short.class);
    }

    static int toInt(Object o) {
        return o instanceof Integer i ? i : o instanceof Short s ? s : o instanceof Byte b ? b : o instanceof Character c ? c : (Integer) refused(o, Integer.class);
    }

    static long toLong(Object o) {
        return o instanceof Long l ? l : o instanceof Integer || o instanceof Short || o instanceof Byte || o instanceof Character ? toInt(o) : (Long) refused(o, Long.class);
    }

    static float toFloat(Object o) {
        return o instanceof Float f ? f : o instanceof Double || o instanceof Boolean || !(o instanceof Number || o instanceof Character) ? (Float) refused(o, Float.class) : toLong(o);
    }

    static double toDouble(Object o) {
        return o instanceof Double d ? d : o instanceof Float f ? f : o instanceof Boolean || !(o instanceof Number || o instanceof Character) ? (Double) refused(o, Double.class) : toLong(o);
    }

    private static Object refused(Object o, Class<?> box) {
        if (o == null) {
            throw new NullPointerException();
        }
        if (!(o instanceof Boolean || o instanceof Character)) {
            o = (Number) o;
        }
        return box.cast(o);
    }
}
