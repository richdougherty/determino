package examples;

import java.io.*;
import java.lang.annotation.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.*;

/**
 * What a class does that names the collections, atomics and other types a run copies: by reflection, method handles, lambdas,
 * proxies, annotations and serialization. As the program loaded it, and as class loaders of the program's own do.
 */
public class NamesCopies {
    @Retention(RetentionPolicy.RUNTIME) public @interface Tag { String[] value() default "d"; Class<?> type() default List.class; TimeUnit unit() default TimeUnit.DAYS; }
    public interface Api { List<String> list(Map<String, Integer> m); default Set<String> set() { return new TreeSet<>(Set.of("q")); } }
    public record Rec(List<String> l, Map<String, Integer> m, int n) implements Serializable {}
    public enum E { A { @Override List<String> l() { return List.of("a"); } }, B; List<String> l() { return new ArrayList<>(); } }
    public static class Impl implements Api, Serializable {
        public List<String> f = new ArrayList<>(List.of("f")); public static Map<String, List<String>> sf = new HashMap<>(); public volatile ConcurrentHashMap<String, String> v = new ConcurrentHashMap<>();
        public Impl() {} public Impl(List<String> l, AtomicInteger a) { f = l; }
        public List<String> list(Map<String, Integer> m) { return new ArrayList<>(m.keySet()); }
        static List<String> stat(List<String> l, Optional<String> o) { return l; } protected Map<String, Integer> prot(List<String>[] a) { return new TreeMap<>(); }
    }
    @Tag(value = {"x", "y"}, type = Map.class) public static class Tagged {}
    public static class Work implements Callable<List<String>> {
        interface Call { Object call() throws Throwable; }
        static String t(String n, Call c) { try { return n + "=" + c.call(); } catch (Throwable e) { while (e.getCause() != null) e = e.getCause(); return n + "!" + e; } }
        public List<String> call() throws Exception {
            List<String> r = new ArrayList<>(); MethodHandles.Lookup k = MethodHandles.lookup();
            r.add(t("invoke", () -> Impl.class.getMethod("list", Map.class).invoke(new Impl(), new HashMap<>(Map.of("k", 1)))));
            r.add(t("invokeStatic", () -> Impl.class.getDeclaredMethod("stat", List.class, Optional.class).invoke(null, List.of("s"), Optional.empty())));
            r.add(t("invokeArray", () -> { Method m = Impl.class.getDeclaredMethod("prot", List[].class); m.setAccessible(true); return m.invoke(new Impl(), (Object) new List[0]); }));
            r.add(t("new", () -> ((Impl) Impl.class.getConstructor(List.class, AtomicInteger.class).newInstance(List.of("n"), new AtomicInteger())).f));
            r.add(t("field", () -> { Field f = Impl.class.getField("f"); Impl i = new Impl(); f.set(i, new LinkedList<>(List.of("g"))); return f.get(i) + f.getType().getName() + f.getGenericType(); }));
            r.add(t("staticField", () -> { Field f = Impl.class.getField("sf"); f.set(null, new HashMap<>()); return f.get(null); }));
            r.add(t("generic", () -> Impl.class.getMethod("list", Map.class).toGenericString()));
            r.add(t("methodRef", () -> { Function<Map<String, Integer>, List<String>> f = new Impl()::list; return f.apply(Map.of("z", 1)); }));
            r.add(t("statRef", () -> { BiFunction<List<String>, Optional<String>, List<String>> f = Impl::stat; return f.apply(List.of("u"), Optional.empty()); }));
            r.add(t("newRef", () -> { BiFunction<List<String>, AtomicInteger, Impl> f = Impl::new; return f.apply(List.of("w"), null).f; }));
            r.add(t("lambda", () -> { Api a = m -> new ArrayList<>(m.keySet()); return a.list(Map.of("l", 2)) + "" + a.set(); }));
            r.add(t("findVirtual", () -> k.findVirtual(Impl.class, "list", MethodType.methodType(List.class, Map.class)).invokeWithArguments(new Impl(), Map.of("h", 1))));
            r.add(t("findCtor", () -> { Impl i = (Impl) k.findConstructor(Impl.class, MethodType.methodType(void.class, List.class, AtomicInteger.class)).invokeWithArguments(List.of("c"), new AtomicInteger()); return i.f; }));
            r.add(t("varHandle", () -> { VarHandle h = k.findVarHandle(Impl.class, "v", ConcurrentHashMap.class); Impl i = new Impl(); return h.compareAndSet(i, i.v, new ConcurrentHashMap<>()) + "" + h.getVolatile(i); }));
            r.add(t("updater", () -> { var u = AtomicReferenceFieldUpdater.newUpdater(Impl.class, ConcurrentHashMap.class, "v"); Impl i = new Impl(); return u.getAndSet(i, new ConcurrentHashMap<>()); }));
            r.add(t("record", () -> { Rec a = new Rec(new ArrayList<>(List.of("r")), new HashMap<>(), 1), b = new Rec(List.of("r"), Map.of(), 1); return a + " " + a.equals(b) + " " + (a.hashCode() == b.hashCode()) + Rec.class.getRecordComponents()[0].getAccessor().invoke(a) + Rec.class.getRecordComponents()[1].getGenericType(); }));
            r.add(t("enum", () -> { StringBuilder b = new StringBuilder(); for (E e : E.values()) { switch (e) { case A -> b.append(1); case B -> b.append(2); } b.append(e.l()); } return b + "" + new EnumMap<>(Map.of(E.A, 1)) + E.valueOf("B"); }));
            r.add(t("proxy", () -> { Api a = (Api) java.lang.reflect.Proxy.newProxyInstance(Impl.class.getClassLoader(), new Class<?>[] {Api.class}, (p, m, x) -> m.getName().equals("set") ? InvocationHandler.invokeDefault(p, m) : new ArrayList<>(List.of("p" + m.getReturnType().getSimpleName()))); return a.list(Map.of()) + "" + a.set(); }));
            r.add(t("jdkProxy", () -> { var a = (Collection<?>) java.lang.reflect.Proxy.newProxyInstance(Impl.class.getClassLoader(), new Class<?>[] {List.class, Api.class}, (p, m, x) -> m.getReturnType() == int.class ? 3 : null); return a.size(); }));
            r.add(t("annotation", () -> { Tag g = Tagged.class.getAnnotation(Tag.class); return Arrays.toString(g.value()) + g.type().getName() + g.unit() + g; }));
            r.add(t("serial", () -> { var o = new ByteArrayOutputStream(); try (var w = new ObjectOutputStream(o)) { w.writeObject(new Rec(new ArrayList<>(List.of("se")), new HashMap<>(Map.of("a", 1)), 4)); } try (var in = new ObjectInputStream(new ByteArrayInputStream(o.toByteArray()))) { return in.readObject(); } }));
            r.add(t("serial2", () -> { var o = new ByteArrayOutputStream(); try (var w = new ObjectOutputStream(o)) { w.writeObject(new Impl(new ArrayList<>(List.of("si")), null)); } ClassLoader l = Impl.class.getClassLoader(); try (var in = new ObjectInputStream(new ByteArrayInputStream(o.toByteArray())) { @Override protected Class<?> resolveClass(ObjectStreamClass c) throws IOException, ClassNotFoundException { return Class.forName(c.getName(), false, l); } }) { return ((Impl) in.readObject()).f; } }));
            r.add(t("stream", () -> Stream.of("b", "a").sorted(Comparator.comparing(String::length).thenComparing(Comparator.naturalOrder())).collect(Collectors.groupingBy(String::length, TreeMap::new, Collectors.toList()))));
            r.add(t("intersect", () -> { Supplier<List<String>> s = (Supplier<List<String>> & Serializable) () -> List.of("i"); return s.get() + "" + (s instanceof Serializable); }));
            r.add(t("pattern", () -> { Object o = new ArrayList<>(List.of(1)); return switch (o) { case Map<?, ?> m -> "map"; case List<?> l when l.size() == 1 -> "list1"; default -> "no"; }; }));
            r.add(t("forName", () -> Class.forName("java.util.List", false, Impl.class.getClassLoader()) == List.class));
            r.add(t("load", () -> Impl.class.getClassLoader().loadClass("java.util.ArrayList") == ArrayList.class));
            r.add(t("isInstance", () -> Impl.class.getMethod("list", Map.class).getReturnType() == List.class));
            r.add(t("descriptor", () -> MethodType.fromMethodDescriptorString("(Ljava/util/Map;)Ljava/util/List;", Impl.class.getClassLoader()).returnType() == List.class));
            r.add(t("source", () -> { var s = Impl.class.getProtectionDomain().getCodeSource(); return s == null ? null : s.getLocation(); }));
            r.add(t("package", () -> Impl.class.getPackage().getName() + "|" + Impl.class.getModule().isNamed()));
            return r;
        }
    }
    /** Defines this class and its nested ones itself, whatever its parent has. */
    static class Child extends ClassLoader { Child(ClassLoader p) { super(p); }
        @Override protected Class<?> loadClass(String n, boolean r) throws ClassNotFoundException {
            Class<?> c = findLoadedClass(n); if (c != null) return c;
            if (n.startsWith("examples.NamesCopies")) try (var in = NamesCopies.class.getResourceAsStream(n.substring("examples.".length()) + ".class")) { byte[] b = in.readAllBytes(); return defineClass(n, b, 0, b.length); } catch (IOException e) { throw new ClassNotFoundException(n); }
            return super.loadClass(n, r); } }
    static String in(ClassLoader l) throws Exception { Class<?> c = l == null ? Work.class : l.loadClass("examples.NamesCopies$Work"); return (c == Work.class ? "same" : "own") + "\n" + ((List<?>) ((Callable<?>) c.getConstructor().newInstance()).call()).stream().map(String::valueOf).collect(Collectors.joining("\n")); }
    /** As the program loaded them. */
    public static String here() throws Exception { return in(null); }
    /** Its parent the program's loader, itself first. */
    public static String childFirst() throws Exception { return in(new Child(NamesCopies.class.getClassLoader())); }
    /** No parent. */
    public static String noParent() throws Exception { return in(new Child(null)); }
    /** A URLClassLoader, parent first. */
    public static String parentFirst() throws Exception { return in(new URLClassLoader(new URL[] {NamesCopies.class.getResource("NamesCopies.class").toURI().resolve("..").toURL()}, ClassLoader.getPlatformClassLoader())); }
}
