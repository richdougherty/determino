package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import nz.rd.determino.internal.engine.Ctx;
import org.junit.jupiter.api.Test;

/**
 * A thread that has left the initialisers the JVM runs itself is no longer listed as inside one: the check, made at
 * every read and write, is then an empty map's. Before, a count of 0 stayed listed, so after the first such
 * initialiser every check hashed the thread's name (a profile of the quick suite: 1% of its samples).
 */
class ClassInitCountTest {
    private static Ctx thread(String id) {
        return (Ctx) Proxy.newProxyInstance(Ctx.class.getClassLoader(), new Class<?>[] {Ctx.class}, (p, m, args) -> {
            if (m.getName().equals("id")) {
                return id;
            }
            throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void aThreadOutOfTheJvmsInitialisersIsNoLongerListed() {
        ClassInit init = new ClassInit(null);
        Ctx main = thread("main");
        init.clinit(main, 1, null);
        init.clinit(main, 1, null);
        assertTrue(init.initialising(main));
        init.clinit(main, -1, null);
        assertTrue(init.initialising(main));
        init.clinit(main, -1, null);
        assertFalse(init.initialising(main));
        assertEquals(0, init.threadsListedInitialising());
    }
}
