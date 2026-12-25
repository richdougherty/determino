package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Small programs with a known fault, each beside the form without it. */
class ToyExamplesTest {
    static final int BOUND = 20_000;

    static final Object a = new Object(), b = new Object();

    static String locksInTwoOrders() throws InterruptedException {
        Thread other = new Thread(() -> {
            synchronized (b) {
                synchronized (a) {}
            }
        });
        other.start();
        synchronized (a) {
            synchronized (b) {}
        }
        other.join();
        return "done";
    }

    static String locksInOneOrder() throws InterruptedException {
        Thread other = new Thread(() -> {
            synchronized (a) {
                synchronized (b) {}
            }
        });
        other.start();
        synchronized (a) {
            synchronized (b) {}
        }
        other.join();
        return "done";
    }

    @Test
    void deadlock() {
        Search s = Determino.search(ToyExamplesTest::locksInTwoOrders, BOUND);
        assertFalse(s.outcomes(Ending.STUCK).isEmpty(), s.toString());
        Determino.search(ToyExamplesTest::locksInOneOrder, BOUND).assertNever(Ending.STUCK);
    }

    static final class Box {
        int v;

        Box() {
            v = 42;
        }
    }

    static Box plain;
    static volatile Box safe;

    static String publishPlainly() throws InterruptedException {
        String[] seen = new String[1];
        Thread reader = new Thread(() -> {
            Box x = plain;
            seen[0] = x == null ? "nothing" : "" + x.v;
        });
        reader.start();
        plain = new Box();
        reader.join();
        return seen[0];
    }

    static String publishByVolatile() throws InterruptedException {
        String[] seen = new String[1];
        Thread reader = new Thread(() -> {
            Box x = safe;
            seen[0] = x == null ? "nothing" : "" + x.v;
        });
        reader.start();
        safe = new Box();
        reader.join();
        return seen[0];
    }

