package examples;

/** Prints the run's randomness: the same in every run, as a replay needs, whatever seed chose the schedule. */
public class SeedEcho {
    public static void main(String[] args) {
        System.out.println("seed gave " + new java.util.Random().nextInt(1_000_000));
    }
}
