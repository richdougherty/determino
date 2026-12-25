package examples.jdk;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Collections, streams and functions passed between a program and the JDK's code outside java.util: with java.util
 * inside, each is the run's on one side and the host's on the other.
 */
public final class UtilSeams {
    private UtilSeams() {}

    /** The program's collections and lambdas passed to the JDK's code outside: a String's join, a Matcher's replace. */
    public static String passedOut() {
        List<String> l = new ArrayList<>(List.of("a", "b"));
        Function<java.util.regex.MatchResult, String> upper = r -> r.group().toUpperCase();
        return String.join("-", l) + " " + Pattern.compile("[ab]").matcher("xaybz").replaceAll(upper);
    }

    /** The program's own Iterable, its iterator the program's too, passed to the JDK's code outside. */
    public static String ownIterable() {
        Iterable<String> three = () -> new Iterator<>() {
            int i;

            @Override
            public boolean hasNext() {
                return i < 3;
            }

            @Override
            public String next() {
                return "x" + i++;
            }
        };
        return String.join(",", three);
    }

    /** What the JDK's code outside makes and returns: a String's lines and chars, a Pattern's predicate and stream. */
    public static String madeOutside() {
        List<String> lines = "a\nb\nc".lines().collect(Collectors.toList());
        int sum = "abc".chars().sum();
        Predicate<String> p = Pattern.compile("b").asPredicate();
        String split = Pattern.compile(",").splitAsStream("x,y").collect(Collectors.joining("+"));
        return lines + " " + sum + " " + p.test("abc") + " " + split;
    }

    /** A collection the JDK's code outside made, kept and used by the program: a map, its views, their iterators. */
    public static String keptFromOutside() {
        Properties p = new Properties();
        p.setProperty("b", "2");
        p.setProperty("a", "1");
        Set<String> names = p.stringPropertyNames();
        List<String> sorted = new ArrayList<>(names);
        java.util.Collections.sort(sorted);
        Map<String, String> env = System.getenv();
        return sorted + " " + names.contains("a") + " " + names.size() + " " + (env.get("DETERMINO_NO_SUCH") == null);
    }

    /** A static field of a class outside whose type is copied: String's case-insensitive comparator. */
    public static String fieldOutside() {
        List<String> l = new ArrayList<>(List.of("b", "A", "c"));
        l.sort(String.CASE_INSENSITIVE_ORDER);
        return l.toString();
    }

    /** An Optional the JDK's code outside made. */
    public static String optionalOutside() {
        Optional<String> o = "x".describeConstable();
        return o.map(s -> s + "!").orElse("none") + " " + Optional.empty().equals(Optional.empty());
    }

    /** A collection passed out and given back by the JDK's code outside is the program's own again. */
    public static String sameAfterARoundTrip() {
        List<String> mine = new ArrayList<>(List.of("a"));
        return String.valueOf(new ProcessBuilder(mine).command() == mine);
    }

    /** Set.of's order, salted per run as the host salts its own per JVM. */
    public static String setOrder() {
        return Set.of("a", "b", "c", "d", "e", "f", "g", "h").toString()
                + Map.of(1, 1, 2, 2, 3, 3, 4, 4, 5, 5).keySet();
    }

    /** A parallel stream of a collection, with the common pool outside. */
    public static String parallelStream() {
        return String.valueOf(List.of(1, 2, 3).parallelStream().mapToInt(x -> x).sum());
    }

    /** A Path, which the JDK's code outside makes, used as the Iterable it is. */
    public static String pathAsIterable() {
        Iterable<Path> parts = Path.of("a", "b");
        StringBuilder sb = new StringBuilder();
        for (Path p : parts) {
            sb.append(p);
        }
        return sb.toString();
    }

    /** A Path's iterator, asked of the Path itself. */
    public static String pathIterator() {
        StringBuilder sb = new StringBuilder();
        for (Iterator<Path> i = Path.of("a", "b").iterator(); i.hasNext(); ) {
            sb.append(i.next());
        }
        return sb.toString();
    }

    /** Properties, which stays outside, used as the Map it is. */
    public static String propertiesAsAMap() {
        Properties p = new Properties();
        p.setProperty("a", "1");
        Map<Object, Object> m = p;
        return String.valueOf(m.size());
    }

    /** Properties copied into a HashMap, which takes a Map: its entries, iterated through the Map it is. */
    public static String propertiesCopied() {
        Properties p = new Properties();
        p.setProperty("a", "1");
        p.setProperty("b", "2");
        Map<Object, Object> copy = new java.util.HashMap<>(p);
        return copy.size() + " " + copy.get("b") + " " + copy.equals(p) + " " + new java.util.TreeMap<>(p);
    }

    /** A program's class that extends Properties: a Map too. */
    public static String ownProperties() {
        Properties p = new Properties() {
            @Override
            public synchronized Object put(Object key, Object value) {
                return super.put(key, "<" + value + ">");
            }
        };
        p.put("a", "1");
        Map<Object, Object> m = new java.util.HashMap<>();
        m.putAll(p);
        return m.toString();
    }

    /** Values of classes outside that lose their type on the way (a list's elements), then are used as the interface. */
    public static String implementersAsObjects() {
        List<Object> things = new ArrayList<>(List.of(Path.of("x", "y"), java.text.Collator.getInstance(java.util.Locale.ROOT)));
        StringBuilder sb = new StringBuilder();
        if (things.get(0) instanceof Iterable<?> parts) {
            for (Object part : parts) {
                sb.append(part).append(';');
            }
        }
        @SuppressWarnings("unchecked")
        java.util.Comparator<Object> c = (java.util.Comparator<Object>) things.get(1);
        List<String> l = new ArrayList<>(List.of("b", "a"));
        l.sort(c);
        Iterable<Path> back = Path.of("z");
        Path again = (Path) (Object) back;
        return sb + " " + l + " " + again.getFileName();
    }

