import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.Adler32;

/** A program whose native methods an agent wraps (`Wraps`), and that asks which classes a loader was asked for. */
public class Wrapped {
    static class Own { static native int twice(int n); }
    static class Never { }
    static class Lonely extends ClassLoader { }

    static String of(ClassLoader l, String... names) {
        TreeSet<String> there = new TreeSet<>();
        for (Class<?> c : Wraps.its.getInitiatedClasses(l)) there.add(c.getName());
        there.retainAll(List.of(names));
        return there.toString();
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) System.loadLibrary(args[0]);
        Adler32 a = new Adler32();
        a.update(65);
        System.out.println(Long.toHexString(a.getValue()));
        try {
            System.out.println(Own.twice(21));
        } catch (UnsatisfiedLinkError e) {
            System.out.println(e.getMessage());
        }
        if (Wraps.its == null) return;
        String[] some = {"Wrapped", "Wrapped$Own", "Wrapped$Never", "[LWrapped$Own;", "java.lang.String",
            "java.util.zip.Adler32", "java.sql.Date"};
        Object own = new Own[1];
        System.out.println(of(Wrapped.class.getClassLoader(), some));
        System.out.println(of(null, some));
        ClassLoader lonely = new Lonely();
        System.out.println(of(lonely, some));
        Class.forName("Wrapped$Own", false, lonely);
        System.out.println(of(lonely, some) + " " + Arrays.stream(Wraps.its.getInitiatedClasses(lonely)).anyMatch(c -> c == Own.class));
    }
}
