package examples;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** Static final fields set again through {@code Unsafe}, as Apache Ignite sets two of an interface's as it starts. */
public final class UnsafeStaticFinals {
    private UnsafeStaticFinals() {}

    interface Lists {
        int[] ALL = of(0);
    }

    static final class Kinds {
        static final String TEXT = text("before");
        static final long LONG = of(1)[0];
        static final double DOUBLE = of(1)[0];
        static final float FLOAT = of(1)[0];
        static final int INT = of(1)[0];
        static final char CHAR = text("b").charAt(0);
        static final short SHORT = (short) of(1)[0];
        static final byte BYTE = (byte) of(1)[0];
        static final boolean BOOLEAN = of(0)[0] == 1;
    }

    private static int[] of(int n) {
        return new int[] {n};
    }

    private static String text(String s) {
        return new String(s);
    }

    /** What the fields hold afterwards, read as fields by this thread and by one that is started then. */
    @SuppressWarnings("deprecation")
    public static String set() throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Unsafe u = (Unsafe) f.get(null);
        Field all = Lists.class.getDeclaredField("ALL");
        Object lists = u.staticFieldBase(all);
        Class.forName(Lists.class.getName());
        u.putObjectVolatile(lists, u.staticFieldOffset(all), new int[] {42});
        Class.forName(Kinds.class.getName());
        u.putObject(base(u, "TEXT"), offset(u, "TEXT"), "after");
        u.putLong(base(u, "LONG"), offset(u, "LONG"), 1L << 40);
        u.putDouble(base(u, "DOUBLE"), offset(u, "DOUBLE"), 2.5);
        u.putFloat(base(u, "FLOAT"), offset(u, "FLOAT"), 1.5f);
        u.putIntVolatile(base(u, "INT"), offset(u, "INT"), 1 << 20);
        u.putChar(base(u, "CHAR"), offset(u, "CHAR"), 'z');
        u.putShort(base(u, "SHORT"), offset(u, "SHORT"), (short) -300);
        u.putByte(base(u, "BYTE"), offset(u, "BYTE"), (byte) -3);
        u.putBoolean(base(u, "BOOLEAN"), offset(u, "BOOLEAN"), true);
        String[] other = new String[1];
        Thread t = new Thread(() -> other[0] = fields());
        t.start();
        t.join();
        String own = fields();
        return own.equals(other[0]) ? own : own + ", but by the other thread " + other[0];
    }

    static final class Read {
        static final String TEXT = text("before");
        final int number = of(1)[0];
    }

    /** A static final field and an instance's, each read right after it is set, by the thread that set it. */
    @SuppressWarnings("deprecation")
    public static String readAtOnce() throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Unsafe u = (Unsafe) f.get(null);
        Read read = new Read();
        Field text = Read.class.getDeclaredField("TEXT"), number = Read.class.getDeclaredField("number");
        Object base = u.staticFieldBase(text);
        long at = u.staticFieldOffset(text), numberAt = u.objectFieldOffset(number);
        u.putObject(base, at, "after");
        String said = Read.TEXT;
        u.putInt(read, numberAt, 2);
        return said + " " + read.number;
    }

    static final class Late {
        static final StringBuilder SAID = Said.TEXT.append("initialised, ");
    }

    static final class Said {
        static final StringBuilder TEXT = new StringBuilder();
    }

    /** When the class is initialised that {@code ensureClassInitialized}, which JDK 22 took out, is called with. */
    @SuppressWarnings({"deprecation", "removal"})
    public static String ensureInitialised() throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Unsafe u = (Unsafe) f.get(null);
        Said.TEXT.setLength(0);
        Said.TEXT.append("before, ");
        u.ensureClassInitialized(Late.class);
        Said.TEXT.append("after");
        return Late.SAID.toString();
    }

    private static Object base(Unsafe u, String field) throws NoSuchFieldException {
        return u.staticFieldBase(Kinds.class.getDeclaredField(field));
    }

    private static long offset(Unsafe u, String field) throws NoSuchFieldException {
        return u.staticFieldOffset(Kinds.class.getDeclaredField(field));
    }

    private static String fields() {
        return Lists.ALL[0] + " " + Kinds.TEXT + " " + Kinds.LONG + " " + Kinds.DOUBLE + " " + Kinds.FLOAT + " " + Kinds.INT + " "
                + Kinds.CHAR + " " + Kinds.SHORT + " " + Kinds.BYTE + " " + Kinds.BOOLEAN;
    }
}
