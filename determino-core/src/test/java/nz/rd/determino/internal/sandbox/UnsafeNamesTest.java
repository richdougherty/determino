package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.invoke.VarHandle.AccessMode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What an {@code Unsafe} access is, by its name: every access through an offset asks. */
class UnsafeNamesTest {
    /** Made again at each access, the names and a regular expression's match took 40% of a run of such accesses. */
    @Test
    @Tag("reproducer")
    void anAccessesNameIsWorkedOutOnce() {
        for (String name : new String[] {"getObjectVolatile", "compareAndSwapInt", "putOrderedLong", "getInt"}) {
            assertSame(UnsafeAccess.sunToInternal(name), UnsafeAccess.sunToInternal(name), name);
        }
        assertEquals("getReferenceVolatile", UnsafeAccess.sunToInternal("getObjectVolatile"));
        assertEquals("compareAndSetInt", UnsafeAccess.sunToInternal("compareAndSwapInt"));
        assertEquals("putLongRelease", UnsafeAccess.sunToInternal("putOrderedLong"));
        assertEquals(AccessMode.SET_RELEASE, UnsafeAccess.unsafeAccessMode("putLongRelease"));
        assertEquals(AccessMode.GET_OPAQUE, UnsafeAccess.unsafeAccessMode("getIntOpaque"));
        assertEquals(AccessMode.COMPARE_AND_EXCHANGE_ACQUIRE, UnsafeAccess.unsafeAccessMode("compareAndExchangeReferenceAcquire"));
        assertNull(UnsafeAccess.unsafeAccessMode("allocateMemory"));
        assertNull(UnsafeAccess.unsafeAccessMode("noSuchAccess"));
    }
}
