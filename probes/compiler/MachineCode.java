// flags: -XX:+UnlockDiagnosticVMOptions -XX:-BackgroundCompilation -XX:CompileCommand=print,MachineCode::accesses; seconds: 60
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * The machine code of a few field accesses, a volatile one, an acquire, a release and an update among them, as bytes where
 * the JVM has no disassembler.
 */
public class MachineCode {
    int plain;
    volatile int strong;
    int byHandle;
    static final VarHandle HANDLE;

    static {
        try {
            HANDLE = MethodHandles.lookup().findVarHandle(MachineCode.class, "byHandle", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static int accesses(MachineCode a, MachineCode b, int value) {
        a.plain = value;
        b.strong = value;
        int sum = a.strong + b.plain;
        HANDLE.setRelease(a, value);
        sum += (int) HANDLE.getAcquire(b);
        return sum + (int) HANDLE.getAndAdd(a, value);
    }

    public static void main(String[] args) {
        MachineCode a = new MachineCode(), b = new MachineCode();
        int sum = 0;
        for (int i = 0; i < 200_000; i++) {
            sum += accesses(a, b, i);
        }
        System.out.println("sum " + sum);
    }
}
