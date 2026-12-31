import java.util.*;
import org.mvel2.*;

/** Expressions, read once and run many times: with the optimiser that makes classes. */
public class Mvel {
    public static class P { private final String name; public int age; public P(String n, int a) { name = n; age = a; } public String getName() { return name; } }
    public static void main(String[] a) {
        System.out.println(MVEL.eval("x * 2 + (y > 3 ? 1 : 0)", new HashMap<>(Map.of("x", 4, "y", 5))));
        var c = MVEL.compileExpression("p.name.toUpperCase() + p.age");
        for (int i = 0; i < 200; i++) MVEL.executeExpression(c, new HashMap<>(Map.of("p", new P("ann", i))));
        System.out.println(MVEL.executeExpression(c, new HashMap<>(Map.of("p", new P("bob", 7)))));
        System.out.println(MVEL.eval("s = 0; foreach (i : [1, 2, 3]) { s += i; } s", new HashMap<>()));
        System.out.println(MVEL.eval("($ in l if $ > 2)", new HashMap<>(Map.of("l", List.of(1, 2, 3, 4)))));
        try { MVEL.eval("nobody.name", new HashMap<>()); } catch (Exception e) { System.out.println(e.getClass().getSimpleName()); }
    }
}
