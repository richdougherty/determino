import java.lang.reflect.*;
import java.util.*;
import java.util.function.*;

/** Interfaces made at run time by java.lang.reflect.Proxy. */
public class Proxies {
    public interface Greeter {
        String greet(String name, int times);
        long add(long a, int b, double c);
        boolean yes();
        void nothing() throws java.io.IOException;
        default String twice(String n) { return greet(n, 2); }
    }
    interface Own { char letter(byte b, short s, float f); }

    public static void main(String[] args) throws Exception {
        InvocationHandler h = (proxy, m, a) -> {
            System.out.println("call " + m.getName() + " " + Arrays.toString(a) + " of " + m.getDeclaringClass().getSimpleName());
            return switch (m.getName()) {
                case "greet" -> "hi " + ((String) a[0]).repeat((int) a[1]);
                case "add" -> (long) a[0] + (int) a[1] + (long) (double) a[2];
                case "yes" -> true;
                case "letter" -> 'q';
                case "hashCode" -> 42;
                case "equals" -> proxy == a[0];
                case "toString" -> "a proxy";
                case "twice" -> InvocationHandler.invokeDefault(proxy, m, a);
                default -> null;
            };
        };
        Greeter g = (Greeter) Proxy.newProxyInstance(Proxies.class.getClassLoader(), new Class<?>[] {Greeter.class}, h);
        System.out.println(g.greet("bob", 3));
        System.out.println(g.add(1L << 40, 2, 3.5));
        System.out.println(g.yes());
        g.nothing();
        System.out.println(g + " " + g.hashCode() + " " + g.equals(g) + " " + g.equals("no"));
        System.out.println(g.twice("x"));
        Class<?> c = g.getClass();
        System.out.println(c.getName() + " " + Proxy.isProxyClass(c) + " " + (Proxy.getInvocationHandler(g) == h));
        System.out.println(Modifier.toString(c.getModifiers()) + " " + c.getSuperclass() + " " + Arrays.toString(c.getInterfaces()));
        Own o = (Own) Proxy.newProxyInstance(Proxies.class.getClassLoader(), new Class<?>[] {Own.class, Comparable.class}, h);
        System.out.println(o.letter((byte) 1, (short) 2, 3f) + " " + o.getClass().getName() + " " + (o instanceof Comparable));
        Object again = Proxy.newProxyInstance(Proxies.class.getClassLoader(), new Class<?>[] {Greeter.class}, (p, m, a) -> null);
        System.out.println(again.getClass() == c);
        Greeter bad = (Greeter) again;
        try { bad.yes(); } catch (NullPointerException e) { System.out.println("null for a boolean"); }
        System.out.println(bad.greet("", 0));
        InvocationHandler wrong = (p, m, a) -> switch (m.getName()) {
            case "greet" -> 5;
            case "nothing" -> throw new java.io.IOException("declared");
            default -> throw new Exception("checked");
        };
        Greeter w = (Greeter) Proxy.newProxyInstance(Proxies.class.getClassLoader(), new Class<?>[] {Greeter.class}, wrong);
        try { w.greet("", 0); } catch (ClassCastException e) { System.out.println("not a String"); }
        try { w.nothing(); } catch (java.io.IOException e) { System.out.println(e.getMessage()); }
        try { w.yes(); } catch (UndeclaredThrowableException e) { System.out.println(e.getCause()); }
        try { Proxy.newProxyInstance(Proxies.class.getClassLoader(), new Class<?>[] {String.class}, h); }
        catch (IllegalArgumentException e) { System.out.println(e.getMessage()); }
        @SuppressWarnings("unchecked")
        Supplier<String> s = (Supplier<String>) Proxy.newProxyInstance(null, new Class<?>[] {Supplier.class}, (p, m, a) -> "supplied");
        System.out.println(s.get() + " " + (s.getClass().getClassLoader() == null));
    }
}
