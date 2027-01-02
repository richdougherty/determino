import java.lang.reflect.*;
import java.util.*;

/** What the system tells debuggers and profilers of itself, in a process that isn't debugged. Numbers that hang on the library are left out. */
public class Debugs {
    static class Thing { }
    static class Sub extends Thing { }
    static class Err extends RuntimeException { }
    static Class<?> of(String n) throws Exception { return Class.forName(n); }

    static Object call(String c, String name, Class<?>[] types, Object... a) {
        String shown = name + Arrays.deepToString(a).replaceAll("Thread\\[[^]]*\\]", "T").replaceAll("@[0-9a-f]+", "@");
        try {
            Method m = of(c).getDeclaredMethod(name, types);
            m.setAccessible(true);
            Object r = m.invoke(null, a);
            String s = r instanceof Object[] o ? Arrays.deepToString(o) : r instanceof long[] l ? Arrays.toString(l)
                : r instanceof byte[] b ? "bytes " + b.length + " " + Arrays.toString(Arrays.copyOf(b, 24)) : "" + r;
            System.out.println(shown + " = " + s.replaceAll("@[0-9a-f]+", "@"));
            return r;
        } catch (InvocationTargetException e) {
            System.out.println(shown + " throws " + e.getCause());
        } catch (Throwable e) {
            System.out.println(shown + " fails " + e);
        }
        return null;
    }

    static final Class<?> I = int.class, B = boolean.class, T = String.class, J = long.class;
    static final String D = "dalvik.system.VMDebug";
    static Class<?>[] t(Class<?>... c) { return c; }

    public static void main(String[] args) throws Exception {
        call(D, "getVmFeatureList", t());
        call(D, "isDebuggerConnected", t());
        call(D, "isDebuggingEnabled", t());
        call(D, "lastDebuggerActivity", t());
        call(D, "suspendAllAndSendVmStart", t());
        call(D, "getMethodTracingMode", t());
        call(D, "printLoadedClasses", t(I), 0);
        for (int k : new int[] {1, 2, 4, 8, 16, 32, 1 << 16, 1 << 17, 1 << 21}) call(D, "getAllocCount", t(I), k);
        call(D, "startAllocCounting", t());
        call(D, "resetAllocCount", t(I), -1);
        Object[] kept = new Object[10];
        for (int i = 0; i < 10; i++) kept[i] = new Thing();
        call(D, "stopAllocCounting", t());
        for (int k : new int[] {4, 8, 16}) call(D, "getAllocCount", t(I), k);
        call(D, "resetAllocCount", t(I), -1);
        call(D, "getAllocCount", t(I), 1);
        kept[0] = new Sub();
        Class<?> c = Class.class, cs = Class[].class;
        call(D, "countInstancesOfClass", t(c, B), Thing.class, false);
        call(D, "countInstancesOfClass", t(c, B), Thing.class, true);
        call(D, "countInstancesOfClass", t(c, B), Sub.class, true);
        call(D, "countInstancesOfClass", t(c, B), Err.class, true);
        call(D, "countInstancesOfClass", t(c, B), Runnable.class, false);
        call(D, "countInstancesOfClass", t(c, B), null, false);
        call(D, "countInstancesOfClasses", t(cs, B), new Class<?>[] {Thing.class, null, Sub.class, Thing.class}, true);
        call(D, "countInstancesOfClasses", t(cs, B), new Class<?>[0], true);
        call(D, "countInstancesOfClasses", t(cs, B), null, true);
        call(D, "dumpHprofData", t(T, I), null, -1);
        call(D, "dumpReferenceTables", t());
        call(D, "startMethodTracingFd", t(T, I, I, I, B, I, B), "x", -1, 0, 0, false, 0, false);
        call(D, "startMethodTracingFd", t(T, I, I, I, B, I, B), "x", 999, 0, 0, false, 0, false);
        call(D, "startMethodTracingFilename", t(T, I, I, B, I), null, 0, 0, false, 0);
        call(D, "startMethodTracingFilename", t(T, I, I, B, I), "/nowhere/x", 0, 0, false, 0);
        call(D, "stopMethodTracing", t());
        call(D, "dumpLowOverheadTraceImpl", t(T), (Object) null);
        call(D, "dumpLowOverheadTraceFdImpl", t(I), -1);
        call(D, "stopLowOverheadTraceImpl", t());
        for (int i = -1; i < 12; i++) if (i != 2 && i != 8) call(D, "getRuntimeStatInternal", t(I), i);
        call(D, "nativeAttachAgent", t(T, ClassLoader.class), null, null);
        call(D, "nativeAttachAgent", t(T, ClassLoader.class), "libx.so", null);
        call(D, "allowHiddenApiReflectionFrom", t(c), (Object) null);
        call(D, "allowHiddenApiReflectionFrom", t(c), Debugs.class);
        for (int i : new int[] {-1, 0, 16, 512, 513}) call(D, "setAllocTrackerStackDepth", t(I), i);
        call(D, "setCurrentProcessName", t(T), "a.b");
        call(D, "addApplication", t(T), "a.b");
        call(D, "removeApplication", t(T), "a.b");
        call(D, "removeApplication", t(T), "nobody");
        call(D, "setUserId", t(I), 3);
        call(D, "setWaitingForDebugger", t(B), true);
        Class<?> ex = Executable.class;
        call(D, "getExecutableMethodFileOffsetsNative", t(ex), (Object) null);
        call(D, "getExecutableMethodFileOffsetsNative", t(ex), Debugs.class.getDeclaredMethod("of", T));
        call(D, "getExecutableMethodFileOffsetsNative", t(ex), String.class.getMethod("length"));
        call(D, "getExecutableMethodFileOffsetsNative", t(ex), Object.class.getMethod("hashCode"));

        String V = "org.apache.harmony.dalvik.ddmc.DdmVmInternal";
        for (int i : new int[] {0, -1, 99, 1}) call(V, "getStackTraceById", t(I), i);
    }
}
