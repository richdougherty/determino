import java.io.*;
import java.util.concurrent.*;
import sun.misc.Signal;

/** Sets a terminal's modes with the commands that libraries use, and reads it in each. */
class Terminals {
    public static void main(String[] args) throws Exception {
        System.out.println("console " + (System.console() != null));
        run(true, "tty");
        run(true, "stty", "size");
        run(true, "stty", "-g");
        run(true, "stty", "-a");
        run(true, "stty");
        run(false, "stty", "-F", "/dev/tty", "size");
        run(false, "stty", "size");
        run(false, "tty");
        run(true, "stty", "bogus");
        run(false, "stty", "-F", "/dev/none", "-a");

        System.out.print("name? ");
        System.out.println("[" + System.console().readLine() + "]");
        System.out.print("password? ");
        System.out.println("[" + new String(System.console().readPassword()) + "]");

        String saved = run(false, "/bin/sh", "-c", "stty -g < /dev/tty").trim();
        run(false, "/bin/sh", "-c", "stty -icanon -echo min 1 < /dev/tty");
        run(true, "stty", "-a");
        InputStream in = new FileInputStream("/dev/tty");
        System.out.print("keys? ");
        StringBuilder keys = new StringBuilder();
        for (int c; (c = in.read()) != 'q'; ) {
            keys.append(c).append(in.available() > 0 ? "+" : " ");
        }
        System.out.println(keys);
        run(true, "stty", "min", "0", "time", "2");
        long before = System.nanoTime();
        System.out.println("nothing: " + in.read() + " " + (System.nanoTime() - before) / 200_000_000);

        BlockingQueue<String> signals = new LinkedBlockingQueue<>();
        Signal.handle(new Signal("INT"), s -> signals.add("interrupt"));
        Signal.handle(new Signal("WINCH"), s -> signals.add("size"));
        System.out.print("interrupt? ");
        System.out.println(signals.take());
        System.out.print("resize? ");
        System.out.println(signals.take());
        run(true, "stty", "size");
        run(true, "stty", "cols", "60");
        System.out.println(signals.take());
        run(true, "stty", "-a");

        run(true, "stty", saved);
        run(true, "stty", "raw", "-echo");
        run(true, "stty", "-a");
        run(true, "stty", "sane");
        run(true, "stty", "-a");
        run(true, "stty", "intr", "undef", "erase", "^H", "eol", "x");
        run(true, "stty", "-a");
        run(true, "stty");
        run(true, "stty", "eol", "undef");
        System.out.print("end? ");
        System.out.println(System.console().readLine());
        System.out.println(System.in.read());
    }

    static String run(boolean inherits, String... command) throws Exception {
        ProcessBuilder b = new ProcessBuilder(command);
        if (inherits) {
            b.redirectInput(ProcessBuilder.Redirect.INHERIT);
        }
        Process p = b.start();
        String out = new String(p.getInputStream().readAllBytes());
        String error = new String(p.getErrorStream().readAllBytes());
        System.out.println("$ " + String.join(" ", command) + " -> " + p.waitFor());
        System.out.print(out + error);
        return out;
    }
}
