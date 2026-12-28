import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TimeZone;

/** What a program sees of the user, the system, the clock and the terminal. */
public class Surroundings {
    public static void main(String[] args) throws Exception {
        for (String p : new String[] {"user.name", "user.home", "user.dir", "os.name", "os.version", "os.arch", "java.io.tmpdir",
                "user.language", "file.encoding", "java.version"}) {
            System.out.println(p + "=" + System.getProperty(p));
        }
        System.out.println(TimeZone.getDefault().getID() + " " + System.getenv("SAID") + " " + Arrays.toString(args));
        System.err.println("to the errors");
        Path now = Files.writeString(Path.of("now"), "x");
        System.out.println("own file: " + Files.getOwner(now) + ", now: "
                + (Math.abs(System.currentTimeMillis() - Files.getLastModifiedTime(now).toMillis()) < 10_000));
        long began = System.nanoTime();
        Thread.sleep(200);
        System.out.println("slept: " + (System.nanoTime() - began >= 200_000_000));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null; ) {
            System.out.println("read " + line);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        System.exit(args.length);
    }
}
