package examples.names;

import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.function.Supplier;

/** Asks for the descriptor of a method that takes a Map; then makes a lambda whose class's constructor is such a one. */
public final class AsksForADescriptor {
    private AsksForADescriptor() {}

    public static void main(String[] args) {
        System.out.print(MethodType.methodType(void.class, Map.class).toMethodDescriptorString());
        Map<String, Integer> map = Map.of("a", 1);
        Supplier<Integer> size = () -> map.size();
        System.out.print(" " + size.get());
    }
}
