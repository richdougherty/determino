import org.codehaus.janino.*;
import java.util.function.IntUnaryOperator;

/** Java's source text made into classes in memory. */
public class Janinos {
    public static void main(String[] a) throws Exception {
        ExpressionEvaluator e = new ExpressionEvaluator();
        e.setParameters(new String[] {"x", "y"}, new Class[] {int.class, int.class});
        e.setExpressionType(int.class);
        e.cook("x > y ? x * 2 : Math.max(y, 10)");
        System.out.println(e.evaluate(new Object[] {5, 3}) + " " + e.evaluate(new Object[] {1, 3}));
        SimpleCompiler c = new SimpleCompiler();
        c.cook("public class Twice implements java.util.function.IntUnaryOperator { public int applyAsInt(int i) { int s = 0; for (int k = 0; k < 2; k++) s += i; return s; } }");
        System.out.println(((IntUnaryOperator) c.getClassLoader().loadClass("Twice").getDeclaredConstructor().newInstance()).applyAsInt(21));
        try { new ExpressionEvaluator().cook("1 +"); } catch (org.codehaus.commons.compiler.CompileException x) { System.out.println(x.getMessage()); }
    }
}
