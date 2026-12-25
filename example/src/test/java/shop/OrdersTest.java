package shop;

import java.io.IOException;
import nz.rd.determino.Determino;
import nz.rd.determino.Setup;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.Test;

@DisabledOnOs(value = OS.WINDOWS, disabledReason = "files and sockets aren't modelled on Windows yet")
class OrdersTest {
    static final Setup POWER_MAY_FAIL = Determino.on(Platform.sequential()).with("crash");

    static String saves() throws IOException {
        Orders.save("tea, bread", true);
        return Orders.load();
    }

    static String savesWithoutSync() throws IOException {
        Orders.save("tea, bread", false);
        return Orders.load();
    }

    /** What the machine runs when the power is back: a method of this name beside the program. */
    static String recover() throws IOException {
        String orders = Orders.load();
        return orders == null ? "none yet" : "\"" + orders + "\"";
    }

    @Test
    void wholeOrNotThere() {
        POWER_MAY_FAIL.search(OrdersTest::saves).assertAlways(o -> o.equals("tea, bread") || o.equals("crashed: \"tea, bread\"") || o.equals("crashed: none yet"));
    }

    @Test
    void withoutSyncAnEmptyFile() {
        POWER_MAY_FAIL.search(OrdersTest::savesWithoutSync).assertSometimes("crashed: \"\"");
    }
}
