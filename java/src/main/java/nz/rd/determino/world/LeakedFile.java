package nz.rd.determino.world;

import java.util.List;

/**
 * A file, socket, selector or pipe that a program left open: an entry of {@link World#leakedFiles}.
 *
 * @param kind {@code file}, {@code socket}, {@code selector} or {@code pipe}
 * @param name the path of a file, or the addresses of a socket, such as {@code 10.0.0.1:40000 -> 10.0.0.2:80}
 * @param opened which thread opened it, where in the program, and at which step
 * @param stack the calls that opened it, innermost first, each as {@code shop.Till.pay:15}
 * @param process the machine and the process, as {@code 0/0}
 * @param descriptor the number that the process has for it
 * @param hasEnded whether the process ended with it open
 * @param isReachable whether the program could still close it, because it still has the object
 * @param isJdk whether the JDK opened it for itself
 */
public record LeakedFile(String kind, String name, Race.Access opened, List<String> stack, String process, int descriptor,
        boolean hasEnded, boolean isReachable, boolean isJdk) {
    /** One line, with the place that opened it. */
    @Override
    public String toString() {
        return (kind + " " + name).strip() + ", opened by " + opened.threadName() + " at " + opened.location() + ", step " + opened.step();
    }
}
