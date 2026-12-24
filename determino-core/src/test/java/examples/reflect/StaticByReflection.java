package examples.reflect;

import java.lang.reflect.Field;

/**
 * A static field read by reflection from a class loaded but not yet initialised (LZ4Factory's {@code classInstance}):
 * {@code Field.get} initialises the class first (JLS 12.4.1, {@code Field.get}'s javadoc), so it sees the initialiser's
 * value.
 */
public final class StaticByReflection {
    private StaticByReflection() {}

    public static final class Holder {
        public static final Object INSTANCE = new StringBuilder("made");
    }

    public static String run() throws ReflectiveOperationException {
        ClassLoader loader = StaticByReflection.class.getClassLoader();
        Class<?> c = loader.loadClass(StaticByReflection.class.getName() + "$Holder");
        Field f = c.getField("INSTANCE");
        return String.valueOf(f.get(null));
    }

    public static String forName() throws ReflectiveOperationException {
        Class<?> c = Class.forName(StaticByReflection.class.getName() + "$Holder", false, StaticByReflection.class.getClassLoader());
        return String.valueOf(c.getField("INSTANCE").get(null));
    }
}
