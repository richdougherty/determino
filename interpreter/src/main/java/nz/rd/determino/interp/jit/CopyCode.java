package nz.rd.determino.interp.jit;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Platform;

/**
 * The loads and stores that a System.arraycopy is, in the order its code makes them: the spec's
 * {@code spec/copies-and-fills.md} (rules CF1 to CF7, from traces of HotSpot's compiled copies; "seen", for the
 * lengths and builds traced, not what a JVM must do). Every access is of a whole element (CF1).
 *
 * <ul>
 * <li>CF2: a copy between two arrays, or downwards in one, goes up, an element loaded and then stored.
 * <li>CF3: a copy upwards in one array, the ranges overlapping, goes from the end to the start.
 * <li>CF4, AArch64: a short copy of int, long or byte is two blocks, one from each end, that overlap in the middle:
 *     every element is loaded first, those in the overlap twice, and then stored, those in the overlap twice. So a
 *     store by another thread between the two can be lost, and a store to the source between the two loads makes the
 *     copy store two values to one element.
 * <li>CF6, AArch64: a copy of up to 80 bytes loads everything before its first store.
 * </ul>
 *
 * <p>Not here: the lengths in blocks wider than an element on the other processors (CF6, CF7: taken as one element
 * at a time, which loses nothing where nothing orders two plain stores, and on x86-64 loses what CG6 infers and was
 * not seen); short, char, float, double and reference copies on AArch64 (not traced: one element at a time); fills
 * and loops (CF8, CF9). OpenJ9, the weakest platform and the sequential machine: one element at a time, upwards or
 * from the end as CF2 and CF3.
 */
public final class CopyCode {
    /**
     * One access of the copy: a load of the source's element {@code index} of the range into register {@code slot},
     * or a store of that register to the destination's element {@code index}.
     */
    public record Access(boolean store, int index, int slot) {}

    private final boolean aarch64;

    public CopyCode(Platform p) {
        this.aarch64 = p.vm() == Platform.Vm.HOTSPOT && p.arch() == Platform.Arch.AARCH64;
    }

    /**
     * @param element the array's element type as in a descriptor ({@code I}, {@code J}, {@code B}, ..., {@code L} or {@code [} for references)
     * @param upwardsInOne whether source and destination are one array, the destination higher and the ranges overlapping
     */
    public List<Access> plan(char element, int n, boolean upwardsInOne) {
        List<Access> plan = new ArrayList<>();
        int size = switch (element) {
            case 'J', 'D' -> 8;
            case 'I', 'F' -> 4;
            case 'S', 'C' -> 2;
            case 'B', 'Z' -> 1;
            default -> 4; // a reference, compressed
        };
        if (aarch64 && twice(element, n)) {
            int block = n == 1 ? 1 : Integer.highestOneBit(n - 1);
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < block; i++) {
                    plan.add(new Access(pass == 1, i, i));
                }
                for (int i = n - block; i < n; i++) {
                    plan.add(new Access(pass == 1, i, block + i - (n - block))); // the second block has registers of its own
                }
            }
        } else if (aarch64 && "IJB".indexOf(element) >= 0 && n * size <= 80) {
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < n; i++) {
                    plan.add(new Access(pass == 1, i, i));
                }
            }
        } else {
            for (int k = 0; k < n; k++) {
                int i = upwardsInOne ? n - 1 - k : k;
                plan.add(new Access(false, i, 0));
                plan.add(new Access(true, i, 0));
            }
        }
        return plan;
    }

    /** CF4's lengths, as traced. */
    private static boolean twice(char element, int n) {
        return switch (element) {
            case 'I' -> (n >= 1 && n <= 3) || (n >= 5 && n <= 7) || (n >= 9 && n <= 15) || (n >= 17 && n <= 23);
            case 'J' -> n == 1 || n == 3 || (n >= 5 && n <= 7) || (n >= 9 && n <= 11);
            case 'B' -> n == 1 || n == 2 || (n >= 4 && n <= 15) || (n >= 17 && n <= 31) || (n >= 33 && n <= 40) || n == 48;
            default -> false;
        };
    }
}
