import java.io.File;
import java.util.List;
import java.util.concurrent.Executors;

/** Processes that a program starts, and what goes between them. */
public class Children {
    static String said(Process p) throws Exception {
        return new String(p.getInputStream().readAllBytes()) + new String(p.getErrorStream().readAllBytes()) + p.waitFor();
    }

    static ProcessBuilder shell(String line) {
        return new ProcessBuilder("sh", "-c", line);
    }

    public static void main(String[] args) throws Exception {
        Process p = shell("echo out; echo err >&2; cat; exit 7").start();
        p.getOutputStream().write("given\n".getBytes());
        p.getOutputStream().close();
        System.out.println(said(p));
        System.out.println(said(shell("echo a; echo b >&2").redirectErrorStream(true).start()));
        System.out.println(shell("echo inherited").inheritIO().start().waitFor());
        File f = new File("child");
        System.out.println(new ProcessBuilder("echo", "to a file").redirectOutput(f).start().waitFor() + " " + f.length());
        f.delete();
        try {
            new ProcessBuilder("no-such-program").start();
        } catch (Exception e) {
            System.out.println(e.getMessage());
        }
        p = new ProcessBuilder("sleep", "100").start();
        System.out.println(p.isAlive() + " " + (p.pid() > 1));
        p.destroy();
        System.out.println(p.waitFor() + " " + p.isAlive());
        System.out.println(new ProcessBuilder("head", "-c", "3000000", "/dev/zero").start().getInputStream().readAllBytes().length);
        ProcessBuilder with = shell("echo $GIVEN; pwd").directory(new File("/"));
        with.environment().put("GIVEN", "two words");
        System.out.println(with.start().inputReader().lines().toList());
        p = new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-version").redirectErrorStream(true).start();
        System.out.println(said(p).lines().findFirst().get());
        try (var each = Executors.newVirtualThreadPerTaskExecutor()) {
            var all = List.of(1, 2, 3).stream().map(n -> each.submit(() -> shell("sleep 0.0" + n + "; echo " + n).start()
                    .inputReader().readLine())).toList();
            for (var one : all) {
                System.out.println(one.get());
            }
        }
        // Many short ones: each end has to be heard of at once.
        long began = System.nanoTime();
        for (int i = 0; i < 40; i++) {
            shell("exit 0").start().onExit().get();
        }
        System.out.println("at once: " + (System.nanoTime() - began < 15_000_000_000L));
    }
}
