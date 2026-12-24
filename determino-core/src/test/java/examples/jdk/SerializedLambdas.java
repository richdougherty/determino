package examples.jdk;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/** Serializable lambdas and method references, written and read back. */
public final class SerializedLambdas {
    private SerializedLambdas() {}

    interface From<A, B> extends Function<A, B>, Serializable {}

    interface Make<A> extends Supplier<A>, Serializable {}

    @SuppressWarnings("unchecked")
    private static <T> T copy(T of) throws IOException, ClassNotFoundException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(of);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (T) in.readObject();
        }
    }

    /** References to methods: static, of an argument, of a captured object, and of a constructor. */
    public static String references() throws IOException, ClassNotFoundException {
        From<Object, String> isStatic = String::valueOf;
        From<ArrayList<String>, Integer> ofArgument = ArrayList::size;
        Make<Integer> ofCaptured = new AtomicInteger(7)::get;
        Make<Random> outside = Random::new;
        Make<List<String>> copied = ArrayList::new;
        return copy(isStatic).apply(5)
                + " " + copy(ofArgument).apply(new ArrayList<>(List.of("a")))
                + " " + copy(ofCaptured).get()
                + " " + (copy(outside).get() != null)
                + " " + copy(copied).get();
    }

    /** A lambda that captured a list, and one of the JDK's own. */
    public static String lambdas() throws IOException, ClassNotFoundException {
        List<Integer> list = new ArrayList<>(List.of(4));
        From<Integer, Integer> captures = i -> list.get(i);
        Comparator<Map.Entry<String, Integer>> byKey = Map.Entry.comparingByKey();
        return copy(captures).apply(0) + " " + copy(byKey).compare(Map.entry("a", 1), Map.entry("b", 2));
    }
}
