import java.nio.file.Files;
import java.nio.file.Path;

/** A library that unpacks its native code to a temporary file and loads that, and does without it if that fails. */
class Unpacks {
    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("libfast", ".so");
        Files.write(file, new byte[] {127, 'E', 'L', 'F'});
        String how = "fast";
        try {
            System.load(file.toString());
        } catch (UnsatisfiedLinkError e) {
            how = "slow";
        }
        System.out.println(how);
    }
}
