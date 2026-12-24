package examples.nodes;

// doc:begin account
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import nz.rd.determino.Cluster;
import nz.rd.determino.Guest;
import nz.rd.determino.junit.Determino;
import org.junit.jupiter.api.Test;

class AccountTest {
    /** One process: it stores each deposit, and says so. */
    public static class Account {
        static final Path LOG = Path.of("/tmp/account");

        public static void run() throws Exception {
            try (FileChannel log = FileChannel.open(LOG, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                while (true) {
                    String deposit = Guest.receive();
                    log.write(ByteBuffer.wrap((deposit + "\n").getBytes()));
                    log.force(true);
                    Guest.send("harness", "stored " + deposit);
                }
            }
        }

        public static String stored() throws Exception {
            return Files.readString(LOG).strip();
        }
    }

    @Test
    void aStoredDepositSurvivesAPowerCut() {
        Cluster cluster = Cluster.of(AccountTest.class).node("bank", Account.class.getName(), "run");
        Determino.check(cluster, Determino.Runs.usual().explore(1), test -> {
            test.start("bank");
            test.send("bank", "100");
            assertEquals("stored 100", test.receive());
            test.powerOff("bank");
            test.start("bank");
            assertEquals("100", test.call("bank", Account.class.getName(), "stored"));
        });
    }
}
// doc:end account
