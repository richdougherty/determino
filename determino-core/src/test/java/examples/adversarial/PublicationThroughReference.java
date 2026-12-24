package examples.adversarial;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
public class PublicationThroughReference {
    static class Msg { int v; Msg(int v) { this.v = v; } }
    static Msg m;
    static final VarHandle M;
    static { try { M = MethodHandles.lookup().findStaticVarHandle(PublicationThroughReference.class, "m", Msg.class); } catch (Exception e) { throw new ExceptionInInitializerError(e); } }
    static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { Msg p = (Msg) M.getAcquire(); int seen = p == null ? -1 : p.v; r1 = p == null ? 0 : 1; r2 = seen; });
        t.start(); M.setRelease(new Msg(42)); t.join();
        System.out.println(r1 + " " + r2);
    }
}
