package examples;

import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Modifier;

/** Finals as reflection shows them: the run initialises statics itself, but they are final still to the program. */
public class ReflectedFinals {
    public static final Object OBJECT = new Object();
    static final int INT = Integer.parseInt("3");
    static int plain = 4;
    final int instance = Integer.parseInt("5");

    /** Each field's modifiers, asked four ways, then its {@code toString} and {@code toGenericString}. */
    public static String modifiers() throws NoSuchFieldException {
        StringBuilder out = new StringBuilder();
        for (String name : new String[] {"OBJECT", "INT", "plain", "instance"}) {
            Field f = ReflectedFinals.class.getDeclaredField(name);
            Member m = f;
            out.append(Modifier.toString(f.getModifiers())).append(", ")
                    .append(Modifier.isFinal(m.getModifiers())).append(", ")
                    .append(f.accessFlags()).append(", ")
                    .append(m.accessFlags().size()).append(", ")
                    .append(f.toString()).append(", ")
                    .append(f.toGenericString()).append('\n');
        }
        return out.toString().trim();
    }

    /** Sets of each final, and of the plain static, without and with {@code setAccessible(true)}. */
    public static String sets() throws NoSuchFieldException {
        StringBuilder out = new StringBuilder();
        ReflectedFinals o = new ReflectedFinals();
        for (boolean accessible : new boolean[] {false, true}) {
            Field object = ReflectedFinals.class.getDeclaredField("OBJECT");
            Field i = ReflectedFinals.class.getDeclaredField("INT");
            Field plain = ReflectedFinals.class.getDeclaredField("plain");
            Field instance = ReflectedFinals.class.getDeclaredField("instance");
            for (Field f : new Field[] {object, i, plain, instance}) {
                f.setAccessible(accessible);
            }
            out.append(set(() -> object.set(null, "x")))
                    .append(set(() -> object.set(null, null)))
                    .append(set(() -> i.setInt(null, 6)))
                    .append(set(() -> i.set(null, 7)))
                    .append(set(() -> plain.setInt(null, 8)))
                    .append(set(() -> instance.setInt(o, 9)));
        }
        return out.append(OBJECT instanceof String).append(' ').append(INT).append(' ').append(plain).append(' ')
                .append(o.instance).toString();
    }

    private interface Setting {
        void set() throws IllegalAccessException;
    }

    private static String set(Setting s) {
        try {
            s.set();
            return "set\n";
        } catch (IllegalAccessException | IllegalArgumentException e) {
            return e.getMessage() + "\n";
        }
    }

    /** A field made a string by the JDK's own code ({@code String.valueOf}), unseen. */
    public static String byTheJdk() throws NoSuchFieldException {
        return String.valueOf(ReflectedFinals.class.getDeclaredField("OBJECT"));
    }
}
