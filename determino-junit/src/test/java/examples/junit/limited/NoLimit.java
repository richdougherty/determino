package examples.junit.limited;

import nz.rd.determino.junit.DeterminoSettings;
import nz.rd.determino.junit.DeterminoTest;

/** Turns off its package's time limit. */
@DeterminoSettings(timeLimit = "none")
public class NoLimit {
    @DeterminoTest
    void runs() {}
}
