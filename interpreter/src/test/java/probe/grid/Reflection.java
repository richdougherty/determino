package probe.grid;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Externalizable;
import java.io.IOException;
import java.io.ObjectInput;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeSet;
import java.util.function.Function;

/** What a program learns and does by reflection: a line for each cell. */
public final class Reflection {
    private static final StringBuilder OUT = new StringBuilder();

    interface Cell {
        Object run() throws Throwable;
    }

    private static void cell(String name, Cell c) {
        String got;
        try {
            got = text(c.run());
        } catch (InvocationTargetException e) {
            got = "wrapped " + e.getCause().getClass().getName() + ": " + own(e.getCause().getMessage()) + " message " + e.getMessage();
        } catch (Throwable e) {
            got = "threw " + e.getClass().getName() + ": " + own(e.getMessage());
        }
        OUT.append(name).append(" = ").append(got.replace('\n', '|')).append('\n');
    }

    /** A message, without what differs from run to run, and without the JVM's own explanation of a null (the machine gives none). */
    private static String own(String message) {
        return message == null || message.startsWith("Cannot ") && message.endsWith(" is null") ? null
                : message.startsWith("java.lang.NullPointerException") ? "argument type mismatch"
                : message.replaceAll("@[0-9a-f]+", "@").replaceAll("\\$\\$(Lambda|Linked).*", "(a lambda)");
    }

    private static String text(Object o) {
        if (o == null) {
            return "null";
        }
        if (o.getClass().isArray()) {
            List<String> all = new ArrayList<>();
            for (int i = 0; i < Array.getLength(o); i++) {
                all.add(text(Array.get(o, i)));
            }
            return o.getClass().getSimpleName() + all;
        }
        return o + (o instanceof Number || o instanceof Character ? ":" + o.getClass().getSimpleName() : "");
    }

    /** Several of something whose order a JVM leaves open. */
    private static <T> String sorted(T[] all, Function<T, Object> f) {
        return Arrays.stream(all).map(x -> text(f.apply(x))).sorted().toList().toString();
    }

    public static Object run(String part) throws Throwable {
        OUT.setLength(0);
        switch (part) {
            case "facts" -> facts();
            case "members" -> members();
            case "annotations" -> annotations();
            case "calls" -> calls();
            case "fields" -> fields();
            case "proxies" -> proxies();
            case "loaders" -> loaders();
            case "serialization" -> serialization();
            case "handles" -> handles();
            default -> throw new IllegalArgumentException(part);
        }
        return OUT.toString();
    }

    static final class Places {
        boolean z;
        byte b;
        short s;
        char c;
        int i;
        long j;
        float f;
        double d;
        String text;
        long[] longs;
        final int fixed = 1;
        static volatile long shared;
        static final String NAME = "name";
    }

    /** What a Lookup and a VarHandle say of themselves: where they may look, and which accesses there are. */
    private static void handles() throws Exception {
        MethodHandles.Lookup own = MethodHandles.lookup();
        MethodHandles.Lookup in = MethodHandles.privateLookupIn(Places.class, own);
        cell("lookups", () -> own + " " + own.lookupModes() + ", " + in + " " + in.lookupModes() + ", " + MethodHandles.publicLookup() + " " + MethodHandles.publicLookup().lookupModes());
        cell("lookups in", () -> own.in(String.class) + " " + own.in(String.class).lookupModes() + " " + own.in(Places.class).lookupModes() + " " + own.dropLookupMode(2).lookupModes());
        cell("the same public lookup", () -> MethodHandles.publicLookup() == MethodHandles.publicLookup());
        cell("ensureInitialized, findClass, accessClass", () -> in.ensureInitialized(Pair.class) + " " + own.findClass("probe.grid.Reflection$Base") + " " + own.accessClass(Base.class));
        java.util.Map<String, VarHandle> all = new java.util.LinkedHashMap<>();
        for (Field f : Places.class.getDeclaredFields()) {
            all.put(f.getName(), Modifier.isStatic(f.getModifiers()) ? in.findStaticVarHandle(Places.class, f.getName(), f.getType()) : in.findVarHandle(Places.class, f.getName(), f.getType()));
        }
        for (Class<?> array : new Class<?>[] {boolean[].class, byte[].class, char[].class, int[].class, double[].class, String[].class, int[][].class}) {
            all.put("elements of " + array.getSimpleName(), MethodHandles.arrayElementVarHandle(array));
        }
        for (Class<?> array : new Class<?>[] {short[].class, char[].class, int[].class, long[].class, float[].class, double[].class}) {
            all.put("bytes as " + array.getSimpleName(), MethodHandles.byteArrayViewVarHandle(array, java.nio.ByteOrder.LITTLE_ENDIAN));
        }
        all.forEach((name, v) -> {
            cell(name, () -> v.varType() + " " + v.coordinateTypes() + " " + v.hasInvokeExactBehavior());
            for (VarHandle.AccessMode mode : VarHandle.AccessMode.values()) {
                cell(name + " " + mode, () -> v.isAccessModeSupported(mode) + " " + v.accessModeType(mode));
            }
        });
    }

