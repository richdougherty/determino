package nz.rd.determino.internal.sandbox;

import java.nio.ByteOrder;

/**
 * Bit and byte arithmetic for accesses that cover part of a primitive array element, or several of them: how many
 * bytes an {@code Unsafe} access of a given name moves, a value's bits and back, and an element with some of its
 * bytes replaced. Everything here is a pure function of its arguments, in the host's byte order unless told to swap.
 */
final class Bytes {
    private Bytes() {}

    /** {@code v} with its bytes in the other order: a long, int, short, char, float or double; anything else as it is. */
    static Object reversed(Object v) {
        return switch (v) {
            case Long l -> Long.reverseBytes(l);
            case Integer i -> Integer.reverseBytes(i);
            case Short x -> Short.reverseBytes(x);
            case Character c -> Character.reverseBytes(c);
            case Float f -> Float.intBitsToFloat(Integer.reverseBytes(Float.floatToRawIntBits(f)));
            case Double d -> Double.longBitsToDouble(Long.reverseBytes(Double.doubleToRawLongBits(d)));
            default -> v;
        };
    }

    /** The low {@code width} bytes. */
    static long mask(int width) {
        return width == 8 ? -1L : (1L << (8 * width)) - 1;
    }

    /** {@code bits}' low {@code width} bytes in the other byte order, if {@code swap}. */
    static long swapped(long bits, int width, boolean swap) {
        return swap ? Long.reverseBytes(bits) >>> (8 * (8 - width)) : bits;
    }

    /** Element {@code i} ({@code old} in memory) with the bytes of it that an access of {@code bits} at {@code at} covers replaced. */
    static Object withBytes(Class<?> type, Object old, int i, int scale, long at, int width, long bits) {
        boolean little = SystemRt.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        long e = toBits(old);
        for (int b = 0; b < scale; b++) {
            long abs = (long) i * scale + b;
            if (abs < at || abs >= at + width) {
                continue;
            }
            int j = (int) (abs - at);
            long octet = (bits >>> (8 * (little ? j : width - 1 - j))) & 0xff;
            int shift = 8 * (little ? b : scale - 1 - b);
            e = (e & ~(0xffL << shift)) | (octet << shift);
        }
        return elementOf(type, e);
    }

    /** The primitive type an access of this name moves ({@code getIntVolatile}: int). */
    static Class<?> accessType(String name) {
        return name.contains("Long")
                ? long.class
                : name.contains("Double")
                        ? double.class
                        : name.contains("Int")
                                ? int.class
                                : name.contains("Float")
                                        ? float.class
                                        : name.contains("Short")
                                                ? short.class
                                                : name.contains("Char")
                                                        ? char.class
                                                        : name.contains("Boolean") ? boolean.class : byte.class;
    }

    /** A primitive value's bits as a long: a float's raw bits unsigned, a boolean as 0 or 1, an integer as its value. */
    static long toBits(Object v) {
        return switch (v) {
            case Double d -> Double.doubleToRawLongBits(d);
            case Float f -> Float.floatToRawIntBits(f) & 0xffffffffL;
            case Character c -> c;
            case Boolean b -> b ? 1 : 0;
            case Number x -> x.longValue();
            default -> throw new IllegalArgumentException(String.valueOf(v));
        };
    }

    /** The value of the type an access of this name moves ({@code getLongVolatile}: long) with these bits. */
    static Object fromBits(long bits, String name) {
        return name.contains("Long")
                ? bits
                : name.contains("Double")
                        ? Double.longBitsToDouble(bits)
                        : name.contains("Int")
                                ? (int) bits
                                : name.contains("Float")
                                        ? Float.intBitsToFloat((int) bits)
                                        : name.contains("Short")
                                                ? (short) bits
                                                : name.contains("Char")
                                                        ? (char) bits
                                                        : name.contains("Boolean")
                                                                ? (Object) (bits != 0)
                                                                : (Object) (byte) bits;
    }

    /** An element of a primitive array of {@code type} with these bits, boxed. */
    static Object elementOf(Class<?> type, long e) {
        return type == byte.class
                ? (byte) e
                : type == short.class
                        ? (short) e
                        : type == char.class
                                ? (char) e
                                : type == int.class
                                        ? (int) e
                                        : type == long.class
                                                ? e
                                                : type == boolean.class
                                                        ? e != 0
                                                        : type == float.class
                                                                ? (Object) Float.intBitsToFloat((int) e)
                                                                : (Object) Double.longBitsToDouble(
                                                                        e); // Boxed each: else the float would
        // be promoted to a double.
    }

    /** How many bytes an access of this name moves, or 0 for a reference (an element's own width, whatever it is). */
    static int accessWidth(String name) {
        return name.contains("Long") || name.contains("Double")
                ? 8
                : name.contains("Int") || name.contains("Float")
                        ? 4
                        : name.contains("Short") || name.contains("Char")
                                ? 2
                                : name.contains("Byte") || name.contains("Boolean") ? 1 : 0;
    }

    /** A value of a view's type with its bytes in the other order. */
    static Object reversed(Object v, int width) {
        return v == null || v instanceof Boolean
                ? v
                : fromBits(
                        Long.reverseBytes(toBits(v)) >>> (8 * (8 - width)),
                        v instanceof Long
                                ? "Long"
                                : v instanceof Double
                                        ? "Double"
                                        : v instanceof Integer
                                                ? "Int"
                                                : v instanceof Float ? "Float" : v instanceof Short ? "Short" : "Char");
    }
}
