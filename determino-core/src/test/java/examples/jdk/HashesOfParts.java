package examples.jdk;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.invoke.MethodType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** JDK values whose hash is made of their parts', where a part is a class or an enum constant. */
public final class HashesOfParts {
    private HashesOfParts() {}

    enum Kind {
        ONE,
        OTHER
    }

    @Retention(RetentionPolicy.RUNTIME)
    @interface Marked {
        Class<?> by();

        Kind kind() default Kind.OTHER;

        Class<?>[] all() default {String.class, Kind.class};

        int[] numbers() default {1, 2};
    }

    @Marked(by = Kind.class)
    static class Fields<T extends Kind> {
        List<Kind> parameterized;
        T variable;
        List<? extends Kind> wildcard;
        List<Kind>[] array;
        Map.Entry<Kind, T> inner;
    }

    private static Type type(String field) throws NoSuchFieldException {
        return Fields.class.getDeclaredField(field).getGenericType();
    }

    private static final List<String> FIELDS = List.of("parameterized", "variable", "wildcard", "array", "inner");

    public static String hashes() throws NoSuchFieldException {
        Map<String, Object> hashes = new LinkedHashMap<>();
        Set<Type> types = new HashSet<>();
        for (String field : FIELDS) {
            types.add(type(field));
            hashes.put(field, type(field).hashCode());
            hashes.put(field + " annotated", Fields.class.getDeclaredField(field).getAnnotatedType().hashCode());
        }
        hashes.put("order of types", types);
        hashes.put("annotation", Fields.class.getAnnotation(Marked.class).hashCode());
        hashes.put("method type", MethodType.methodType(Kind.class, Integer.class, Kind[].class).hashCode());
        return hashes.toString();
    }

    private static final Object[] ELEMENTS = {Kind.ONE, Kind.class, new Object(), String.class, "text", null};

    private static int elements(int from) {
        int h = 1;
        for (int i = from; i < ELEMENTS.length; i++) {
            h = 31 * h + (ELEMENTS[i] == null ? 0 : ELEMENTS[i].hashCode());
        }
        return h;
    }

    /** What the JDK makes of elements' hashes, each time: of an array, of arguments, and of collections. */
    public static String elements() {
        List<Object> list = Arrays.asList(ELEMENTS);
        return Arrays.hashCode(ELEMENTS) + " " + Arrays.deepHashCode(ELEMENTS) + " " + Objects.hash(ELEMENTS) + " "
                + list.hashCode() + " " + new ArrayList<>(list).hashCode() + " " + new LinkedList<>(list).hashCode() + " "
                + new CopyOnWriteArrayList<>(list).hashCode() + " " + list.subList(1, 6).hashCode() + " "
                + List.of(ELEMENTS[0], ELEMENTS[1]).hashCode() + " " + Set.of(ELEMENTS[0], ELEMENTS[1]).hashCode() + " "
                + Map.of(ELEMENTS[0], ELEMENTS[1]).hashCode() + " " + Map.entry(ELEMENTS[0], ELEMENTS[1]).hashCode() + " "
                + Optional.of(ELEMENTS[0]).hashCode() + " " + new Pair(ELEMENTS[0], Kind.class).hashCode();
    }

    record Pair(Object a, Class<?> b) {}

    public static String elementsSums() {
        int all = elements(0), two = 31 * (31 + Kind.ONE.hashCode()) + Kind.class.hashCode();
        int entry = Kind.ONE.hashCode() ^ Kind.class.hashCode();
        String sums = all + " " + all + " " + all + " " + all + " " + all + " " + all + " " + all + " " + elements(1) + " " + two
                + " " + (Kind.ONE.hashCode() + Kind.class.hashCode()) + " " + entry + " " + entry + " " + Kind.ONE.hashCode()
                + " " + (31 * Kind.ONE.hashCode() + Kind.class.hashCode());
        return sums.equals(elements()) ? "equal" : "not equal:\n" + sums + "\n" + elements();
    }

    /** What a library's own types, equal to the JDK's, count on; an annotation's hash is as specified. */
    public static String sums() throws NoSuchFieldException {
        ParameterizedType t = (ParameterizedType) type("inner");
        boolean type = t.hashCode()
                == (Arrays.hashCode(t.getActualTypeArguments()) ^ t.getOwnerType().hashCode() ^ t.getRawType().hashCode());
        Marked a = Fields.class.getAnnotation(Marked.class);
        boolean annotation = a.hashCode()
                == (127 * "by".hashCode() ^ a.by().hashCode())
                        + (127 * "kind".hashCode() ^ a.kind().hashCode())
                        + (127 * "all".hashCode() ^ Arrays.hashCode(a.all()))
                        + (127 * "numbers".hashCode() ^ Arrays.hashCode(a.numbers()));
        boolean equal = type("inner").equals(t) && type("inner").hashCode() == t.hashCode();
        return type + " " + annotation + " " + equal + " " + new HashSet<>(List.of(a, t)).contains(a);
    }
}
