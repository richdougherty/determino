import java.lang.invoke.*;
import java.util.*;
import static java.lang.invoke.MethodType.methodType;

/** Method handles, as programs find, combine and call them. */
public class Handles {
    static final MethodHandles.Lookup L = MethodHandles.lookup();

    static class Base {
        protected String name = "base";
        String who() { return "Base " + name; }
        private int hidden(int x) { return x + 1; }
    }
    static class Sub extends Base {
        final long number;
        static double ratio = 0.5;
        Sub(long n) { number = n; name = "sub"; }
        @Override String who() { return "Sub " + name + " " + number; }
        String above() throws Throwable {
            return (String) L.in(Sub.class).findSpecial(Base.class, "who", methodType(String.class), Sub.class).invokeExact(this);
        }
    }
    interface Shape { double area(); default String text() { return "area " + area(); } static Shape unit() { return () -> 1; } }
    record Square(double side) implements Shape { public double area() { return side * side; } }

    static int twice(int x) { return 2 * x; }
    static long sum(int a, long b, double c, float d, byte e, char f, short g, boolean h) {
        return a + b + (long) c + (long) d + e + f + g + (h ? 1 : 0);
    }
    static String join(String sep, Object... parts) {
        StringBuilder b = new StringBuilder();
        for (Object p : parts) b.append(b.length() == 0 ? "" : sep).append(p);
        return b.toString();
    }
    static void fails(String why) { throw new IllegalStateException(why); }
    static String handler(IllegalStateException e, String why) { return "caught " + e.getMessage() + " of " + why; }
    static boolean small(int x) { return x < 10; }
    static String little(int x) { return "little " + x; }
    static String large(int x) { return "large " + x; }

    static void direct() throws Throwable {
        System.out.println((int) L.findStatic(Handles.class, "twice", methodType(int.class, int.class)).invokeExact(21));
        MethodHandle sum = L.findStatic(Handles.class, "sum", methodType(long.class, int.class, long.class, double.class,
                float.class, byte.class, char.class, short.class, boolean.class));
        System.out.println((long) sum.invokeExact(1, 2L, 3.5, 4.5f, (byte) 5, 'a', (short) 7, true));
        System.out.println(sum.type() + " " + sum.type().parameterCount());
        MethodHandle who = L.findVirtual(Base.class, "who", methodType(String.class));
        System.out.println((String) who.invokeExact(new Base()));
        System.out.println((String) who.invokeExact((Base) new Sub(7)));
        System.out.println(new Sub(8).above());
        System.out.println((int) L.findVirtual(Base.class, "hidden", methodType(int.class, int.class)).invokeExact(new Base(), 4));
        MethodHandle make = L.findConstructor(Sub.class, methodType(void.class, long.class));
        Sub s = (Sub) make.invokeExact(99L);
        System.out.println((long) L.findGetter(Sub.class, "number", long.class).invokeExact(s));
        L.findSetter(Sub.class, "name", String.class).invoke(s, "renamed");
        System.out.println(s.who());
        L.findStaticSetter(Sub.class, "ratio", double.class).invokeExact(2.25);
        System.out.println((double) L.findStaticGetter(Sub.class, "ratio", double.class).invokeExact());
        MethodHandle area = L.findVirtual(Shape.class, "area", methodType(double.class));
        System.out.println((double) area.invokeExact((Shape) new Square(3)));
        System.out.println((String) L.findVirtual(Shape.class, "text", methodType(String.class)).invoke(new Square(2)));
        System.out.println(((Shape) L.findStatic(Shape.class, "unit", methodType(Shape.class)).invokeExact()).area());
        System.out.println((int) L.findVirtual(String.class, "length", methodType(int.class)).invokeExact("four"));
    }

