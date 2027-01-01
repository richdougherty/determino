package nz.rd.determino.world;

import java.time.Duration;
import java.util.Optional;

/**
 * Something that happens once the clock of its machine has come so far. One entry of {@link World#pendingEvents}.
 *
 * @param machine the machine whose clock it waits for
 * @param time how long until it is due, on that clock
 * @param kind what kind of event it is
 * @param thread the thread, for {@link Kind#THREAD}
 * @param description what it is, in words
 */
public record PendingEvent(Machine machine, Duration time, Kind kind, Optional<EmulatedThread> thread, String description) {
    /**
     * {@code THREAD}: a wait, a sleep or a delayed call of a thread ends. {@code DATA}, {@code DATAGRAM}: data arrives.
     * {@code RESET}: a reset or a refusal of a connection arrives. {@code GIVE_UP}: the system stops sending again what gets no
     * answer.
     */
    public enum Kind { THREAD, DATA, DATAGRAM, RESET, GIVE_UP }

    @Override
    public String toString() {
        return "in " + time + ", " + machine + ": " + kind + ", " + description;
    }
}
