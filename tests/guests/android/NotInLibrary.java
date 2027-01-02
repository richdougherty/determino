/** What is thrown for a class that is not there: of the program, and of the library itself. */
public class NotInLibrary {
    static void trace(Throwable t) { for (; t != null; t = t.getCause()) { System.out.println("  " + t + " " + t.getStackTrace().length); for (StackTraceElement e : t.getStackTrace()) System.out.println("    " + e); } }
    public static void main(String[] a) throws Exception {
        try { Class.forName("no.Such", false, null); } catch (Throwable t) { trace(t); }
        try { Class.forName("no.Such"); } catch (Throwable t) { trace(t); }
        for (int i = 0; i < 2; i++) try { Missing.m(); } catch (Throwable t) { trace(t); }
        try { Object o = new Missing[1]; } catch (Throwable t) { trace(t); }
        Throwable[] last = new Throwable[2];
        Class<?> k = Class.forName("com.android.org.conscrypt.metrics.ConscryptStatsLog");
        for (int i = 0; i < 2; i++) for (java.lang.reflect.Method m : k.getDeclaredMethods()) if (m.getName().equals("write") && m.getParameterCount() == 7 && m.getParameterTypes()[1] == boolean.class) try { m.setAccessible(true); m.invoke(null, 1, true, 1, 1, 1, 1, new int[0]); } catch (Throwable t) { trace(t); last[i] = t.getCause(); }
        System.out.println(last[0] == last[1]); last[0].addSuppressed(new Error()); System.out.println(last[0].getSuppressed().length);
    }
}
class Missing { static void m() {} }
