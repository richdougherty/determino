package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

/**
 * A few traces and snapshots kept in {@code src/test/resources/held}. If what the machine does or how it is told changes, these files
 * change, and the change is there to be read: run with {@code -Dheld.write=true}, then look at the diff before keeping it.
 *
 * <p>So that another update of the JDK doesn't change them: objects are numbered as they come in the file, and what goes on inside the
 * JDK is left out.
 */
class HeldStillTest {
    /** The lines of these programs are in the files: add new ones below them. */
    static class Account {
        int balance = 100;
        boolean closed;

        void pay(int amount) {
            int had = balance;
            balance = had - amount;
        }
    }

    static Account account;

    static int lostPayment() throws InterruptedException {
        account = new Account();
        Thread ann = new Thread(() -> account.pay(20), "Ann");
        ann.start();
        account.pay(30);
        ann.join();
        return account.balance;
    }

    static int x, y, a, b;

    static String storeBuffering() throws InterruptedException {
        x = y = 0;
        Thread ann = new Thread(() -> {
            x = 1;
            a = y;
        }, "Ann");
        ann.start();
        y = 1;
        b = x;
        ann.join();
        return a + "," + b;
    }

    @Test
    void takingTurns() throws IOException {
        Run run = Determino.run(HeldStillTest::lostPayment, "main to the write of HeldStillTest$Account.balance", "Ann to end");
        assertEquals("70", run.outcome());
        held("lost-payment.trace", run.trace());
        Moment lost = run.at(run.path().stream().filter(s -> s.who().equals("main") && s.toString().contains("balance = 70")).findFirst().orElseThrow().number());
        held("lost-payment.snapshot", lost.snapshot().text());
        held("lost-payment.since", String.join("\n", lost.next().snapshot().since(lost.snapshot())) + "\n");
    }

    @Test
    void onAProcessor() throws IOException {
        Run run = Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2))
                .run(HeldStillTest::storeBuffering, "Ann to the write of HeldStillTest.x", "Ann 2", "main to the read of HeldStillTest.x", "main 1");
        assertEquals("0,0", run.outcome());
        held("store-buffering.trace", run.trace());
        Step write = run.path().stream().filter(s -> s.who().equals("Ann") && s.toString().contains("HeldStillTest.x")).findFirst().orElseThrow();
        held("store-buffering.snapshot", run.at(write.number() + 1).snapshot().text());
    }

    private static void held(String file, String text) throws IOException {
        Path path = Path.of("src/test/resources/held", file);
        String now = still(text);
        if (Boolean.getBoolean("held.write")) {
            Files.createDirectories(path.getParent());
            Files.writeString(path, now);
        }
        assertEquals(Files.readString(path), now, path + " is another one now");
    }

    private static String still(String text) {
        Map<String, String> numbers = new LinkedHashMap<>();
        String own = text.lines().filter(l -> !l.contains("  in ") && !l.contains("  at Thread.")).collect(Collectors.joining("\n")) + "\n";
        own = Pattern.compile("@(1[0-9a-f]{8})").matcher(own).replaceAll(m -> "@" + numbers.computeIfAbsent(m.group(1), k -> "" + (numbers.size() + 1)));
        // A thread's steps inside the JDK are left out, and so not counted.
        Map<String, Integer> steps = new LinkedHashMap<>();
        return Pattern.compile("(?m)^([^\\d\n]+) \\d+  ").matcher(own).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + " " + steps.merge(m.group(1), 1, Integer::sum) + "  "));
    }
}
