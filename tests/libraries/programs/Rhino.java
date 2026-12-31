import org.mozilla.javascript.*;

/** JavaScript, compiled to class files and interpreted. */
public class Rhino {
    public static void main(String[] a) {
        for (int level : new int[] {-1, 9}) {
            Context c = Context.enter();
            try {
                c.setOptimizationLevel(level);
                c.setLanguageVersion(Context.VERSION_ES6);
                Scriptable s = c.initStandardObjects();
                s.put("sb", s, Context.javaToJS(new StringBuilder("j"), s));
                System.out.println(Context.toString(c.evaluateString(s, "function f(n) { return n < 2 ? n : f(n - 1) + f(n - 2) }; let o = {a: [1, 2, 3].map(x => x * x)}; sb.append(f(10)); JSON.stringify(o) + sb + /b+/.exec('abbc') + [3, 1, 2].sort()", "t", 1, null)));
                try { c.evaluateString(s, "null.x", "u", 1, null); } catch (RhinoException e) { System.out.println(e.getMessage()); }
            } finally { Context.exit(); }
        }
    }
}
