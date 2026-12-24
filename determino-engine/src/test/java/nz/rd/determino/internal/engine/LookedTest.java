package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** {@link Looked}: a list without repeats, that compares few of its elements. */
class LookedTest {
    /** Counts how often it is compared. */
    private record Target(String name, int hash, int[] compared) {
        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            compared[0]++;
            return o instanceof Target t && t.name.equals(name);
        }
    }

    /** Every step asks for each loop it is in: compared with each target there, it was the second hottest method of a run. */
    @Test
    void aTargetIsComparedOnlyWithThoseOfItsHash() {
        int[] compared = new int[1];
        Looked l = new Looked();
        for (int round = 0; round < 10; round++) {
            for (int i = 0; i < 32; i++) {
                l.add(new Target("t" + i, i, compared));
            }
        }
        assertEquals(32, l.size());
        assertEquals(9 * 32, compared[0]); // Each time again, with its equal.
    }

    @Test
    void itHoldsWhatAListWithoutRepeatsWould() {
        Random random = new Random(1);
        Looked l = new Looked();
        Looked other = new Looked();
        List<Object> list = new ArrayList<>();
        List<Object> otherList = new ArrayList<>();
        int same = 0;
        for (int i = 0; i < 100_000; i++) {
            int what = random.nextInt(40);
            if (what == 0) {
                l.clear();
                list.clear();
            } else if (what == 1) {
                other.set(l);
                otherList = new ArrayList<>(list);
            } else if (what == 2) {
                Looked copy = new Looked(other);
                l.set(copy);
                copy.add("not in the one it was copied to");
                list = new ArrayList<>(otherList);
            } else {
                // New strings, some of one hash ("Aa" and "BB").
                String target = (random.nextBoolean() ? "Aa" : "BB") + random.nextInt(random.nextBoolean() ? 3 : 20);
                boolean both = random.nextInt(4) == 0;
                l.add(target);
                if (!list.contains(target)) {
                    list.add(target);
                }
                if (both) {
                    other.add(target);
                    if (!otherList.contains(target)) {
                        otherList.add(target);
                    }
                }
            }
            List<Object> held = new ArrayList<>();
            for (int j = 0; j < l.size(); j++) {
                held.add(l.get(j));
            }
            assertEquals(list, held);
            assertEquals(list.isEmpty(), l.isEmpty());
            boolean alike = list.size() == otherList.size() && list.containsAll(otherList);
            assertEquals(alike, l.same(other));
            same += alike ? 1 : 0;
        }
        assertEquals(true, same > 1_000 && same < 99_000, same + " alike");
    }
}