    // ---- what there is to look at ----

    enum Colour {
        RED, GREEN {
            @Override
            public String toString() {
                return "g";
            }
        }
    }

    record Pair<A extends Comparable<A>, B>(@Tag("first") A a, B... b) {
        Pair {
            java.util.Objects.requireNonNull(a);
        }
    }

    sealed interface Shape permits Round, Flat {}

    static final class Round implements Shape {}

    static non-sealed class Flat implements Shape {}

    @Retention(RetentionPolicy.RUNTIME)
    @Inherited
    @interface Full {
        int i() default 3;

        long l() default 1L << 40;

        double d() default 0.1;

        float f() default 1.5f;

        byte b() default -1;

        char c() default 'x';

        short s() default 300;

        boolean z() default true;

        String t() default "t\"\n";

        Class<?> k() default int[].class;

        Colour e() default Colour.GREEN;

        Tag n() default @Tag("in");

        int[] is() default {1, 2};

        String[] ts() default {};

        Tag[] ns() default {@Tag("a"), @Tag("b")};

        Class<?>[] ks() default {void.class, Map.Entry.class};
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(Tags.class)
    @interface Tag {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @interface Tags {
        Tag[] value();
    }

    @Retention(RetentionPolicy.CLASS)
    @interface Unseen {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_USE)
    @interface OnType {
        int value() default 0;
    }

    @Full(i = 9, ts = {"p", "q"})
    @Tag("one")
    @Unseen
    static class Base<T extends Number & Comparable<T>> {
        protected int inherited = 1;
        public static final String CONST = "c";
        transient volatile long tv;

        public T same(T t) {
            return t;
        }

        protected void hidden() {}

        public String over() {
            return "base";
        }

        static String st() {
            return "base st";
        }
    }

    @Tag("x")
    @Tag("y")
    static class Sub extends Base<Integer> implements Comparable<Sub>, Runnable {
        private final Map<String, ? super List<int[]>> map = new HashMap<>();
        public @OnType(4) String @OnType(5) [] ann;
        @Deprecated
        public int old;

        public Sub() {}

        private Sub(@Tag("p") int a, @Unseen String b, @Tag("q") @Tag("r") Object... rest) throws IOException {
            if (a < 0) {
                throw new IOException("negative");
            }
            old = a;
        }

        @Override
        public Integer same(Integer t) {
            return t + 1;
        }

        @Override
        public String over() {
            return "sub";
        }

        @Override
        public int compareTo(Sub o) {
            return 0;
        }

        @Override
        public synchronized void run() {
            throw new IllegalStateException("ran");
        }

        private static strictfp <X extends Exception, Y> Y generic(X x, List<? extends Y> ys, Y[] z, int... more) throws X {
            return ys.get(0);
        }

        final class Inner {
            final int q;

            Inner(int q) {
                this.q = q;
            }
        }
    }

    static Object local() {
        class Local {}
        return new Local();
    }

    static final Object ANONYMOUS = new Object() {};
    static final Runnable LAMBDA = () -> {};

    private static Map<String, Class<?>> classes() {
        Map<String, Class<?>> all = new LinkedHashMap<>();
        for (Class<?> c : new Class<?>[] {int.class, void.class, int[].class, String[][].class, Object.class, String.class, Map.Entry.class, Runnable.class, Thread.State.class, Integer.class,
            Reflection.class, Colour.class, Colour.GREEN.getClass(), Pair.class, Shape.class, Round.class, Flat.class, Full.class, Base.class, Sub.class, Sub.Inner.class, Sub[].class,
            local().getClass(), ANONYMOUS.getClass()}) {
            all.put(c.getTypeName(), c);
        }
        return all;
    }