    /**
     * The program's collections passed to the JDK's code outside by reflection and by method handles, whose calls
     * name no types: String.join, ProcessBuilder.command.
     */
    public static String reflectionOutside() throws Throwable {
        List<String> l = new ArrayList<>(List.of("a", "b"));
        Object reflected = String.class.getMethod("join", CharSequence.class, Iterable.class).invoke(null, "-", l);
        java.lang.invoke.MethodHandle join = java.lang.invoke.MethodHandles.lookup()
                .findStatic(
                        String.class,
                        "join",
                        java.lang.invoke.MethodType.methodType(String.class, CharSequence.class, Iterable.class));
        String handled = (String) join.invoke("+", l);
        ProcessBuilder pb = ProcessBuilder.class.getConstructor(String[].class).newInstance((Object) new String[0]);
        ProcessBuilder.class.getMethod("command", List.class).invoke(pb, l);
        Object back = ProcessBuilder.class.getMethod("command").invoke(pb);
        java.lang.invoke.MethodHandle command = java.lang.invoke.MethodHandles.publicLookup()
                .unreflect(ProcessBuilder.class.getMethod("command"));
        List<?> handledBack = (List<?>) command.invoke(pb);
        return reflected + " " + handled + " " + (back == l) + " " + (handledBack == l);
    }

    /** A value of a class outside used as the run's interface twice is one object both times. */
    public static String implementerIdentity() {
        Path p = Path.of("a");
        Iterable<Path> first = id(p);
        Iterable<Path> second = id(p);
        return String.valueOf(first == second);
    }

    /** The class of a value of a class outside that crosses as the run's interface. */
    public static String proxyClass() {
        return id(Path.of("a")).getClass().getName();
    }

    /** The same, after another value crossed as another interface. */
    public static String proxyClassAfterAnother() {
        java.util.Comparator<Object> c = java.text.Collator.getInstance(java.util.Locale.ROOT);
        return c.getClass().getName().equals(proxyClass()) + " " + proxyClass();
    }

    private static Iterable<Path> id(Iterable<Path> i) {
        return i;
    }

    /** A stream of the program's run through the JDK's code outside and back. */
    public static String streamOut() {
        return Stream.of("q").map(s -> s + s).collect(Collectors.joining());
    }

    /** A Collator, which stays outside, used as the Comparator it is. */
    public static String collatorAsAComparator() {
        List<String> l = new ArrayList<>(List.of("b", "a"));
        l.sort(java.text.Collator.getInstance(java.util.Locale.ROOT));
        return l.toString();
    }

    /** A method reference to a method outside that returns a stream. */
    public static String methodRefOutside() {
        return Stream.of("a\nb", "c").flatMap(String::lines).collect(Collectors.joining(","));
    }

    /** A class loader of the program's whose override takes and returns a collection type the JDK calls. */
    public static String overriddenByTheProgram() throws java.io.IOException {
        ClassLoader l = new ClassLoader(null) {
            @Override
            protected java.util.Enumeration<java.net.URL> findResources(String name) {
                return java.util.Collections.enumeration(List.of(UtilSeams.class.getResource("UtilSeams.class")));
            }
        };
        return String.valueOf(l.getResources("anything").hasMoreElements());
    }

    /**
     * A method the program's class inherits from an interface outside whose descriptor names a group type: {@code
     * System.Logger.log(Level, Supplier)}, called through the program's logger and through its own interface, as the
     * JDK's HTTP client calls its {@code Logger}.
     */
    public static String inheritedFromOutside() {
        Log log = new Log();
        log.log(System.Logger.Level.INFO, () -> "a");
        Logs logs = log;
        logs.log(System.Logger.Level.INFO, () -> "b");
        return log.seen.toString();
    }

    private interface Logs extends System.Logger {}

    private static final class Log implements Logs {
        final List<String> seen = new ArrayList<>();

        @Override
        public String getName() {
            return "log";
        }

        @Override
        public boolean isLoggable(Level level) {
            return true;
        }

        @Override
        public void log(Level level, java.util.ResourceBundle bundle, String msg, Throwable thrown) {
            seen.add(msg);
        }

        @Override
        public void log(Level level, java.util.ResourceBundle bundle, String format, Object... params) {
            seen.add(format);
        }
    }

    /**
     * Classes of collections the JDK's code outside java.base takes and returns: an {@code ObjectName}'s keys, a
     * {@code Hashtable} each way, and {@code MBeanServerFactory.findMBeanServer}'s {@code ArrayList}, as Tomcat calls it.
     */
    public static String collectionClassesOutside() throws Exception {
        java.util.Hashtable<String, String> keys = new java.util.Hashtable<>();
        keys.put("type", "a");
        javax.management.ObjectName name = new javax.management.ObjectName("d", keys);
        java.util.Hashtable<String, String> back = name.getKeyPropertyList();
        back.put("x", "y");
        ArrayList<javax.management.MBeanServer> servers = javax.management.MBeanServerFactory.findMBeanServer(null);
        return name + " " + back + " " + servers.size();
    }

    /** An Optional the JDK's code outside returns as an object: a ThreadLocal's first value is what its supplier gave. */
    public static String erasedResult() {
        ThreadLocal<Optional<String>> first = ThreadLocal.withInitial(() -> Optional.of("a"));
        return first.get().map(s -> s + "b").orElse("none") + " " + first.get().equals(first.get()); // By value: not the same one.
    }

    /** What the program's own function made of its frames. */
    public static String walked() {
        return StackWalker.getInstance()
                .walk(s -> s.findFirst())
                .map(StackWalker.StackFrame::getMethodName)
                .orElse("none");
    }
}
