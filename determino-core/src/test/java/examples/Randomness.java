package examples;

import java.util.Random;
import java.util.UUID;

public class Randomness {
    public static String draw() {
        return new Random().nextInt(1000) + " " + Math.random() + " " + UUID.randomUUID();
    }
}
