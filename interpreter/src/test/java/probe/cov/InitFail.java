package probe.cov;

/** A class whose initializer throws: the first use sees ExceptionInInitializerError, later uses NoClassDefFoundError (JLS 12.4.2). */
public class InitFail {
    static int zero;
    static class Bad { static int v = 1 / zero; }

    public static Object run() {
        StringBuilder b = new StringBuilder();
        try { b.append(Bad.v); } catch (ExceptionInInitializerError e) { b.append("EIIE:").append(e.getCause().getClass().getSimpleName()); }
        try { b.append(Bad.v); } catch (NoClassDefFoundError e) { b.append(" NCDFE"); }
        return b.toString();
    }
}