    private static void facts() {
        classes().forEach((name, c) -> {
            String n = name + " ";
            cell(n + "names", () -> c.getName() + " " + c.getSimpleName() + " " + c.getCanonicalName() + " " + c.descriptorString() + " " + c.getPackageName() + " " + c);
            cell(n + "generic", c::toGenericString);
            cell(n + "modifiers", () -> Modifier.toString(c.getModifiers()) + " " + c.accessFlags());
            cell(n + "super", () -> c.getSuperclass() + " " + c.getGenericSuperclass());
            cell(n + "interfaces", () -> Arrays.toString(c.getInterfaces()) + " " + Arrays.toString(c.getGenericInterfaces()));
            cell(n + "parameters", () -> Arrays.toString(c.getTypeParameters()));
            cell(n + "kind", () -> List.of(c.isEnum(), c.isRecord(), c.isSealed(), c.isInterface(), c.isAnnotation(), c.isAnonymousClass(), c.isLocalClass(), c.isMemberClass(), c.isSynthetic(), c.isHidden(), c.isPrimitive(), c.isArray()));
            cell(n + "around", () -> c.getEnclosingClass() + " " + c.getDeclaringClass() + " " + c.getEnclosingMethod() + " " + c.getEnclosingConstructor());
            cell(n + "within", () -> sorted(c.getDeclaredClasses(), Class::getName));
            cell(n + "host", () -> c.getNestHost() + " " + c.isNestmateOf(Reflection.class) + " " + c.isNestmateOf(c));
            cell(n + "permitted", () -> c.getPermittedSubclasses() == null ? null : sorted(c.getPermittedSubclasses(), Class::getName));
            cell(n + "constants", () -> Arrays.toString(c.getEnumConstants()));
            cell(n + "array", () -> c.arrayType() + " " + c.componentType());
            cell(n + "package", () -> c.getPackage() == null ? null : c.getPackage().getName());
        });
        cell("assertions of the JDK's", String.class::desiredAssertionStatus);
        cell("nest members", () -> sorted(Pair.class.getNestMembers(), Class::getName).length() > 0 && Pair.class.getNestMembers()[0] == Reflection.class);
        cell("record", () -> {
            StringBuilder b = new StringBuilder();
            for (RecordComponent r : Pair.class.getRecordComponents()) {
                b.append(r).append(' ').append(r.getGenericType()).append(' ').append(r.getAccessor()).append(' ').append(Arrays.toString(r.getAnnotations())).append(';');
            }
            return b;
        });
        cell("lambda", () -> LAMBDA.getClass().isHidden() + " " + LAMBDA.getClass().isSynthetic() + " " + Arrays.toString(LAMBDA.getClass().getInterfaces()));
        for (String name : new String[] {"java.lang.String", "[I", "[Ljava.lang.String;", "[[J", "int", "java/lang/String", "no.Such", "[Lno.Such;", "", "[", "[V", "[X", "probe.grid.Reflection$Sub$Inner", "[int", "Ljava.lang.String;"}) {
            cell("forName " + name, () -> Class.forName(name));
            cell("forName with null loader " + name, () -> Class.forName(name, false, null));
            cell("loadClass " + name, () -> Reflection.class.getClassLoader().loadClass(name));
        }
        cell("cast", () -> Integer.class.cast("s"));
        cell("asSubclass", () -> Integer.class.asSubclass(String.class));
    }

    private static String told(Executable e) {
        StringBuilder b = new StringBuilder(e.toString()).append(' ').append(e.toGenericString()).append(' ').append(e.accessFlags()).append(' ').append(e.isVarArgs()).append(e.isSynthetic());
        b.append(Arrays.toString(e.getGenericParameterTypes())).append(Arrays.toString(e.getGenericExceptionTypes())).append(Arrays.toString(e.getTypeParameters()));
        for (Parameter p : e.getParameters()) {
            b.append(' ').append(p).append(p.isNamePresent()).append(p.isImplicit()).append(p.isVarArgs());
        }
        return b.toString();
    }

    private static void members() {
        for (Class<?> c : new Class<?>[] {Base.class, Sub.class, Sub.Inner.class, Pair.class, Colour.class, Shape.class, Full.class, int[].class, int.class, Number.class, Comparator.class}) {
            String n = c.getTypeName() + " ";
            cell(n + "declared methods", () -> sorted(c.getDeclaredMethods(), Reflection::told));
            cell(n + "methods", () -> sorted(c.getMethods(), Method::toString));
            cell(n + "declared constructors", () -> sorted(c.getDeclaredConstructors(), Reflection::told));
            cell(n + "constructors", () -> sorted(c.getConstructors(), Constructor::toString));
            cell(n + "declared fields", () -> sorted(c.getDeclaredFields(), f -> f.toGenericString() + " " + f.accessFlags() + f.isSynthetic() + f.isEnumConstant()));
            cell(n + "fields", () -> sorted(c.getFields(), Field::toString));
        }
        cell("getMethod inherited", () -> Sub.class.getMethod("same", Number.class));
        cell("getMethod bridge", () -> Sub.class.getDeclaredMethod("same", Number.class).isBridge());
        cell("getMethod private", () -> Sub.class.getMethod("generic", Exception.class, List.class, Object[].class, int[].class));
        cell("getMethod absent", () -> Sub.class.getMethod("none", int.class, String[].class, null));
        cell("getDeclaredMethod inherited", () -> Sub.class.getDeclaredMethod("hidden"));
        cell("getField inherited", () -> Sub.class.getField("CONST"));
        cell("getField absent", () -> Sub.class.getField("inherited"));
        cell("getDeclaredField absent", () -> Sub.class.getDeclaredField("inherited"));
        cell("getConstructor absent", () -> Sub.class.getConstructor(int.class));
        cell("getConstructor private", () -> Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class));
        cell("getField null", () -> Sub.class.getField(null));
        cell("equal", () -> Sub.class.getMethod("over").equals(Sub.class.getMethod("over")) + " " + (Sub.class.getMethod("over") == Sub.class.getMethod("over")) + " " + Sub.class.getMethod("over").equals(Base.class.getMethod("over")));
        cell("hash", () -> Sub.class.getMethod("over").hashCode() + " " + Sub.class.getField("old").hashCode());
        cell("field of a length", () -> int[].class.getDeclaredField("length"));
    }

