import java.lang.invoke.CallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Method references whose method is declared to give less than is asked of it, and lambdas that the JDK's own
 * LambdaMetafactory makes for classes of each of its loaders.
 */
public class Generic {
    interface Named<T> {
        String of(T t);
    }

    static <T> T first(List<T> all) {
        return all.get(0);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void main(String[] args) throws Throwable {
        Function<Map.Entry<String, Integer>, String> key = Map.Entry::getKey;
        Named<Map.Entry<String, Integer>> name = Map.Entry::getKey;
        Named<List<String>> first = Generic::first;
        System.out.println(key.apply(Map.entry("a", 1)) + name.of(Map.entry("b", 2)) + first.of(List.of("c")));
        System.out.println((Object) ((Function) key).apply(Map.entry(1, 1)));
        try {
            System.out.println(name.of((Map.Entry) Map.entry(1, 1)));
        } catch (ClassCastException e) {
            System.out.println(e.getClass());
        }

        Field all = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        all.setAccessible(true);
        for (Class<?> c : new Class<?>[] {Generic.class, java.sql.Date.class, ArrayList.class}) {
            MethodHandles.Lookup l = ((MethodHandles.Lookup) all.get(null)).in(c);
            MethodHandle does = l.findVirtual(Object.class, "toString", MethodType.methodType(String.class));
            MethodType gives = MethodType.methodType(Object.class);
            MethodType takes = MethodType.methodType(Supplier.class, Object.class);
            CallSite made = LambdaMetafactory.metafactory(l, "get", takes, gives, does, gives);
            Supplier<?> s = (Supplier<?>) made.getTarget().invokeExact((Object) "text");
            Class<?> of = s.getClass();
            System.out.println(s.get() + " " + (of.getClassLoader() == c.getClassLoader()) + " "
                    + of.getModule().equals(c.getModule()) + " " + of.getPackageName().equals(c.getPackageName()));
        }
    }
}