    @Test
    void unsafePublicationShowsOnArmAndNotOnX86() {
        Setup x86 = Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2));
        Setup arm = Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2));
        x86.search(ToyExamplesTest::publishPlainly, BOUND).assertAlways(o -> !o.equals("0"));
        arm.search(ToyExamplesTest::publishPlainly, BOUND).assertSometimes("0");
        arm.search(ToyExamplesTest::publishByVolatile, BOUND).assertAlways(o -> !o.equals("0"));
    }

    static String getThenPut() throws InterruptedException {
        ConcurrentHashMap<String, Integer> m = new ConcurrentHashMap<>();
        m.put("k", 0);
        Thread other = new Thread(() -> m.put("k", m.get("k") + 1));
        other.start();
        m.put("k", m.get("k") + 1);
        other.join();
        return "" + m.get("k");
    }

    static String merge() throws InterruptedException {
        ConcurrentHashMap<String, Integer> m = new ConcurrentHashMap<>();
        m.put("k", 0);
        Thread other = new Thread(() -> m.merge("k", 1, Integer::sum));
        other.start();
        m.merge("k", 1, Integer::sum);
        other.join();
        return "" + m.get("k");
    }

    @Test
    void checkThenActOnAConcurrentHashMap() {
        Determino.search(ToyExamplesTest::getThenPut, BOUND).assertSometimes("1");
        assertEquals(Set.of("2"), Determino.search(ToyExamplesTest::merge, BOUND).outcomes());
    }

    static boolean ready;

    static String waitsWithoutLooking() throws InterruptedException {
        Object lock = new Object();
        Thread signaller = new Thread(() -> {
            synchronized (lock) {
                lock.notify();
            }
        });
        signaller.start();
        synchronized (lock) {
            lock.wait();
        }
        return "woken";
    }

    static String waitsUntilReady() throws InterruptedException {
        Object lock = new Object();
        Thread signaller = new Thread(() -> {
            synchronized (lock) {
                ready = true;
                lock.notify();
            }
        });
        signaller.start();
        synchronized (lock) {
            while (!ready) {
                lock.wait();
            }
        }
        return "woken";
    }

    @Test
    void aSignalMissed() {
        Search s = Determino.search(ToyExamplesTest::waitsWithoutLooking, BOUND);
        assertFalse(s.outcomes(Ending.STUCK).isEmpty(), s.toString());
        Determino.search(ToyExamplesTest::waitsUntilReady, BOUND).assertNever(Ending.STUCK);
    }

    static String givesUpAfterAMinute() throws InterruptedException {
        Object lock = new Object();
        Thread signaller = new Thread(() -> {
            synchronized (lock) {
                ready = true;
                lock.notify();
            }
        });
        synchronized (lock) {
            signaller.start();
            lock.wait(60_000);
            return ready ? "ready" : "gave up";
        }
    }

    @Test
    void aTimedWaitEndsEarlyOnlyInAWorldWhereItMay() {
        Setup calm = Determino.on(Platform.sequential());
        Search s = calm.search(ToyExamplesTest::givesUpAfterAMinute, BOUND);
        assertEquals(Set.of("ready"), s.outcomes());
        assertTrue(s.toString().contains("timeouts"), s.toString());
        calm.with("timeouts").search(ToyExamplesTest::givesUpAfterAMinute, BOUND).assertSometimes("gave up");
    }

    static void write(boolean sync) throws Exception {
        try (FileOutputStream out = new FileOutputStream(new File("log"))) {
            out.write('A');
            if (sync) {
                out.getFD().sync();
            }
        }
        nz.rd.determino.guest.Outside.tell("saved");
    }

    static String savedWithoutSync() throws Exception {
        write(false);
        return "up";
    }

    static String savedWithSync() throws Exception {
        write(true);
        return "up";
    }

    static String savedWithSyncOfTheDirectoryToo() throws Exception {
        try (FileOutputStream out = new FileOutputStream(new File("log"))) {
            out.write('A');
            out.getFD().sync();
        }
        try (FileChannel here = FileChannel.open(Path.of("."), StandardOpenOption.READ)) {
            here.force(true);
        }
        nz.rd.determino.guest.Outside.tell("saved");
        return "up";
    }

    /** What the machine runs when the power is back. */
    static String recover() throws Exception {
        if (nz.rd.determino.guest.Outside.told() == 0) {
            return "nothing promised";
        }
        File f = new File("log");
        if (!f.exists()) {
            return "no file";
        }
        try (FileInputStream in = new FileInputStream(f)) {
            return in.read() == 'A' ? "kept" : "empty";
        }
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "the program's files and sockets aren't modelled on Windows yet")
    void aFileAfterAPowerFailure() {
        Setup s = Determino.on(Platform.sequential()).with("crash");
        s.search(ToyExamplesTest::savedWithoutSync, BOUND).assertSometimes("crashed: empty");
        // The file's content is on the disk; its name is an entry of the directory, which nobody synced.
        Search synced = s.search(ToyExamplesTest::savedWithSync, BOUND);
        synced.assertAlways(o -> !o.equals("crashed: empty"));
        synced.assertSometimes("crashed: no file");
        assertEquals(Set.of("up", "crashed: kept", "crashed: nothing promised"), s.search(ToyExamplesTest::savedWithSyncOfTheDirectoryToo, BOUND).outcomes());
    }

    static String oneRead() throws Exception {
        ServerSocket server = new ServerSocket(7779);
        Thread s = new Thread(() -> {
            try (Socket c = server.accept()) {
                c.getOutputStream().write("hello".getBytes());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        s.start();
        String got;
        try (Socket c = new Socket("127.0.0.1", 7779)) {
            byte[] bytes = new byte[5];
            got = new String(bytes, 0, Math.max(c.getInputStream().read(bytes), 0));
        }
        s.join();
        server.close();
        return got;
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "the program's files and sockets aren't modelled on Windows yet")
    void aShortReadFromASocket() {
        Determino.search(ToyExamplesTest::oneRead, 300).assertSometimes("hell");
    }

    static int balance = 100;

    static boolean pays(int amount) {
        if (balance >= amount) {
            balance -= amount;
            return true;
        }
        return false;
    }

    static String twoCustomersPay() throws InterruptedException {
        boolean[] paid = new boolean[2];
        Thread ann = new Thread(() -> paid[0] = pays(80), "Ann");
        Thread bob = new Thread(() -> paid[1] = pays(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return "Ann " + paid[0] + ", Bob " + paid[1] + ", left " + balance;
    }

    @Test
    void twoWithdrawalsFromATill() {
        Search s = Determino.search(ToyExamplesTest::twoCustomersPay, BOUND);
        assertEquals(Set.of("Ann true, Bob false, left 20", "Ann false, Bob true, left 20", "Ann true, Bob true, left -60", "Ann true, Bob true, left 20"), s.outcomes());
        System.out.println(s + "\n\n" + s.run("Ann true, Bob true, left -60").told());
    }

    /** What a failure says besides the run itself: where a run that goes right parts from it. For the till: at Bob's look at the balance. */
    @Test
    void theNearestRunThatGoesRight() {
        Search s = Determino.search(ToyExamplesTest::twoCustomersPay, BOUND);
        Run wrong = s.run("Ann true, Bob true, left -60");
        Beside b = wrong.nearest(r -> !r.outcome().contains("true, Bob true"));
        Step here = wrong.path().get(b.step());
        assertTrue(here.what().equals("reads ToyExamplesTest.balance = 100"), here.toString());
        assertEquals(wrong.path().subList(0, b.step()), b.other().path().subList(0, b.step()));
        assertEquals(null, wrong.nearest(r -> false));
        AssertionError e = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> s.assertAlways(o -> !o.contains("true, Bob true")));
        System.out.println(e.getMessage());
        assertTrue(e.getMessage().contains(b.toString()), e.getMessage());
    }
}
