import java.io.*; import java.util.*; import java.util.concurrent.TimeUnit;
/** What a process says that can't be started. */
public class Processes {
    static void go(String n, java.util.concurrent.Callable<Object> c) { try { System.out.println(n + ": " + c.call()); } catch (Throwable t) { System.out.println((n + ": " + t).replace(JAR, "JAR")); for (Throwable x = t.getCause(); x != null; x = x.getCause()) System.out.println("   by " + x); } }
    static String all(InputStream in) throws IOException { return new String(in.readAllBytes()); }
    static final String JAR = System.getProperty("java.class.path");
    public static void main(String[] a) throws Throwable {
        go("none", () -> Runtime.getRuntime().exec("no-such-program"));
        go("none by path", () -> new ProcessBuilder("/no/such").start());
        go("no directory", () -> new ProcessBuilder("/system/bin/sh").directory(new File("/nowhere")).start());
        go("a file that can't run", () -> new ProcessBuilder(JAR).start());
        go("empty", () -> new ProcessBuilder("").start());
        go("no command", () -> new ProcessBuilder().start());
        go("environment", () -> { Map<String, String> e = new ProcessBuilder("x").environment(); e.put("Z", "1"); return e.get("Z"); });
    }
}
