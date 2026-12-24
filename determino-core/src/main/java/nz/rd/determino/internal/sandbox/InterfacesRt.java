package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import nz.rd.determino.internal.host.HostUnsafe;

/**
 * Hooks for the statics of the program's interfaces. They are final, and the JVM keeps them so: only the interface's
 * {@code <clinit>} may write one, once per class, and compiled code takes one's value for a constant. But an
 * interface's initialiser is the run's to call ({@link ClassInit}), in every run on the same classes, so what it
 * writes goes to the field by its offset ({@code put}), and the program's reads come here ({@code get}): a read by an
 * offset that compiled code can't know is one it makes. Other readers (reflection, a method handle that isn't a
 * constant) read the field as it is.
 */
public final class InterfacesRt {
    private InterfacesRt() {}

    /**
     * The statics used through one class or interface, found so far: each by its name (interned, as class files' names
     * are), where it is.
     */
    private static final class Used {
        static final Used NONE = new Used(new String[0], new Object[0], new long[0]);

        final String[] names;
        final Object[] bases;
        final long[] offsets;

        Used(String[] names, Object[] bases, long[] offsets) {
            this.names = names;
            this.bases = bases;
            this.offsets = offsets;
        }
    }

    private static final ClassValue<Used[]> USED = new ClassValue<>() {
        @Override
        protected Used[] computeValue(Class<?> c) {
            return new Used[] {Used.NONE};
        }
    };

    /** What is known of the statics used through {@code c}, {@code name} among it. */
    private static Used used(Class<?> c, String name) {
        Used[] box = USED.get(c);
        Used u = box[0];
        for (String n : u.names) {
            if (n == name) {
                return u;
            }
        }
        synchronized (box) {
            u = box[0];
            Field f = declared(c, name);
            if (f == null) {
                throw new NoSuchFieldError(c.getName() + "." + name);
            }
            // The JVM's own initialisation, which gives the compile-time constants their values: nothing else is left
            // of it, for an interface whose initialiser the run calls.
            Class<?> in = f.getDeclaringClass();
            try {
                Class.forName(in.getName(), true, in.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            int n = u.names.length;
            String[] names = Arrays.copyOf(u.names, n + 1);
            Object[] bases = Arrays.copyOf(u.bases, n + 1);
            long[] offsets = Arrays.copyOf(u.offsets, n + 1);
            names[n] = name;
            bases[n] = HostUnsafe.staticFieldBase(f);
            offsets[n] = HostUnsafe.staticFieldOffset(f);
            return box[0] = new Used(names, bases, offsets);
        }
    }

    /** The static {@code name} that {@code c} declares or inherits, as the JVM resolves it (JVMS 5.4.3.2). */
    private static Field declared(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            } catch (NoSuchFieldException e) {
                // In an interface of its, then, or above.
            }
            for (Class<?> i : k.getInterfaces()) {
                Field f = declared(i, name);
                if (f != null) {
                    return f;
                }
            }
        }
        return null;
    }

    private static int at(Used u, String name) {
        int i = 0;
        while (u.names[i] != name) {
            i++;
        }
        return i;
    }

    public static Object getA(Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        return HostUnsafe.getReference(u.bases[i], u.offsets[i]);
    }

    public static long getJ(Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        return HostUnsafe.getLong(u.bases[i], u.offsets[i]);
    }

    public static double getD(Class<?> c, String name) {
        return Double.longBitsToDouble(getJ(c, name));
    }

    public static int getI(Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        return HostUnsafe.getInt(u.bases[i], u.offsets[i]);
    }

    public static float getF(Class<?> c, String name) {
        return Float.intBitsToFloat(getI(c, name));
    }

    public static int getS(Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        return HostUnsafe.getShort(u.bases[i], u.offsets[i]);
    }

    public static int getB(Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        return HostUnsafe.getByte(u.bases[i], u.offsets[i]);
    }

    public static void putA(Object v, Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        HostUnsafe.putReference(u.bases[i], u.offsets[i], v);
    }

    public static void putJ(long v, Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        HostUnsafe.putLong(u.bases[i], u.offsets[i], v);
    }

    public static void putD(double v, Class<?> c, String name) {
        putJ(Double.doubleToRawLongBits(v), c, name);
    }

    public static void putI(int v, Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        HostUnsafe.putInt(u.bases[i], u.offsets[i], v);
    }

    public static void putF(float v, Class<?> c, String name) {
        putI(Float.floatToRawIntBits(v), c, name);
    }

    public static void putS(int v, Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        HostUnsafe.putShort(u.bases[i], u.offsets[i], (short) v);
    }

    public static void putB(int v, Class<?> c, String name) {
        Used u = used(c, name);
        int i = at(u, name);
        HostUnsafe.putByte(u.bases[i], u.offsets[i], (byte) v);
    }
}
