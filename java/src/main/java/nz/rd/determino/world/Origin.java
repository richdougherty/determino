package nz.rd.determino.world;

/**
 * Who stored a value or made an object, as an observed world noted it: a step of a thread, or, in a history from a file, a change that the
 * debugger or a Python or JavaScript script made by hand.
 *
 * @param thread the thread that did the step; null if no step of the program did it
 * @param step the world's step count then
 * @param shown the same in words, with the method and the line: {@code 0/0/1 "other" at shop.Till.pay:15, step 350102}
 */
public record Origin(EmulatedThread thread, long step, String shown) {
    @Override
    public String toString() {
        return shown;
    }
}
