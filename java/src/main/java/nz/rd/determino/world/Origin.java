package nz.rd.determino.world;

/**
 * A step of a thread that stored a value or made an object, as an observed world noted it.
 *
 * @param thread the thread that did the step
 * @param step the world's step count at that step
 * @param shown the same in words, with the method and the line: {@code 0/0/1 "other" at shop.Till.pay:15, step 350102}
 */
public record Origin(EmulatedThread thread, long step, String shown) {
    @Override
    public String toString() {
        return shown;
    }
}
