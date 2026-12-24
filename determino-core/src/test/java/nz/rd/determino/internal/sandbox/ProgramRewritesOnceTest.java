package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import org.junit.jupiter.api.Test;

/**
 * A class asked for by several runs at once (a search on several threads) is rewritten once, and every run gets the
 * same bytes: before, each run that asked before the first rewrite was stored rewrote it again.
 */
class ProgramRewritesOnceTest {
    @Test
    void aClassAskedForByRunsAtOnceIsRewrittenOnce() throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            Program p = new Program(getClass().getClassLoader());
            int n = 8;
            CyclicBarrier together = new CyclicBarrier(n);
            byte[][] got = new byte[n][];
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int me = i;
                Thread t = new Thread(() -> {
                    try {
                        together.await();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    got[me] = p.guestClass("examples.DoubleCheckedLocking");
                });
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) {
                t.join();
            }
            for (int i = 1; i < n; i++) {
                assertTrue(got[0] == got[i], "rewritten again: attempt " + attempt + ", thread " + i);
            }
            int sites = p.sites.size();
            p.guestClass("examples.DoubleCheckedLocking");
            assertEquals(sites, p.sites.size());
        }
    }

    /**
     * Rewriting a class that calls many methods of another reads that other class a few times, not once a method: whether
     * C2 inlines each call ({@code Inlining.notInlined}) read the callee's whole class again for each method, a fifth
     * of rewriting's time. Each kind of fact about a class is read once (its access, its fields, its methods' sizes).
     */
    @Test
    void aCalleesClassIsReadAFewTimesNotOnceAMethodCalled() {
        Program p = new Program(getClass().getClassLoader());
        p.guestClass("examples.ManyCalls");
        int reads = p.classFilesRead.get("examples/ManyCalls$Callee");
        assertTrue(reads <= 3, reads + " reads of a class 8 of whose methods are called: " + p.classFilesRead);
    }

    /**
     * A JDK class's file is read from the JDK once in the JVM, however many programs ask for it: every program's
     * rewriter reads the JDK classes it calls into and the surrogates it rewrites, and that was a tenth of rewriting's
     * allocation (RewriteBench).
     */
    @Test
    void aJdkClassFileIsReadOnceForEveryProgram() throws Exception {
        String name = Program.SURROGATE + "java/util/concurrent/locks/StampedLock";
        int before = Program.JDK_CLASS_FILE_READS.get();
        byte[] first = new Program(getClass().getClassLoader()).classFile(name);
        byte[] second = new Program(getClass().getClassLoader()).classFile(name);
        assertTrue(first != null && first == second, "the same bytes");
        assertTrue(Program.JDK_CLASS_FILE_READS.get() - before <= 1, "read again for the second program");
    }
}
