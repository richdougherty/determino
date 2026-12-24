package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;

/**
 * Hooks for {@code LockSupport}, when it has no surrogate (its surrogate parks through {@code Unsafe.park}:
 * {@link UnsafeRt}): the run's parking ({@link Parking}).
 */
public final class ParkingRt {
    private ParkingRt() {}

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.park", in = InsteadOf.Code.ALL)
    public static void lockSupport_park() {
        Ctx x = ctx();
        Machine.of(x).parking.park(x, false, 0);
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.park", in = InsteadOf.Code.ALL)
    public static void lockSupport_park(Object blocker) {
        Ctx x = ctx();
        Machine.of(x).parking.park(x, blocker, false, 0);
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.parkNanos", in = InsteadOf.Code.ALL)
    public static void lockSupport_parkNanos(long nanos) {
        if (nanos > 0) {
            Ctx x = ctx();
            Machine.of(x).parking.park(x, false, nanos);
        }
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.parkNanos", in = InsteadOf.Code.ALL)
    public static void lockSupport_parkNanos(Object blocker, long nanos) {
        if (nanos > 0) {
            Ctx x = ctx();
            Machine.of(x).parking.park(x, blocker, false, nanos);
        }
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.parkUntil", in = InsteadOf.Code.ALL)
    public static void lockSupport_parkUntil(long deadline) {
        Ctx x = ctx();
        Machine.of(x).parking.park(x, true, deadline);
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.parkUntil", in = InsteadOf.Code.ALL)
    public static void lockSupport_parkUntil(Object blocker, long deadline) {
        Ctx x = ctx();
        Machine.of(x).parking.park(x, blocker, true, deadline);
    }

    /** What a thread says of its next parks (a condition's wait). */
    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.setCurrentBlocker", in = InsteadOf.Code.ALL)
    public static void lockSupport_setCurrentBlocker(Object blocker) {
        Ctx x = ctx();
        Machine.of(x).parking.setBlocker(x, blocker);
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.getBlocker", in = InsteadOf.Code.ALL)
    public static Object lockSupport_getBlocker(Thread t) {
        Ctx x = ctx();
        return Machine.of(x).parking.blocker(x, t);
    }

    @InsteadOf(value = "java.util.concurrent.locks.LockSupport.unpark", in = InsteadOf.Code.ALL)
    public static void lockSupport_unpark(Thread t) {
        Ctx x = ctx();
        Machine.of(x).parking.unpark(x, t);
    }
}
