package examples;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * Statics of several kinds, each changed by a run: a counter, a list made by the static initialiser, a lambda held in
 * a static, an enum looked up by name. A run that reuses an earlier run's classes must find them all as new.
 */
public class ReuseStatics {
    enum Colour {
        RED,
        GREEN,
        BLUE
    }

    static int counter;
    static int base = 10;
    static final List<String> SEEN = new ArrayList<>();
    static Colour last;
    static final IntSupplier BUMP = () -> ++counter;

    public static void main(String[] args) throws InterruptedException {
        int[] got = new int[2];
        Thread a = new Thread(() -> {
            got[0] = BUMP.getAsInt();
            SEEN.add("a");
        });
        Thread b = new Thread(() -> {
            got[1] = BUMP.getAsInt() + base;
            base++;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        boolean wasNull = last == null;
        last = Colour.valueOf("GREEN");
        String s =
                switch (last) {
                    case RED -> "r";
                    case GREEN -> "g";
                    case BLUE -> "b";
                };
        System.out.println(counter + " " + got[0] + " " + got[1] + " " + SEEN.size() + " " + base + " " + s + " "
                + wasNull + " " + (last == Colour.GREEN) + " " + (Colour.values()[1] == Colour.GREEN));
    }
}
