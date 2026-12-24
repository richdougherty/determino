package examples.nodes;

import nz.rd.determino.Guest;

/**
 * A durable counter service: each "inc" is applied in memory, written to disk and acknowledged. In mode
 * {@code "sync"} the write is synced before the acknowledgement; in {@code "nosync"} it isn't, so a crash can lose
 * an increment the client was told had happened.
 */
public class Counter {
    static int applied;
    /** How many times {@code serve} has started with these statics: 1, whatever the node has been through, if a restart gets fresh ones. */
    static int boots;
    static int[] recent = new int[4];
    /** Set once what was on disk has been read back. */
    static boolean recovered;

    public static void serve(String mode) {
        boots++;
        String saved = Guest.diskRead("count");
        applied = saved == null || saved.isEmpty() ? 0 : Integer.parseInt(saved); // A power cut may leave the file empty.
        recovered = true;
        while (true) {
            String message = Guest.receive();
            if (message.equals("exit")) {
                System.exit(3); // The process ends itself: the node is dead until the harness starts it again.
            } else if (message.equals("ready?")) {
                Guest.send("harness", "ready");
            } else if (message.equals("inc")) {
                applied++;
                recent[applied % recent.length] = applied;
                Guest.diskWrite("count", String.valueOf(applied));
                if (mode.equals("sync")) {
                    Guest.diskSync("count");
                }
                Guest.send("harness", "ack " + applied);
            }
        }
    }

    public static String status() {
        return "applied=" + applied + " boots=" + boots;
    }
}
