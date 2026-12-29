package nz.rd.determino.world;

/**
 * A fault that can be brought about now: one entry of {@link World#faults}.
 *
 * @param part the part of the world it belongs to: {@code network}, {@code call}, {@code thread}, {@code process} or
 *     {@code machine}
 * @param step the step in the format accepted by {@link World#step}, such as {@code lose 3} or {@code power 0}
 * @param description the step and what it does, as {@link World#describe} returns it
 */
public record Fault(String part, String step, String description) {
    @Override
    public String toString() {
        return part + ": " + description;
    }
}
