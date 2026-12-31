import org.openjdk.nashorn.api.scripting.*; import javax.script.*;
public class NashornJs {
    public static void main(String[] a) throws Exception {
        ScriptEngine e = new NashornScriptEngineFactory().getScriptEngine("--language=es6"); System.out.println(e.eval("var f = n => n < 2 ? n : f(n - 1) + f(n - 2); f(15)")); e.put("list", new java.util.ArrayList<>(java.util.List.of(3, 1, 2)));
        System.out.println(e.eval("Java.from(list).map(x => x * 2).join('-') + ' ' + list.size() + ` ${JSON.stringify({a: [1, null, 'x']})}`")); try { e.eval("null.x"); } catch (ScriptException x) { System.out.println(x.getMessage()); }
        System.out.println(((Invocable) e).invokeFunction("f", 10)); System.out.println(e.eval("var R = Java.type('java.lang.Runnable'); var s = 0; var t = new java.lang.Thread(new R({run: function() { s = 7 }})); t.start(); t.join(); s"));
    }
}
