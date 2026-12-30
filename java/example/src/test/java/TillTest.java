import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.world.EmulatedThread;
import nz.rd.determino.world.Machine;
import nz.rd.determino.world.Point;
import nz.rd.determino.world.World;
import org.junit.jupiter.api.Test;

class TillTest {
    static class Till {
        static long balance = 100;

        static void pay(long sum) {
            if (balance >= sum) {
                balance -= sum;
            }
        }

        public static void main(String[] args) throws Exception {
            Thread ann = new Thread(() -> pay(80), "Ann");
            Thread bob = new Thread(() -> pay(80), "Bob");
            ann.start();
            bob.start();
            ann.join();
            bob.join();
            System.out.println("left: " + balance);
        }
    }

    @Test
    void oneCanOverwriteWhatTheOtherPaid() {
        try (World world = new World()) {
            Machine jvm = world.java(Till.class).start();
            EmulatedThread ann = jvm.begin("Ann").until(Point.store("TillTest$Till.balance"));
            world.run().hold(ann).go();
            world.run().go();
            assertEquals("left: 20", jvm.console().strip());
        }
    }
}
