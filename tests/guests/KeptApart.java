import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import jdk.internal.misc.Unsafe;
import jdk.internal.vm.annotation.Contended;

/** What a program's {@code @Contended} does if an option lets it, and what is one for all who ask: an enum's constants. */
public class KeptApart {
    static class Plain { int a; long b; Object c; }
    static class One { int a; @Contended long b; Object c; }
    static class Groups { @Contended("x") int a; @Contended("y") long b; @Contended("x") Object c; int d; }
    @Contended static class Whole { int a; long b; Object c; }
    static class Below extends Whole { int d; }
    static class Lower extends Below { byte e; long f; }
    @Contended static class Again extends Below { byte e; long f; }
    static class UnderOne extends One { int d; @Contended int e; }
    static class Lowest extends UnderOne { byte f; }
    static class None extends Whole { }

    static void tells(Class<?> of) throws Exception {
        List<String> all = new ArrayList<>();
        for (Class<?> c = of; c != Object.class; c = c.getSuperclass()) {
            for (var f : c.getDeclaredFields()) {
                all.add(f.getName() + " " + Unsafe.getUnsafe().objectFieldOffset(f));
            }
        }
        System.out.println(of.getSimpleName() + ": " + all);
    }

    public static void main(String[] args) throws Exception {
        for (Class<?> c : new Class<?>[] { Plain.class, One.class, Groups.class, Whole.class, Below.class, Lower.class, Again.class,
                UnderOne.class, Lowest.class, None.class }) {
            tells(c);
        }
        var shared = Class.class.getDeclaredMethod("getEnumConstantsShared");
        shared.setAccessible(true);
        Object first = shared.invoke(RoundingMode.class);
        System.out.println(first == shared.invoke(RoundingMode.class) && first != RoundingMode.class.getEnumConstants());
        System.out.println(shared.invoke(String.class) + " " + shared.invoke(Enum.class));
        System.out.println(new java.io.File(System.getProperty("java.home")).lastModified() > 0);
    }
}
