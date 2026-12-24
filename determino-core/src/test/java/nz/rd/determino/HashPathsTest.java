package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.HashPaths;
import nz.rd.determino.internal.engine.SystemProperties;
import org.junit.jupiter.api.Test;

/** Identity hashes come from names that depend on who first touched an object, which no step tells a search of. */
class HashPathsTest {
    /**
     * A run left out as an earlier one shows it would be pruned really would be: made after all, it fails the search if
     * not. Without {@code Names.identityHash} telling the search, it does under about one salt in ten.
     */
    @Test
    void aPathThatGoesByAnIdentityHashIsNotForetoldFromAnotherHash() {
        String before = System.getProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
        System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, "checked");
        try {
            int both = 0;
            for (int salt = 0; salt < 40; salt++) {
                both += Scenario.of(HashPaths.class, "run")
                                        .hashSalt(salt)
                                        .search()
                                        .bound(1 + salt % 3)
                                        .run()
                                        .outcomes()
                                        .size()
                                == 2
                        ? 1
                        : 0;
            }
            assertTrue(both > 0, "no salt sent the hasher to the reader's slot");
        } finally {
            if (before == null) {
                System.clearProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
            } else {
                System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, before);
            }
        }
    }
}
