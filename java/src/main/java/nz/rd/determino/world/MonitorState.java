package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A monitor ({@code synchronized}) that is owned, contended or waited on: an entry of {@link World#monitors}.
 *
 * @param process the process whose object it is
 * @param object the object, such as {@code java.lang.Object@4711}
 * @param owner the platform thread that owns it
 * @param virtualOwner the virtual thread that owns it, such as {@code java.lang.VirtualThread@4711}. Only a JVM whose virtual threads
 *     can unmount in a monitor has these; elsewhere the carrier is the owner
 * @param entryCount how many times the owner has entered it
 * @param blocked threads that are blocked entering it
 * @param waiting threads in {@code Object.wait}, the longest waiting first
 */
public record MonitorState(
        EmulatedProcess process,
        String object,
        Optional<EmulatedThread> owner,
        Optional<String> virtualOwner,
        int entryCount,
        List<EmulatedThread> blocked,
        List<EmulatedThread> waiting) {
    @Override
    public String toString() {
        Optional<String> by = owner.map(EmulatedThread::toString).or(() -> virtualOwner);
        List<String> said = new ArrayList<>();
        said.add(by.map(b -> "owned by " + b + (entryCount > 1 ? " (entry count " + entryCount + ")" : "")).orElse("not owned"));
        if (!blocked.isEmpty()) {
            said.add("blocked: " + names(blocked));
        }
        if (!waiting.isEmpty()) {
            said.add("waiting: " + names(waiting));
        }
        return object + ": " + String.join("; ", said);
    }

    private static String names(List<EmulatedThread> threads) {
        return String.join(", ", threads.stream().map(EmulatedThread::toString).toList());
    }
}
