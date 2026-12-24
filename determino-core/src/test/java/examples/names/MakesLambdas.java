package examples.names;

import java.io.Serializable;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/** Lambdas made by calling the JDK's factory, as serialization libraries make their getters, of types of the JDK's. */
public final class MakesLambdas {
    private MakesLambdas() {}

    interface Values {
        List<String> of(Map<String, String> map);
    }

    static List<String> values(Map<String, String> map) {
        return new ArrayList<>(map.values());
    }

    public static String made() throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodType type = MethodType.methodType(List.class, Map.class);
        MethodHandle values = lookup.findStatic(MakesLambdas.class, "values", type);
        MethodType factory = MethodType.methodType(Values.class);
        Values plain = (Values) LambdaMetafactory.metafactory(lookup, "of", factory, type, values, type)
                .getTarget()
                .invokeExact();
        Values marked = (Values) LambdaMetafactory.altMetafactory(
                        lookup, "of", factory, type, values, type, LambdaMetafactory.FLAG_SERIALIZABLE)
                .getTarget()
                .invokeExact();
        List<String> held = new ArrayList<>(List.of("held"));
        MethodHandle get = lookup.findVirtual(List.class, "get", MethodType.methodType(Object.class, int.class));
        MethodHandle first = MethodHandles.insertArguments(get, 1, 0);
        MethodHandle size = lookup.findVirtual(List.class, "size", MethodType.methodType(int.class));
        Callable<?> captured = (Callable<?>) LambdaMetafactory.metafactory(
                        lookup,
                        "call",
                        MethodType.methodType(Callable.class, List.class),
                        MethodType.methodType(Object.class),
                        size,
                        MethodType.methodType(Integer.class))
                .getTarget()
                .invokeExact(held);
        Map<String, String> map = new HashMap<>(Map.of("a", "b"));
        return plain.of(map) + " " + marked.of(map) + " " + (marked instanceof Serializable) + " " + captured.call() + " "
                + first.invoke(held);
    }
}
