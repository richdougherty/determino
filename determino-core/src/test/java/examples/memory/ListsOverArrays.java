package examples.memory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/** {@code Arrays.asList}'s list given to the JDK's code, which reads the array under it while another thread stores to that. */
public class ListsOverArrays {
    private static final Map<String, BiFunction<Integer[], List<Integer>, Object>> WAYS = new LinkedHashMap<>();

    static {
        WAYS.put("String.valueOf", (a, l) -> String.valueOf(l).charAt(1));
        WAYS.put("concatenation", (a, l) -> ("" + l).charAt(1));
        WAYS.put("String.format", (a, l) -> String.format("%s", l).charAt(1));
        WAYS.put("Objects.equals", (a, l) -> Objects.equals(l, List.of(1)) ? 1 : 0);
        WAYS.put("List.equals", (a, l) -> List.of(1).equals(l) ? 1 : 0);
        WAYS.put("Collections.max", (a, l) -> Collections.max(l));
        WAYS.put("Collections.frequency", (a, l) -> Collections.frequency(l, 1));
        WAYS.put("new ArrayList", (a, l) -> new ArrayList<>(l).get(0));
        WAYS.put("new HashSet", (a, l) -> new HashSet<>(l).contains(1) ? 1 : 0);
        WAYS.put("addAll", (a, l) -> {
            List<Integer> all = new ArrayList<>();
            all.addAll(l);
            return all.get(0);
        });
        WAYS.put("List.copyOf", (a, l) -> List.copyOf(l).get(0));
        WAYS.put("stream", (a, l) -> l.stream().mapToInt(i -> i).sum());
        WAYS.put("collect", (a, l) -> l.stream().collect(Collectors.toList()).get(0));
        WAYS.put("deepEquals", (a, l) -> Objects.deepEquals(a, new Integer[] {1}) ? 1 : 0);
        WAYS.put("deepHashCode", (a, l) -> Arrays.deepHashCode(new Object[] {a}) - 62);
        WAYS.put("inside an Optional", (a, l) -> Optional.of(l).toString().charAt(10));
    }

    /** Those of {@link #given} whose reads are told; not {@link #INSIDE}. */
    public static List<String> ways() {
        List<String> all = new ArrayList<>(WAYS.keySet());
        all.remove(INSIDE);
        return all;
    }

    public static final String INSIDE = "inside an Optional";

    /** What the call read of the only element, then the element. */
    public static String given(String way) throws InterruptedException {
        Integer[] a = {0};
        List<Integer> list = Arrays.asList(a);
        String[] found = new String[1];
        Thread t = new Thread(() -> {
            Object read = WAYS.get(way).apply(a, list);
            int then = a[0];
            found[0] = read + " " + then;
        });
        t.start();
        a[0] = 1;
        t.join();
        return found[0];
    }
}
