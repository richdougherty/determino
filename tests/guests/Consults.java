import java.io.*;

/** Starts a program, tells it something, and prints what comes of it. */
public class Consults {
    public static void main(String[] args) throws Exception {
        Process p = new ProcessBuilder(args).start();
        try (Writer w = p.outputWriter()) {
            w.write("question\n");
        }
        String answer = p.inputReader().readLine();
        System.out.println(answer + " and " + p.errorReader().readLine() + ", " + p.waitFor() + ", " + System.getenv("NAME"));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        System.out.println("waits");
        Thread.sleep(Long.MAX_VALUE);
    }
}
