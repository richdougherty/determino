package examples.adversarial;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
public class MessagePassingReleaseAcquire {
    static int x, f;
    static final VarHandle F = vh("f");
    static VarHandle vh(String n) { try { return MethodHandles.lookup().findStaticVarHandle(MessagePassingReleaseAcquire.class, n, int.class); } catch (Exception e) { throw new ExceptionInInitializerError(e); } }
    static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { int r = (int) F.getAcquire(); int v = x; r1 = r; r2 = v; });
        t.start(); x = 1; F.setRelease(1); t.join();
        System.out.println(r1 + " " + r2);
    }
}