    static void combined() throws Throwable {
        MethodHandle twice = L.findStatic(Handles.class, "twice", methodType(int.class, int.class));
        MethodHandle join = L.findStatic(Handles.class, "join", methodType(String.class, String.class, Object[].class));
        System.out.println((String) join.invoke("-", 1, "b", 2.5));
        System.out.println(join.isVarargsCollector() + " " + join.asFixedArity().isVarargsCollector());
        MethodHandle dots = join.bindTo(".").asVarargsCollector(Object[].class);
        System.out.println((String) dots.invoke("x", 'y', 3L));
        System.out.println(dots.invokeWithArguments(1, 2, 3, 4, 5));
        System.out.println(twice.invokeWithArguments(List.of(8)));
        System.out.println((Object) twice.asType(methodType(Object.class, Object.class)).invokeExact((Object) 5));
        System.out.println((long) twice.invoke((short) 3));
        System.out.println((String) MethodHandles.insertArguments(join, 1, (Object) new Object[] {"p", "q"}).invoke("+"));
        MethodHandle caught = MethodHandles.catchException(
                L.findStatic(Handles.class, "fails", methodType(void.class, String.class))
                        .asType(methodType(void.class, String.class)),
                IllegalStateException.class,
                L.findStatic(Handles.class, "handler", methodType(String.class, IllegalStateException.class, String.class))
                        .asType(methodType(void.class, IllegalStateException.class, String.class)));
        caught.invokeExact("reasons");
        MethodHandle pick = MethodHandles.guardWithTest(
                L.findStatic(Handles.class, "small", methodType(boolean.class, int.class)),
                L.findStatic(Handles.class, "little", methodType(String.class, int.class)),
                L.findStatic(Handles.class, "large", methodType(String.class, int.class)));
        System.out.println((String) pick.invokeExact(3) + ", " + (String) pick.invokeExact(30));
        MethodHandle after = MethodHandles.filterReturnValue(twice, twice);
        System.out.println((int) after.invokeExact(3) + " " + (int) MethodHandles.filterArguments(after, 0, after).invokeExact(1));
        System.out.println((String) MethodHandles.foldArguments(
                MethodHandles.dropArguments(pick, 1, int.class), twice).invokeExact(4));
        MethodHandle concat = L.findVirtual(String.class, "concat", methodType(String.class, String.class));
        System.out.println((String) MethodHandles.permuteArguments(concat, concat.type(), 1, 0).invokeExact("world", "hello "));
        System.out.println((int) MethodHandles.constant(int.class, 12).invokeExact());
        System.out.println((String) MethodHandles.identity(String.class).invokeExact("same"));
        int[] a = {5, 6, 7};
        MethodHandles.arrayElementSetter(int[].class).invokeExact(a, 1, 60);
        System.out.println((int) MethodHandles.arrayElementGetter(int[].class).invokeExact(a, 1));
        MethodHandle spread = L.findStatic(Handles.class, "sum", methodType(long.class, int.class, long.class, double.class,
                float.class, byte.class, char.class, short.class, boolean.class)).asSpreader(Object[].class, 8);
        System.out.println((long) spread.invokeExact(new Object[] {1, 2L, 3.0, 4f, (byte) 5, 'b', (short) 6, false}));
        System.out.println(Arrays.toString((Object[]) MethodHandles.identity(Object[].class)
                .asCollector(Object[].class, 3).invoke("a", 1, null)));
        // Counts to ten.
        MethodHandle step = L.findStatic(Handles.class, "step", methodType(int.class, int.class, int.class));
        System.out.println((int) MethodHandles.countedLoop(MethodHandles.constant(int.class, 10),
                MethodHandles.constant(int.class, 100), step).invokeExact());
        System.out.println((int) MethodHandles.tryFinally(twice,
                L.findStatic(Handles.class, "last", methodType(int.class, Throwable.class, int.class, int.class))).invokeExact(6));
    }
    static int step(int v, int i) { return v + i; }
    static int last(Throwable t, int result, int x) { return t == null ? result + x : -1; }

