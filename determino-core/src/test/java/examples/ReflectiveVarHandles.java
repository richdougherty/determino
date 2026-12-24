package examples;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;

/** VarHandles made through a MethodHandle to Lookup.findVarHandle, as Netty 4.2's VarHandleFactory makes them. */
public class ReflectiveVarHandles {
    volatile int count;
    static volatile long total;

    public static String run() throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodType t = MethodType.methodType(VarHandle.class, Class.class, String.class, Class.class);
        MethodHandle find = lookup.findVirtual(MethodHandles.Lookup.class, "findVarHandle", t);
        MethodHandle findStatic = lookup.findVirtual(MethodHandles.Lookup.class, "findStaticVarHandle", t);
        VarHandle count = (VarHandle) find.invokeExact(lookup, ReflectiveVarHandles.class, "count", int.class);
        VarHandle total = (VarHandle) findStatic.invokeExact(lookup, ReflectiveVarHandles.class, "total", long.class);
        ReflectiveVarHandles r = new ReflectiveVarHandles();
        count.set(r, 1);
        boolean cas = count.compareAndSet(r, 1, 2);
        total.setRelease(5L);
        return "count=" + (int) count.getAcquire(r) + " cas=" + cas + " total=" + (long) total.get();
    }
}