    private static void annotations() {
        for (Class<?> c : new Class<?>[] {Base.class, Sub.class, Full.class, Tag.class, String.class, FunctionalInterface.class, Runnable.class}) {
            cell(c.getSimpleName() + " annotations", () -> sorted(c.getAnnotations(), Annotation::toString));
            cell(c.getSimpleName() + " declared", () -> sorted(c.getDeclaredAnnotations(), Annotation::toString));
        }
        cell("one", () -> Sub.class.getAnnotation(Tag.class));
        cell("by type", () -> Sub.class.getAnnotationsByType(Tag.class));
        cell("inherited", () -> Sub.class.getAnnotation(Full.class).i() + " " + Sub.class.isAnnotationPresent(Full.class) + Sub.class.isAnnotationPresent(Unseen.class));
        cell("values", () -> {
            Full f = Base.class.getAnnotation(Full.class);
            return List.of(f.i(), f.l(), f.d(), f.f(), f.b(), f.c(), f.s(), f.z(), f.t(), f.k(), f.e(), f.n(), f.is()[1], f.ts()[0], f.ns()[1].value(), f.ks()[0]);
        });
        cell("annotationType", () -> Sub.class.getAnnotation(Full.class).annotationType());
        cell("equal", () -> Sub.class.getAnnotation(Full.class).equals(Base.class.getAnnotation(Full.class)) + " " + Pair.class.getRecordComponents()[0].getAnnotation(Tag.class).equals(Sub.class.getAnnotationsByType(Tag.class)[0]));
        cell("hash", () -> Sub.class.getAnnotationsByType(Tag.class)[0].hashCode());
        cell("arrays are copies", () -> {
            Full f = Base.class.getAnnotation(Full.class);
            f.is()[0] = 77;
            return f.is()[0];
        });
        cell("defaults", () -> sorted(Full.class.getDeclaredMethods(), m -> m.getName() + text(m.getDefaultValue())));
        cell("on a field", () -> Sub.class.getField("old").getAnnotations());
        cell("on parameters", () -> Arrays.deepToString(Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class).getParameterAnnotations()));
        cell("on a parameter", () -> Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class).getParameters()[2].getAnnotationsByType(Tag.class));
        cell("on a type", () -> Sub.class.getField("ann").getAnnotatedType());
        cell("on a method of the JDK's", () -> Thread.class.getMethod("stop").getAnnotation(Deprecated.class));
    }

    // ---- calls ----

    public static String prim(boolean z, byte b, char c, short s, int i, long l, float f, double d) {
        return z + "," + b + "," + (int) c + "," + s + "," + i + "," + l + "," + f + "," + d;
    }

    public static String takes(int i) {
        return "int " + i;
    }

    public static String takes(long l) {
        return "long " + l;
    }

    public static String takes(double d) {
        return "double " + d;
    }

    public static String takes(char c) {
        return "char " + c;
    }

    public static String takes(boolean z) {
        return "boolean " + z;
    }

    public static String takes(byte b) {
        return "byte " + b;
    }

    public static String takes(short s) {
        return "short " + s;
    }

    public static String takes(float f) {
        return "float " + f;
    }

    public static String takes(Object o) {
        return "Object " + (o.getClass().isArray() ? o.getClass().getName() : o);
    }

    public static String takes(Number o) {
        return "Number " + o;
    }

    public static String takes(int[] o) {
        return "int[] " + (o == null ? "null" : o.length);
    }

    public static void nothing() {}

    public static byte small() {
        return -3;
    }

    public static Object throwsThis(Throwable t) throws Throwable {
        throw t;
    }

    abstract static class Abstract {
        Abstract() {}

        abstract int f();
    }

    static class BadInit {
        static final int X = Integer.parseInt("x");

        BadInit() {}

        static void go() {}
    }

    static class Caller {
        private int secret = 5;

        private int priv(int x) {
            return secret + x;
        }
    }

    private static void calls() throws Exception {
        Object[] values = {(byte) 1, (short) 2, 'c', 4, 5L, 6f, 7d, true, "s", null, new int[2], new Object[0]};
        for (Method m : Arrays.stream(Reflection.class.getDeclaredMethods()).filter(m -> m.getName().equals("takes")).sorted(Comparator.comparing(Method::toString)).toList()) {
            for (Object v : values) {
                cell("invoke " + Arrays.toString(m.getParameterTypes()) + " with " + (v == null ? null : v.getClass().getSimpleName()), () -> m.invoke(null, v));
            }
            cell("invoke " + Arrays.toString(m.getParameterTypes()) + " with none", () -> m.invoke(null));
            cell("invoke " + Arrays.toString(m.getParameterTypes()) + " with two", () -> m.invoke(null, 1, 2));
        }
        cell("all kinds", () -> Reflection.class.getMethod("prim", boolean.class, byte.class, char.class, short.class, int.class, long.class, float.class, double.class)
                .invoke("ignored", true, (byte) -1, 'a', (short) 3, 'b', 5, 6L, 7f));
        cell("nothing", () -> Reflection.class.getMethod("nothing").invoke(null));
        cell("nothing, null arguments", () -> Reflection.class.getMethod("nothing").invoke(null, (Object[]) null));
        cell("small", () -> Reflection.class.getMethod("small").invoke(null));
        for (Throwable t : new Throwable[] {new IOException("io"), new Error("e"), new ClassCastException("cce"), new NullPointerException("npe"), new IllegalArgumentException("iae"), new InvocationTargetException(new Exception("in"))}) {
            cell("throws " + t.getClass().getSimpleName(), () -> Reflection.class.getMethod("throwsThis", Throwable.class).invoke(null, t));
        }
        Method over = Base.class.getMethod("over");
        over.setAccessible(true);
        cell("virtual", () -> over.invoke(new Sub()) + " " + over.invoke(new Base<Integer>()));
        cell("no receiver", () -> over.invoke(null));
        cell("wrong receiver", () -> over.invoke("s"));
        cell("bridge", () -> Base.class.getMethod("same", Number.class).invoke(new Sub(), 4));
        cell("bridge, wrong", () -> Base.class.getMethod("same", Number.class).invoke(new Sub(), 4L));
        cell("interface", () -> Comparable.class.getMethod("compareTo", Object.class).invoke("a", "b"));
        cell("of Object", () -> Object.class.getMethod("toString").invoke(5));
        cell("on an array", () -> Object.class.getMethod("getClass").invoke(new int[1]));
        cell("private of a nest mate", () -> Caller.class.getDeclaredMethod("priv", int.class).invoke(new Caller(), 3));
        cell("not accessible", () -> ArrayList.class.getDeclaredMethod("grow").invoke(new ArrayList<>()));
        cell("setAccessible refused", () -> {
            ArrayList.class.getDeclaredMethod("grow").setAccessible(true);
            return "allowed";
        });
        cell("trySetAccessible", () -> ArrayList.class.getDeclaredMethod("grow").trySetAccessible());
        cell("canAccess", () -> Caller.class.getDeclaredMethod("priv", int.class).canAccess(new Caller()));
        cell("synchronized, throws", () -> Sub.class.getMethod("run").invoke(new Sub()));
        cell("caller sensitive", () -> Class.class.getMethod("forName", String.class).invoke(null, "probe.grid.Reflection$Sub"));
        cell("getMethod on itself", () -> Method.class.getMethod("invoke", Object.class, Object[].class).invoke(over, new Sub(), new Object[0]));

        cell("new", () -> Sub.class.getConstructor().newInstance().old);
        cell("new private", () -> ((Sub) Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class).newInstance(6, null, new Object[0])).old);
        cell("new, throws", () -> Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class).newInstance(-6, null, null));
        cell("new, too few", () -> Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class).newInstance(-6));
        cell("new, mismatch", () -> Sub.class.getDeclaredConstructor(int.class, String.class, Object[].class).newInstance("a", "b", null));
        cell("new inner", () -> ((Sub.Inner) Sub.Inner.class.getDeclaredConstructor(Sub.class, int.class).newInstance(new Sub(), 8)).q);
        cell("new abstract", () -> Abstract.class.getDeclaredConstructor().newInstance());
        cell("new enum", () -> Colour.class.getDeclaredConstructors()[0].newInstance("X", 3));
        cell("new record", () -> Pair.class.getDeclaredConstructors()[0].newInstance("a", new Object[] {1}).toString().startsWith("Pair[a=a, b=[Ljava.lang.Object;@"));
        cell("new record, refused", () -> Pair.class.getDeclaredConstructors()[0].newInstance(null, null));
        cell("Class.newInstance", () -> Sub.class.newInstance().over());
        cell("Class.newInstance of an interface", () -> Shape.class.newInstance());
        cell("Class.newInstance of an array", () -> int[].class.newInstance());
        cell("Class.newInstance without one", () -> Integer.class.newInstance());
        cell("bad initializer", () -> BadInit.class.getDeclaredMethod("go").invoke(null));
        cell("bad initializer again", () -> BadInit.class.getDeclaredConstructor().newInstance());
    }

    // ---- fields ----

    static class Holder {
        boolean z = true;
        byte b = 1;
        char c = 'c';
        short s = 3;
        int i = 4;
        long l = 5;
        float f = 6;
        double d = 7;
        String t = "t";
        final int fin = 8;
        volatile int vol = 9;
        static int st = 10;
        static final Object SF = "sf";
    }

    private static void fields() throws Exception {
        Object[] values = {true, (byte) 21, 'k', (short) 23, 24, 25L, 26f, 27d, "text", null};
        for (Field f : Arrays.stream(Holder.class.getDeclaredFields()).sorted(Comparator.comparing(Field::getName)).toList()) {
            String n = f.getName() + " ";
            Holder h = new Holder();
            cell(n + "get", () -> f.get(h));
            cell(n + "getBoolean", () -> f.getBoolean(h));
            cell(n + "getByte", () -> f.getByte(h));
            cell(n + "getChar", () -> f.getChar(h));
            cell(n + "getShort", () -> f.getShort(h));
            cell(n + "getInt", () -> f.getInt(h));
            cell(n + "getLong", () -> f.getLong(h));
            cell(n + "getFloat", () -> f.getFloat(h));
            cell(n + "getDouble", () -> f.getDouble(h));
            for (Object v : values) {
                cell(n + "set " + text(v), () -> {
                    f.set(h, v);
                    return f.get(h);
                });
            }
            cell(n + "setInt", () -> {
                f.setInt(h, 31);
                return f.get(h);
            });
            cell(n + "setChar", () -> {
                f.setChar(h, 'v');
                return f.get(h);
            });
            cell(n + "setByte", () -> {
                f.setByte(h, (byte) 33);
                return f.get(h);
            });
            cell(n + "setLong", () -> {
                f.setLong(h, 34);
                return f.get(h);
            });
            cell(n + "setBoolean", () -> {
                f.setBoolean(h, false);
                return f.get(h);
            });
            cell(n + "of null", () -> f.get(null));
            cell(n + "of another", () -> f.get("s"));
            cell(n + "set, accessible", () -> {
                f.setAccessible(true);
                f.set(h, f.get(h));
                return f.get(h);
            });
        }
        cell("not accessible", () -> String.class.getDeclaredField("value").get("s"));
        cell("setAccessible refused", () -> {
            String.class.getDeclaredField("value").setAccessible(true);
            return "allowed";
        });
        for (Object a : new Object[] {new boolean[1], new byte[1], new char[1], new short[1], new int[1], new long[1], new float[1], new double[1], new String[1], "none", null}) {
            String n = "array " + (a == null ? null : a.getClass().getSimpleName()) + " ";
            cell(n + "length", () -> Array.getLength(a));
            cell(n + "get", () -> Array.get(a, 0));
            cell(n + "get past", () -> Array.get(a, 1));
            cell(n + "getInt", () -> Array.getInt(a, 0));
            cell(n + "getInt past", () -> Array.getInt(a, -1));
            cell(n + "getDouble", () -> Array.getDouble(a, 0));
            cell(n + "getBoolean", () -> Array.getBoolean(a, 0));
            cell(n + "setByte", () -> {
                Array.setByte(a, 0, (byte) 3);
                return Array.get(a, 0);
            });
            cell(n + "setLong", () -> {
                Array.setLong(a, 0, 3);
                return Array.get(a, 0);
            });
            cell(n + "set past", () -> {
                Array.set(a, 1, null);
                return null;
            });
            for (Object v : values) {
                cell(n + "set " + text(v), () -> {
                    Array.set(a, 0, v);
                    return Array.get(a, 0);
                });
            }
        }
        cell("new array", () -> Array.newInstance(int.class, 2, 3));
        cell("new array of void", () -> Array.newInstance(void.class, 2));
        cell("new array, negative", () -> Array.newInstance(int.class, -1));
        cell("new array, no dimensions", () -> Array.newInstance(int.class, new int[0]));
    }

    // ---- proxies ----

    public interface Greets {
        String hi(String who);

        default String twice(String who) {
            return hi(who) + hi(who);
        }

        int count(int a, long b, double c) throws IOException;
    }

    interface Hidden {
        void go();
    }

    private static void proxies() {
        ClassLoader cl = Reflection.class.getClassLoader();
        InvocationHandler h = (p, m, args) -> switch (m.getName()) {
            case "hi" -> "hi " + args[0];
            case "twice" -> InvocationHandler.invokeDefault(p, m, args);
            case "count" -> args.length + (Integer) args[0];
            case "hashCode" -> 7;
            case "equals" -> p == args[0];
            case "toString" -> "proxy";
            case "go" -> throw new IOException("checked");
            case "run" -> throw new IllegalStateException("unchecked");
            default -> null;
        };
        Greets g = (Greets) Proxy.newProxyInstance(cl, new Class<?>[] {Greets.class, Runnable.class}, h);
        cell("call", () -> g.hi("a"));
        cell("call count", () -> g.count(1, 2, 3));
        cell("object's", () -> g + " " + g.hashCode() + " " + g.equals(g) + g.equals("x"));
        cell("throws unchecked", () -> {
            ((Runnable) g).run();
            return null;
        });
        cell("throws checked", () -> {
            ((Hidden) Proxy.newProxyInstance(cl, new Class<?>[] {Hidden.class}, h)).go();
            return null;
        });
        cell("null for a primitive", () -> ((Greets) Proxy.newProxyInstance(cl, new Class<?>[] {Greets.class}, (p, m, args) -> null)).count(1, 2, 3));
        cell("wrong type", () -> ((Greets) Proxy.newProxyInstance(cl, new Class<?>[] {Greets.class}, (p, m, args) -> 5)).hi(""));
        cell("same class", () -> Proxy.getProxyClass(cl, Greets.class, Runnable.class) == g.getClass());
        cell("isProxyClass", () -> Proxy.isProxyClass(g.getClass()) + " " + Proxy.isProxyClass(String.class));
        cell("handler", () -> Proxy.getInvocationHandler(g) == h);
        cell("no handler", () -> Proxy.getInvocationHandler("s"));
        cell("facts", () -> Arrays.toString(g.getClass().getInterfaces()) + Modifier.toString(g.getClass().getModifiers()) + g.getClass().getSuperclass());
        cell("not an interface", () -> Proxy.newProxyInstance(cl, new Class<?>[] {String.class}, h));
        cell("twice the same", () -> Proxy.newProxyInstance(cl, new Class<?>[] {Runnable.class, Runnable.class}, h));
        cell("no interface", () -> Proxy.newProxyInstance(cl, new Class<?>[0], h).toString());
        cell("null handler", () -> Proxy.newProxyInstance(cl, new Class<?>[0], null));
    }

    // ---- loaders and modules ----

    static final class Own extends ClassLoader {
        final byte[] bytes;

        Own(byte[] bytes) {
            super("own", Reflection.class.getClassLoader());
            this.bytes = bytes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!name.equals("A")) {
                throw new ClassNotFoundException("own has no " + name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }

        Class<?> as(String name) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /** The smallest class there is: public class A, with no constructor and one constant. */
    private static byte[] smallest() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        java.io.DataOutputStream d = new java.io.DataOutputStream(bytes);
        d.writeInt(0xCAFEBABE);
        d.writeInt(52);
        d.writeShort(9);
        d.writeByte(1);
        d.writeUTF("A");
        d.writeByte(7);
        d.writeShort(1);
        d.writeByte(1);
        d.writeUTF("java/lang/Object");
        d.writeByte(7);
        d.writeShort(3);
        d.writeByte(1);
        d.writeUTF("X");
        d.writeByte(1);
        d.writeUTF("I");
        d.writeByte(1);
        d.writeUTF("ConstantValue");
        d.writeByte(3);
        d.writeInt(42);
        for (int s : new int[] {0x21, 2, 4, 0, 1, 0x19, 5, 6, 1, 7}) {
            d.writeShort(s);
        }
        d.writeInt(2);
        for (int s : new int[] {8, 0, 0}) {
            d.writeShort(s);
        }
        return bytes.toByteArray();
    }

    private static void loaders() throws Exception {
        ClassLoader app = Reflection.class.getClassLoader();
        for (Class<?> c : new Class<?>[] {String.class, int.class, int[].class, java.sql.Connection.class, java.util.logging.Logger.class}) {
            cell(c.getName() + " loader", () -> c.getClassLoader() == null ? null : c.getClassLoader().getName());
            cell(c.getName() + " module", () -> c.getModule().getName() + " " + c.getModule().isNamed() + " " + c.getModule().isOpen(c.getPackageName().isEmpty() ? "java.lang" : c.getPackageName()));
        }
        cell("own loader", () -> app != null && Sub[].class.getClassLoader() == app);
        cell("own module", () -> Reflection.class.getModule().isNamed() + " " + (Reflection.class.getModule() == app.getUnnamedModule()));
        cell("context", () -> Thread.currentThread().getContextClassLoader() == ClassLoader.getSystemClassLoader());
        cell("context of a new thread", () -> new Thread(() -> {}).getContextClassLoader() == ClassLoader.getSystemClassLoader());
        cell("parents", () -> ClassLoader.getPlatformClassLoader().getName() + " " + ClassLoader.getPlatformClassLoader().getParent());
        cell("reads", () -> Reflection.class.getModule().canRead(String.class.getModule()) + " " + String.class.getModule().isExported("java.util") + String.class.getModule().isExported("jdk.internal.misc") + String.class.getModule().isExported("jdk.internal.misc", Reflection.class.getModule()));
        cell("layer", () -> ModuleLayer.boot().findModule("java.base").get() == Object.class.getModule());
        cell("services", () -> {
            TreeSet<String> names = new TreeSet<>();
            ServiceLoader.load(java.nio.file.spi.FileSystemProvider.class).forEach(p -> names.add(p.getScheme()));
            return names;
        });
        cell("no services", () -> ServiceLoader.load(Runnable.class).findFirst());
        cell("no resource", () -> Reflection.class.getResource("none") + " " + app.getResource("none") + " " + Reflection.class.getResourceAsStream("/none"));
        cell("a class file of the JDK's", () -> {
            try (java.io.InputStream in = Object.class.getResourceAsStream("Object.class")) {
                return in.readNBytes(4);
            }
        });
        Own own = new Own(smallest());
        cell("defined", () -> {
            Class<?> a = own.loadClass("A");
            return a + " " + (a.getClassLoader() == own) + (own.loadClass("A") == a) + a.getField("X").getInt(null) + a.getModule().isNamed() + (a.getModule() == own.getUnnamedModule()) + a.getClassLoader().getName();
        });
        cell("defined, by name", () -> Class.forName("A", true, own).getClassLoader() == own);
        cell("defined, arrays by name", () -> Class.forName("[[LA;", true, own));
        cell("not seen from here", () -> Class.forName("A"));
        cell("own loader has none", () -> Class.forName("B", true, own));
        cell("own loader asks its parent", () -> own.loadClass("probe.grid.Reflection$Sub") == Sub.class);
        cell("defined twice", () -> {
            String said = "";
            try {
                own.as("A");
            } catch (LinkageError e) {
                said = e.getMessage().replaceAll("@[0-9a-f]+", "@");
            }
            return said;
        });
        cell("defined, wrong name", () -> new Own(smallest()).as("C"));
        cell("defined, no class file", () -> new Own(new byte[10]).as("C"));
        cell("defined, cut short", () -> new Own(Arrays.copyOf(smallest(), 60)).as("A").getName());
        cell("defined, in java.lang", () -> new Own(smallest()).as("java.lang.A"));
    }

    // ---- serialization ----

    static class Plain {
        int p = 1;

        Plain() {
            p = 2;
        }
    }

    static class Node extends Plain implements Serializable {
        private static final long serialVersionUID = 3;
        int i = 5;
        transient int t = 6;
        final String s;
        Node next;
        Colour c = Colour.GREEN;
        double[] ds = {1, Double.NaN};

        Node(String s) {
            this.s = s;
            p = 9;
        }

        @Override
        public String toString() {
            return p + " " + i + " " + t + " " + s + " " + (next == this) + " " + c + (c == Colour.GREEN) + Arrays.toString(ds);
        }
    }

    static class Hooks implements Serializable {
        String log = "";

        private void writeObject(ObjectOutputStream o) throws IOException {
            log += "w";
            o.defaultWriteObject();
            o.writeInt(4);
        }

        private void readObject(ObjectInputStream o) throws IOException, ClassNotFoundException {
            o.defaultReadObject();
            log += "r" + o.readInt();
        }

        private Object readResolve() {
            return log + "resolved";
        }
    }

    public static class Ext implements Externalizable {
        int v;

        @Override
        public void writeExternal(ObjectOutput o) throws IOException {
            o.writeInt(v);
        }

        @Override
        public void readExternal(ObjectInput o) throws IOException {
            v = o.readInt() + 1;
        }
    }

    record Point(int x, String y) implements Serializable {
        Point {
            if (x < 0) {
                throw new IllegalArgumentException("x");
            }
        }
    }

    record Wide(boolean z, String a, byte b, char c, Object o, short s, long l, float f, double d, int[] is) implements Serializable {}

    private static byte[] written(Object o) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(b)) {
            out.writeObject(o);
        }
        return b.toByteArray();
    }

    private static Object back(byte[] b) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(b))) {
            return in.readObject();
        }
    }

    private static void serialization() throws Exception {
        Node n = new Node("a");
        n.next = n;
        n.i = 50;
        cell("object", () -> back(written(n)));
        cell("object, bytes", () -> written(n));
        cell("hooks", () -> back(written(new Hooks())));
        cell("externalizable", () -> {
            Ext e = new Ext();
            e.v = 7;
            return ((Ext) back(written(e))).v;
        });
        cell("record", () -> back(written(new Point(1, "y"))));
        cell("record of all kinds", () -> {
            Wide w = (Wide) back(written(new Wide(true, "a", (byte) -2, 'c', 5, (short) -300, 1L << 40, 1.5f, -0.0, new int[] {3})));
            return w.z + w.a + w.b + w.c + w.o + w.s + " " + w.l + " " + w.f + w.d + w.is[0];
        });
        cell("record its constructor refuses", () -> {
            byte[] b = written(new Point(0x01020304, "y"));
            for (int i = 0; i < b.length - 3; i++) {
                if (b[i] == 1 && b[i + 1] == 2 && b[i + 2] == 3 && b[i + 3] == 4) {
                    b[i] = -1;
                }
            }
            return back(b);
        });
        cell("not serializable", () -> written(new Plain()));
        cell("not serializable within", () -> written(new Object[] {1, new Plain()}));
        cell("collections", () -> back(written(new ArrayList<>(List.of(1, "b", List.of(2L), Map.of("k", 'v'), new TreeSet<>(List.of(3, 1)), java.util.Optional.class)))));
        cell("arrays", () -> back(written(new Object[] {new int[] {1}, new String[][] {{"a"}, null}, new boolean[1]})));
        cell("lambda", () -> written(LAMBDA).length);
        cell("proxy", () -> written(Proxy.newProxyInstance(Reflection.class.getClassLoader(), new Class<?>[] {Hidden.class}, (InvocationHandler & Serializable) (p, m, a) -> null)).length > 0);
        cell("exception", () -> back(written(new IllegalStateException("m", new IOException("c")))) + " " + ((Throwable) back(written(new Error("e")))).getStackTrace()[0].getMethodName());
        cell("computed uid", () -> ObjectStreamClass.lookup(Hooks.class).getSerialVersionUID() + " " + ObjectStreamClass.lookup(Point.class).getSerialVersionUID() + " " + ObjectStreamClass.lookup(Ext.class));
        cell("no class", () -> {
            byte[] b = written(new Point(1, "y"));
            String s = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).replace("Point", "Joint");
            return back(s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        });
        cell("cut short", () -> back(Arrays.copyOf(written(n), 40)));
    }

    private Reflection() {}
}