    static void wrong() throws Throwable {
        MethodHandle twice = L.findStatic(Handles.class, "twice", methodType(int.class, int.class));
        try { Object o = twice.invokeExact(1); } catch (WrongMethodTypeException e) { System.out.println(e.getMessage()); }
        try { twice.invoke("text"); } catch (WrongMethodTypeException e) { System.out.println(e.getMessage()); }
        try { twice.asType(methodType(int.class, Object.class)).invoke("text"); } catch (ClassCastException e) { System.out.println("no Integer"); }
        try { twice.asType(methodType(int.class, Object.class)).invoke((Object) null); } catch (NullPointerException e) { System.out.println("null"); }
        try { L.findStatic(Handles.class, "none", methodType(void.class)); } catch (NoSuchMethodException e) { System.out.println(e + " | " + e.getCause()); }
        try { L.findVirtual(Handles.class, "twice", methodType(int.class, int.class)); } catch (IllegalAccessException e) { System.out.println(e + " | " + e.getCause()); }
        try { L.findGetter(Sub.class, "nothing", int.class); } catch (NoSuchFieldException e) { System.out.println(e + " | " + e.getCause()); }
        try { L.findSetter(Sub.class, "number", long.class); } catch (IllegalAccessException e) { System.out.println(e.getMessage().replaceAll("@\\w+", "@")); }
        try { MethodHandles.publicLookup().findStatic(Handles.class, "twice", methodType(int.class, int.class)); }
        catch (IllegalAccessException e) { System.out.println(e.getMessage().replaceAll("@\\w+", "@")); }
        try { ((MethodHandle) null).invoke(); } catch (NullPointerException e) { System.out.println("no handle"); }
        try { String s = (String) L.findVirtual(Base.class, "who", methodType(String.class)).invokeExact((Base) null); }
        catch (NullPointerException e) { System.out.println("no object"); }
        try { L.findStatic(Handles.class, "fails", methodType(void.class, String.class)).invokeExact("deep"); }
        catch (IllegalStateException e) { System.out.println(e.getMessage() + " " + e.getStackTrace()[0].getMethodName() + " " + e.getStackTrace()[1].getMethodName()); }
    }

    static void unreflected() throws Throwable {
        System.out.println((int) L.unreflect(Handles.class.getDeclaredMethod("twice", int.class)).invokeExact(4));
        System.out.println((String) L.unreflect(Base.class.getDeclaredMethod("who")).invokeExact((Base) new Sub(1)));
        System.out.println(((Sub) L.unreflectConstructor(Sub.class.getDeclaredConstructor(long.class)).invokeExact(5L)).number);
        System.out.println((double) L.unreflectGetter(Sub.class.getDeclaredField("ratio")).invokeExact());
        L.unreflectSetter(Base.class.getDeclaredField("name")).invokeExact(new Base(), "x");
        MethodHandleInfo i = L.revealDirect(L.findVirtual(Base.class, "who", methodType(String.class)));
        System.out.println(i + " " + MethodHandleInfo.referenceKindToString(i.getReferenceKind()));
        System.out.println(L.findStatic(Handles.class, "twice", methodType(int.class, int.class)));
        System.out.println(methodType(void.class, int[].class, String.class).toMethodDescriptorString());
        System.out.println(MethodType.fromMethodDescriptorString("(IJLjava/lang/String;)[D", null).wrap().generic());
    }

    static void sites() throws Throwable {
        MutableCallSite s = new MutableCallSite(methodType(String.class, int.class));
        MethodHandle call = s.dynamicInvoker();
        s.setTarget(L.findStatic(Handles.class, "little", methodType(String.class, int.class)));
        System.out.println((String) call.invokeExact(1));
        s.setTarget(L.findStatic(Handles.class, "large", methodType(String.class, int.class)));
        System.out.println((String) call.invokeExact(1));
        VolatileCallSite v = new VolatileCallSite(MethodHandles.constant(int.class, 1));
        MethodHandle get = v.dynamicInvoker();
        v.setTarget(MethodHandles.constant(int.class, 2));
        System.out.println((int) get.invokeExact());
    }

    public static void main(String[] args) throws Throwable {
        direct();
        combined();
        wrong();
        unreflected();
        sites();
    }
}
