package nz.rd.determino.guest;

/**
 * Marks, in a program, the stretch that a search is about. Before {@link #from} and after {@link #until} the machine
 * takes one fixed path (at each point the first thing that can happen: each access finishes as it is reached, the
 * lowest-numbered thread goes on); between them every choice is open. So a program can build its state, start its
 * threads, and have only the part in question searched. On a real JVM both do nothing.
 *
 * <p>A search of a program that never calls {@code from} is of the whole program.
 */
public final class Search {
    private Search() {}

    public static void from() {}

    public static void until() {}
}
