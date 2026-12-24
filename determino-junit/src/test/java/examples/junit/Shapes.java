package examples.junit;

import nz.rd.determino.junit.DeterminoTest;

/** Test shapes the extension refuses: each should fail with determino's own reason (see DeterminoExtensionTest). */
public class Shapes {
    public static class WithParameter {
        @DeterminoTest
        void takesOne(int n) {}
    }

    public static class NoConstructor {
        NoConstructor(int n) {}

        @DeterminoTest
        void t() {}
    }

    /** A constructor JUnit could resolve: the sandbox still makes its instance with no arguments, so it's refused. */
    public static class TestInfoConstructor {
        TestInfoConstructor(org.junit.jupiter.api.TestInfo info) {}

        @DeterminoTest
        void t() {}
    }

    /** Ends well, by exit: the check can't pass it, as the method did not return. */
    public static class ExitsZero {
        @DeterminoTest
        void exits() {
            System.exit(0);
        }
    }

    /** Replay makes one run: the explore it also names is not run, and the check says so. */
    public static class ReplayAndExplore {
        @DeterminoTest(replay = "determino schedule 1\n", explore = 2)
        void t() {}
    }

    /** Replay with seeds: the seeds aren't run, and the warning says so once. */
    public static class ReplayAndSeeds {
        @DeterminoTest(replay = "determino schedule 1\n", seeds = 3)
        void t() {}
    }

    public static class ReplayOnly {
        @DeterminoTest(replay = "determino schedule 1\n")
        void t() {}
    }

    /** A replay that names a thread the body never starts: the run diverges at its first departure. */
    public static class ReplayThatDiverges {
        @DeterminoTest(replay = "determino schedule 1\nt.7#1 -> t.0    # a thread that isn't\n")
        void t() {}
    }
}
