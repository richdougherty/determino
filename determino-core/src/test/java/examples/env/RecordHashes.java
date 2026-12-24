package examples.env;

/** Records' own hashes, of components that hash by identity and of the rest. */
public final class RecordHashes {
    private RecordHashes() {}

    enum Colour {
        RED,
        BLUE
    }

    record Of(Colour colour, Class<?> type, Object object) {}

    record Plain(boolean z, byte b, short s, char c, int i, long l, float f, double d, String t, Integer none) {}

    record Empty() {}

    public static String identities() {
        Of of = new Of(Colour.BLUE, Colour.class, new Object());
        return of.hashCode() + " "
                + (of.hashCode() == 31 * (31 * of.colour.hashCode() + of.type.hashCode()) + of.object.hashCode());
    }

    public static String plain() {
        return new Plain(true, (byte) 1, (short) 2, 'c', 4, 5L << 33, 6.5f, 7.5, "eight", null).hashCode()
                + " " + new Empty().hashCode();
    }
}
