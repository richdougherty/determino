// flags: ; seconds: 120
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Spawns other JVMs: what they get, what they give, and how they end. The same class is the one that is started. */
public class Spawns {
    static ProcessBuilder java(String... words) {
        List<String> all = new ArrayList<>(List.of(ProcessHandle.current().info().command().get(), "-cp",
            System.getProperty("java.class.path"), "Spawns"));
        all.addAll(List.of(words));
        return new ProcessBuilder(all);
    }

    static String read(InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
    }

    static void failing(ProcessBuilder b) {
        try {
            b.start();
            System.out.println("started?");
        } catch (IOException e) {
            for (Throwable t = e; t != null; t = t.getCause()) System.out.println(t);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            child(args);
            return;
        }
        Path dir = Files.createTempDirectory("starts");

        ProcessBuilder b = java("echo", "two words", "");
        b.environment().put("GREETING", "hello");
        b.directory(dir.toFile());
        // The class path may be relative.
        b.command().set(2, new File(System.getProperty("java.class.path").split(File.pathSeparator)[0]).getAbsolutePath());
        Process p = b.start();
        try (Writer w = p.outputWriter()) {
            w.write("a line\nanother\n");
        }
        System.out.println(read(p.getInputStream()).replace(dir.toRealPath().toString(), "DIR"));
        System.out.println("errors: " + read(p.getErrorStream()));
        System.out.println(p.waitFor() + " " + p.isAlive() + " " + p.exitValue());

        p = java("fail").redirectErrorStream(true).start();
        System.out.println(read(p.getInputStream()) + " / " + p.waitFor());

        p = java("inherit").inheritIO().start();
        System.out.println("inherited: " + p.waitFor());

        Path out = dir.resolve("out");
        p = java("inherit").redirectOutput(out.toFile()).start();
        p.waitFor();
        p = java("inherit").redirectOutput(ProcessBuilder.Redirect.appendTo(out.toFile())).start();
        p.waitFor();
        System.out.println("file: " + Files.readAllLines(out));

        // Its hooks run, or they don't.
        for (boolean force : new boolean[] {false, true}) {
            p = java("wait").start();
            BufferedReader r = p.inputReader();
            System.out.println(r.readLine());
            try {
                p.exitValue();
            } catch (IllegalThreadStateException e) {
                System.out.println(e.getMessage());
            }
            System.out.println("children: " + ProcessHandle.current().children().count() + " alive: "
                + p.toHandle().isAlive() + " parent: " + p.toHandle().parent().equals(Optional.of(ProcessHandle.current())));
            System.out.println("ends in 10 ms: " + p.waitFor(10, TimeUnit.MILLISECONDS));
            p.toHandle().onExit();
            if (force) p.toHandle().destroyForcibly(); else p.toHandle().destroy();
            System.out.println(r.readLine() + " " + p.onExit().get().waitFor());
        }

        failing(new ProcessBuilder("no-such-program", "x"));
        failing(java("echo").directory(dir.resolve("none").toFile()));
        Path file = Files.writeString(dir.resolve("tool"), "?");
        failing(new ProcessBuilder(file.toString()));
        failing(new ProcessBuilder(dir.toString()));
    }

    static void child(String[] args) throws Exception {
        switch (args[0]) {
            case "echo" -> {
                System.out.println(Arrays.toString(args) + " in " + System.getProperty("user.dir") + " "
                    + new File("x").getAbsolutePath());
                System.out.println(System.getenv("GREETING"));
                Files.writeString(Path.of("made"), "by the child");
                try (var in = new FileInputStream("made")) {
                    System.out.println(read(in));
                }
                BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
                for (String l; (l = in.readLine()) != null; ) System.out.println("read " + l);
                System.err.println("a word of error");
                System.exit(-3);
            }
            case "fail" -> {
                System.out.println("out");
                System.err.println("err");
                System.exit(7);
            }
            case "inherit" -> System.out.println("from the child");
            case "wait" -> {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
                System.out.println("ready");
                Thread.sleep(Long.MAX_VALUE);
            }
        }
    }
}
