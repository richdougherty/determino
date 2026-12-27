import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.module.ModuleFinder;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/** What a program can ask of its class files, its processor and its process that few do: libraries mostly. */
public class Told {
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_USE)
    @interface On {
        String value();
    }

    static class Base<T> {
        long wide;
        @On("in the base") String same;
    }

    static class Uses extends Base<@On("above") String> implements @On("beside") Runnable {
        @On("a field") String field;
        static List<@On("inside") String> list;
        static @On("static") String same;

        Uses(final int named, @On("taken") String text) {
        }

        @On("given")
        String method(@On("one") String one, int... rest) throws @On("thrown") IllegalStateException {
            return one;
        }

        @Override
        public void run() {
        }

        private static void bare() {
        }
    }

    record Pair(@On("left") String left, int right) {
    }

    enum Kinds { ONE, TWO }

    static String of(AnnotatedType t) {
        return Arrays.toString(t.getAnnotations());
    }

    static void parameters(String of, Parameter[] all) {
        for (Parameter p : all) {
            System.out.println(of + ": " + p + " named " + p.isNamePresent() + " " + p.getModifiers() + " " + p.isImplicit()
                + p.isSynthetic() + p.isVarArgs() + " " + of(p.getAnnotatedType()));
        }
    }

    public static void main(String[] args) throws Exception {
        for (Method m : new Method[] {Uses.class.getDeclaredMethod("method", String.class, int[].class),
            Uses.class.getDeclaredMethod("bare"), Kinds.class.getMethod("valueOf", String.class)}) {
            parameters(m.getName(), m.getParameters());
            System.out.println(of(m.getAnnotatedReturnType()));
            for (AnnotatedType t : m.getAnnotatedExceptionTypes()) {
                System.out.println(of(t));
            }
        }
        for (Class<?> c : new Class<?>[] {Uses.class, Pair.class, Kinds.class}) {
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                parameters(c.getSimpleName(), k.getParameters());
            }
        }
        var above = (AnnotatedParameterizedType) Uses.class.getAnnotatedSuperclass();
        System.out.println(of(above) + of(above.getAnnotatedActualTypeArguments()[0]));
        System.out.println(of(Uses.class.getAnnotatedInterfaces()[0]));
        System.out.println(of(Uses.class.getDeclaredField("field").getAnnotatedType()));
        System.out.println(of(Uses.class.getDeclaredField("same").getAnnotatedType()));
        System.out.println(of(Base.class.getDeclaredField("same").getAnnotatedType()));
        System.out.println(of(Base.class.getDeclaredField("wide").getAnnotatedType()));
        var list = (AnnotatedParameterizedType) Uses.class.getDeclaredField("list").getAnnotatedType();
        System.out.println(of(list) + of(list.getAnnotatedActualTypeArguments()[0]));
        System.out.println(of(Pair.class.getRecordComponents()[0].getAnnotatedType()));
        System.out.println(of(Pair.class.getRecordComponents()[1].getAnnotatedType()));

        across();

        var found = ModuleFinder.ofSystem();
        System.out.println(found.find("java.base").isPresent() + " " + found.find("no.such").isPresent());
        System.out.println(found.find("java.base").get().descriptor().packages().contains("java.util"));

        ProcessHandle me = ProcessHandle.current();
        System.out.println(me.isAlive() + " " + (me.pid() > 0) + " " + me.equals(ProcessHandle.of(me.pid()).get()));
        System.out.println(ProcessHandle.of(999_999_999).isPresent());

        try {
            System.loadLibrary("isnt_there");
        } catch (UnsatisfiedLinkError e) {
            System.out.println(e.getMessage().startsWith("no isnt_there in "));
        }
        System.out.println(System.mapLibraryName("isnt_there"));
    }

    /** Numbers that lie across the ends of words, as Netty and others store them. */
    static void across() throws Exception {
        var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        var u = (sun.misc.Unsafe) f.get(null);
        long at = u.arrayBaseOffset(byte[].class);
        byte[] b = new byte[48];
        var sums = new TreeSet<Integer>();
        for (int i = 0; i < 9; i++) {
            Arrays.fill(b, (byte) 0x55);
            u.putLong(b, at + i, 0x8102030405060788L + i);
            u.putInt(b, at + i + 9, 0x91a2b3c4);
            u.putShort(b, at + i + 14, (short) 0x8182);
            u.putChar(b, at + i + 17, '\u9192');
            u.putDouble(b, at + i + 20, -1.5);
            u.putFloat(b, at + i + 29, -2.5f);
            sums.add(Arrays.hashCode(b));
            System.out.println(Long.toHexString(u.getLong(b, at + i)) + " " + u.getInt(b, at + i + 9) + " "
                + u.getShort(b, at + i + 14) + " " + (int) u.getChar(b, at + i + 17) + " " + u.getDouble(b, at + i + 20)
                + " " + u.getFloat(b, at + i + 29) + " " + u.getInt(b, at + i + 3));
        }
        System.out.println(sums);
        long raw = u.allocateMemory(24);
        u.putLong(raw + 3, -5);
        u.putInt(raw + 13, -7);
        System.out.println(u.getLong(raw + 3) + " " + u.getInt(raw + 13) + " " + u.getByte(raw + 10));
        u.freeMemory(raw);
    }
}
