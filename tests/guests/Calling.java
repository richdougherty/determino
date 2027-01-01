import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.VolatileCallSite;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.IntSupplier;

/** Two threads each, for the compiler: what is behind a MethodHandle. Every one has run once before,
 * so that all is linked. */
public class Calling {
    abstract static class Call extends Moves.Move {
        static final MethodHandles.Lookup IN = MethodHandles.lookup();

        static MethodHandle getter(String name) {
            try {
                return IN.findGetter(Shapes.Shape.class, name, int.class);
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }

        static MethodHandle method(String name) {
            try {
                return IN.findStatic(Call.class, name, MethodType.methodType(int.class, Shapes.Shape.class));
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }

        static int loadsX(Shapes.Shape s) { return s.x; }
        static int loadsY(Shapes.Shape s) { return s.y; }
        int a() { x = 1; y = 1; return 0; }
    }

    /** The field's own loads. */
    static final class ByGetter extends Call {
        static final MethodHandle X = getter("x"), Y = getter("y");
        int b() {
            try { int i = (int) Y.invokeExact((Shapes.Shape) this), j = (int) X.invokeExact((Shapes.Shape) this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByGetter().run(new ByGetter()); }
    }

    /** They are in a record, which is the constant. */
    static final class ByRecord extends Call {
        record Both(MethodHandle x, MethodHandle y) { }
        static final Both BOTH = new Both(getter("x"), getter("y"));
        int b() {
            try { int i = (int) BOTH.y.invokeExact((Shapes.Shape) this), j = (int) BOTH.x.invokeExact((Shapes.Shape) this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByRecord().run(new ByRecord()); }
    }

    static final class ByMethod extends Call {
        static final MethodHandle X = method("loadsX"), Y = method("loadsY");
        int b() {
            try { int i = (int) Y.invokeExact((Shapes.Shape) this), j = (int) X.invokeExact((Shapes.Shape) this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByMethod().run(new ByMethod()); }
    }

    /** One of two, by a test that is a handle, too. */
    static final class ByTest extends Call {
        static boolean is(Shapes.Shape s) { return s instanceof Call; }
        static MethodHandle either(String one, String other) {
            try {
                MethodHandle is = IN.findStatic(ByTest.class, "is", MethodType.methodType(boolean.class, Shapes.Shape.class));
                MethodHandle all = MethodHandles.guardWithTest(is, getter(one), getter(other));
                // The JDK counts the first calls of either.
                for (int i = 0; i < 40; i++) {
                    int n = (int) all.invokeExact((Shapes.Shape) new ByGetter()) + (int) all.invokeExact((Shapes.Shape) new Moves.TwoAndTwo());
                }
                return all;
            } catch (Throwable e) {
                throw new Error(e);
            }
        }
        static final MethodHandle X = either("x", "y"), Y = either("y", "x");
        int b() {
            try { int i = (int) Y.invokeExact((Shapes.Shape) this), j = (int) X.invokeExact((Shapes.Shape) this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByTest().run(new ByTest()); }
    }

    /** Of a field that isn't final nobody knows which handle is in it. */
    static final class ByAnyHandle extends Call {
        static MethodHandle x = getter("x"), y = getter("y");
        int b() {
            try { int i = (int) y.invokeExact((Shapes.Shape) this), j = (int) x.invokeExact((Shapes.Shape) this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByAnyHandle().run(new ByAnyHandle()); }
    }

    /** An instance's method, one argument of which is in the handle. */
    static final class ByBoundHandle extends Call {
        static final MethodHandle X = bound(1), Y = bound(0);
        int which(int n) { return n == 0 ? y : x; }
        static MethodHandle bound(int n) {
            try {
                return MethodHandles.insertArguments(IN.findVirtual(ByBoundHandle.class, "which", MethodType.methodType(int.class, int.class)), 1, n);
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
        int b() {
            try { int i = (int) Y.invokeExact(this), j = (int) X.invokeExact(this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByBoundHandle().run(new ByBoundHandle()); }
    }

    /** A volatile field's. */
    static final class ByVolatileGetter extends Call {
        static final MethodHandle V = getter("v"), X = getter("x");
        int a() { x = 1; v = 1; return 0; }
        int b() {
            try { int i = (int) V.invokeExact((Shapes.Shape) this), j = (int) X.invokeExact((Shapes.Shape) this); return 10 * i + j; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new ByVolatileGetter().run(new ByVolatileGetter()); }
    }

    /** Each turn asks by a handle. */
    static final class Waits extends Call {
        static final MethodHandle X = getter("x");
        int a() { x = 1; return 0; }
        int b() {
            try { while ((int) X.invokeExact((Shapes.Shape) this) == 0) { } return 1; } catch (Throwable t) { throw new Error(t); }
        }
        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new Waits().run(new Waits()); }
    }

    /** What is behind a handle throws, and is asked for the stack. */
    static final class Throws extends Call {
        static final MethodHandle M = method("fails"), OF = method("asks");
        static String asked;
        static int fails(Shapes.Shape s) { if (s.x == 0) { throw new IllegalStateException("x is 0"); } return s.x; }
        static int asks(Shapes.Shape s) {
            StringBuilder all = new StringBuilder();
            for (StackTraceElement e : new Throwable().getStackTrace()) { all.append(e.getMethodName()).append(':').append(e.getLineNumber()).append(' '); }
            asked = all.toString();
            return 5;
        }
        static MethodHandle method(String name) {
            try {
                return IN.findStatic(Throws.class, name, MethodType.methodType(int.class, Shapes.Shape.class));
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
        int a() { return 0; }
        int b() {
            try {
                int n = (int) OF.invokeExact((Shapes.Shape) this);
                return n + (int) M.invokeExact((Shapes.Shape) this);
            } catch (IllegalStateException e) { return e.getStackTrace().length; } catch (Throwable t) { throw new Error(t); }
        }
        String end() { return s + " " + asked; }
        public static void main(String[] args) throws Exception { new Throws().run(new Throws()); }
    }

    /** The same by reflection. */
    static final class ByField extends Call {
        static final Field X = field("x"), Y = field("y");
        static Field field(String name) {
            try {
                Field f = Shapes.Shape.class.getDeclaredField(name); f.setAccessible(true); return f;
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
        int b() {
            try { int i = Y.getInt(this), j = X.getInt(this); return 10 * i + j; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new ByField().run(new ByField()); }
    }

    static final class ByReflectedMethod extends Call {
        static final Method X = loads("loadsX"), Y = loads("loadsY");
        static Method loads(String name) {
            try {
                Method m = Call.class.getDeclaredMethod(name, Shapes.Shape.class); m.setAccessible(true); return m;
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
        int b() {
            try { int i = (Integer) Y.invoke(null, this), j = (Integer) X.invoke(null, this); return 10 * i + j; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new ByReflectedMethod().run(new ByReflectedMethod()); }
    }
    /** Which looks at who calls. */
    static final class ByClosedField extends Call {
        static final Field X = field("x"), Y = field("y");
        static Field field(String name) {
            try {
                return Shapes.Shape.class.getDeclaredField(name);
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
        int b() {
            try { int i = Y.getInt(this), j = X.getInt(this); return 10 * i + j; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new ByClosedField().run(new ByClosedField()); }
    }

    static final class WaitsByField extends Call {
        int a() { x = 1; return 0; }
        int b() {
            try { while (ByField.X.getInt(this) == 0) { } return 1; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new WaitsByField().run(new WaitsByField()); }
    }

    static final class WaitsByReflectedMethod extends Call {
        int a() { x = 1; return 0; }
        int b() {
            try { while ((Integer) ByReflectedMethod.X.invoke(null, this) == 0) { } return 1; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new WaitsByReflectedMethod().run(new WaitsByReflectedMethod()); }
    }

    static final class WaitsByClosedField extends Call {
        int a() { x = 1; return 0; }
        int b() {
            try { while (ByClosedField.X.getInt(this) == 0) { } return 1; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new WaitsByClosedField().run(new WaitsByClosedField()); }
    }

    /** Sites whose target can change. */
    static final MutableCallSite S = new MutableCallSite(Call.getter("x"));
    static final VolatileCallSite V = new VolatileCallSite(Call.getter("x"));
    static final MethodHandle BY_S = S.dynamicInvoker(), BY_V = V.dynamicInvoker();
    static final MethodHandle ONE = MethodHandles.dropArguments(MethodHandles.constant(int.class, 1), 0, Shapes.Shape.class);

    static final class WaitsForTarget extends Call {
        int a() { if (x == 0) { S.setTarget(ONE); } return 0; }
        int b() {
            try { while ((int) BY_S.invokeExact((Shapes.Shape) this) == 0) { } return 1; } catch (Throwable t) { throw new Error(t); }
        }
        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new WaitsForTarget().run(new WaitsForTarget()); }
    }

    static final class WaitsForVolatileTarget extends Call {
        int a() { if (x == 0) { V.setTarget(ONE); } return 0; }
        int b() {
            try { while ((int) V.getTarget().invokeExact((Shapes.Shape) this) == 0) { } return 1; } catch (Throwable t) { throw new Error(t); }
        }
        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new WaitsForVolatileTarget().run(new WaitsForVolatileTarget()); }
    }

    static final class WaitsBySite extends Call {
        int a() { x = 1; return 0; }
        int b() {
            try { while ((int) BY_S.invokeExact((Shapes.Shape) this) == 0) { } return 1; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new WaitsBySite().run(new WaitsBySite()); }
    }

    static final class WaitsByVolatileSite extends Call {
        int a() { x = 1; return 0; }
        int b() {
            try { while ((int) BY_V.invokeExact((Shapes.Shape) this) == 0) { } return 1; } catch (Throwable t) { throw new Error(t); }
        }
        public static void main(String[] args) throws Exception { new WaitsByVolatileSite().run(new WaitsByVolatileSite()); }
    }

    /** The site of an `invokedynamic`. build.sh puts it in the place of the JDK's class for lambdas, whose name is as long. */
    public static final class SitesByReplacedMetafactory {
        static volatile MutableCallSite last;

        public static CallSite metafactory(MethodHandles.Lookup in, String name, MethodType type, MethodType a, MethodHandle b, MethodType c)
                throws ReflectiveOperationException {
            return last = new MutableCallSite(in.findStatic(ByDynamicSite.class, "asks", type));
        }
    }

    abstract static class ByDynamicSite extends Call {
        static final MethodType TYPE = MethodType.methodType(IntSupplier.class, Shapes.Shape.class);
        static final IntSupplier SEEN = new IntSupplier() {
            public int getAsInt() { return 1; }
        };
        static IntSupplier asks(Shapes.Shape s) { return s.x == 0 ? null : SEEN; }
        static IntSupplier always(Shapes.Shape s) { return SEEN; }

        void run(Shapes.Shape first) throws Exception {
            first.x = 1;
            super.run(first);
        }
    }

    /** No lambda is made in `b`: what is there is what the site's target gives. */
    static final class WaitsByDynamicSite extends ByDynamicSite {
        int a() { x = 1; return 0; }
        int b() {
            Shapes.Shape of = this;
            while (true) { IntSupplier s = () -> of.x; if (s != null) { return 1; } }
        }
        public static void main(String[] args) throws Exception { new WaitsByDynamicSite().run(new WaitsByDynamicSite()); }
    }

    static final class WaitsForDynamicTarget extends ByDynamicSite {
        int a() {
            try {
                if (x == 0) { SitesByReplacedMetafactory.last.setTarget(IN.findStatic(ByDynamicSite.class, "always", TYPE)); }
                return 0;
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
        int b() {
            Shapes.Shape of = this;
            while (true) { IntSupplier s = () -> of.x; if (s != null) { return 1; } }
        }
        public static void main(String[] args) throws Exception { new WaitsForDynamicTarget().run(new WaitsForDynamicTarget()); }
    }

    static final class Made {
        final int got;
        Made(Shapes.Shape s) { got = s.x; }

        static Constructor<Made> constructor(boolean isAccessible) {
            try {
                Constructor<Made> c = Made.class.getDeclaredConstructor(Shapes.Shape.class);
                if (isAccessible) { c.setAccessible(true); }
                return c;
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }
    }

    static final class WaitsByConstructor extends Call {
        static final Constructor<Made> X = Made.constructor(true);
        int a() { x = 1; return 0; }
        int b() {
            try { while (X.newInstance(this).got == 0) { } return 1; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new WaitsByConstructor().run(new WaitsByConstructor()); }
    }

    static final class WaitsByClosedConstructor extends Call {
        static final Constructor<Made> X = Made.constructor(false);
        int a() { x = 1; return 0; }
        int b() {
            try { while (X.newInstance(this).got == 0) { } return 1; } catch (Exception e) { throw new Error(e); }
        }
        public static void main(String[] args) throws Exception { new WaitsByClosedConstructor().run(new WaitsByClosedConstructor()); }
    }
}
