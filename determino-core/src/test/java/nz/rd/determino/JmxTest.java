package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jmx.RegisterBean;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** JMX: each run has its own platform MBean server. */
class JmxTest {
    @Test
    void eachRunHasItsOwnPlatformMBeanServer() {
        Scenario s = Scenario.main(RegisterBean.class);
        for (int run = 0; run < 2; run++) {
            assertEquals("registered before: false count: 1", s.run(Oracle.usual()).label(), "run " + run);
        }
    }
}
