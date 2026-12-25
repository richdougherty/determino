package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.cpu.Loc;

/**
 * An object's monitor: who owns it, how many times, and who waits. To memory it is one word, taken by the JVM's
 * compare-and-set and given back by its volatile store (the spec's design 13.11; assumed there, not read from HotSpot).
 */
final class Monitor {
    GuestThread owner;
    int count;
    final List<GuestThread> waiters = new ArrayList<>();
    final Loc.Cell word = new Loc.Cell();
    /** Waited on or contended for at some time: see jit.MonitorCode. It stays so. */
    boolean inflated;
    /** Threads that found it held and wait for it. */
    final List<GuestThread> queued = new ArrayList<>();
}
