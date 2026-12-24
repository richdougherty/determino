package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.management.ManagementFactory;
import org.junit.jupiter.api.Test;

/** {@link ArrayCall} does what {@link MethodHandle#invokeWithArguments} does, without adapting the handle each time. */
class ArrayCallTest {
    volatile long value;

    private static MethodHandle handle(VarHandle.AccessMode mode) throws ReflectiveOperationException {
        return MethodHandles.lookup().findVarHandle(ArrayCallTest.class, "value", long.class).toMethodHandle(mode);
    }

    @Test
    void itReturnsAndThrowsAsTheHandleDoes() throws Throwable {
        ArrayCall add = new ArrayCall(handle(VarHandle.AccessMode.GET_AND_ADD));
        ArrayCall set = new ArrayCall(handle(VarHandle.AccessMode.SET));
        value = 5;
        assertEquals(5L, add.call(new Object[] {this, 2L}));
        assertEquals(7L, add.call(new Object[] {this, 1})); // An int widens.
        assertEquals(null, set.call(new Object[] {this, 1L}));
        assertEquals(1, value);
        for (Object[] wrong : new Object[][] {{this}, {this, 1L, 1L}, {this, "1"}, {"this", 1L}, {null, 1L}, {this, null}}) {
            Throwable t = assertThrows(Throwable.class, () -> add.handle.invokeWithArguments(wrong));
            assertEquals(t.getClass(), assertThrows(Throwable.class, () -> add.call(wrong)).getClass());
        }
    }

    /** Was: 288 bytes a call, of which a step on an atomic makes up to three; more for a VarHandle, bound anew each time. */
    @Test
    void aCallMakesNoHandles() throws Throwable {
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        ArrayCall add = new ArrayCall(handle(VarHandle.AccessMode.GET_AND_ADD));
        Object[] args = {this, 1L};
        for (int i = 0; i < 1_000; i++) {
            add.call(args);
        }
        long before = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 10_000; i++) {
            add.call(args);
        }
        long each = (threads.getCurrentThreadAllocatedBytes() - before) / 10_000;
        assertTrue(each < 100, each + " bytes a call"); // The result's box.
    }
}
