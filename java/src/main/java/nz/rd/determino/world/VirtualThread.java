package nz.rd.determino.world;

import java.util.List;
import java.util.Optional;

/**
 * A virtual thread that was started and has not ended, as it was when {@link AbstractProcess#virtualThreads} listed it.
 *
 * @param object its {@code java.lang.VirtualThread}
 * @param name empty if the program gave it none
 * @param state RUNNABLE, BLOCKED, WAITING or TIMED_WAITING, as its {@code getState} returns it
 * @param on the monitor that it enters or waits on, or the object that it is parked for, such as {@code java.lang.Object@4711}
 * @param carrier the thread that runs it now
 */
public record VirtualThread(
        EmulatedObject object, String name, Thread.State state, Optional<String> on, Optional<EmulatedThread> carrier) {
    /** The virtual thread's calls now, innermost first, without those of its carrier. Empty before it first runs. */
    public List<Call> calls() {
        EmulatedProcess process = object.process;
        return Call.all(process, process.world.ask("virtual thread calls", process.id, object.address()));
    }
}
