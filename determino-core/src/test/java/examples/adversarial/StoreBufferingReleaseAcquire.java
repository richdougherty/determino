package examples.adversarial;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
public class StoreBufferingReleaseAcquire {
    static int x, y;
    static final VarHandle X = vh("x"), Y = vh("y");
    static VarHandle vh(String n) { try { return MethodHandles.lookup().findStaticVarHandle(StoreBufferingReleaseAcquire.class, n, int.class); } catch (Exception e) { throw new ExceptionInInitializerError(e); } }
    static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { Y.setRelease(1); r1 = (int) X.getAcquire(); });
        t.start(); X.setRelease(1); r2 = (int) Y.getAcquire(); t.join();
        System.out.println(r1 + " " + r2);
    }
}
