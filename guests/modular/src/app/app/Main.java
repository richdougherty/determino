package app;

import java.util.ServiceLoader;
import java.util.stream.Collectors;

/** A program that is a module, with a service from another. */
public class Main {
    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            // Another as itself.
            var command = ProcessHandle.current().info().command().get();
            var again = new ProcessBuilder(command, "-p", System.getProperty("jdk.module.path"), "-m", "app/app.Main", "of", args[0]);
            String said = new String(again.redirectErrorStream(true).start().getInputStream().readAllBytes());
            System.out.println("another: " + said.lines().findFirst().get());
            return;
        }
        Module own = Main.class.getModule();
        System.out.println(own + " " + own.getDescriptor().requires().stream().map(r -> r.name()).sorted().toList() + " " + String.join(",", args));
        for (var g : ServiceLoader.load(lib.Greets.class)) {
            System.out.println(g.greets("world") + " from " + g.getClass().getModule());
            try {
                System.out.println(g.getClass().getDeclaredConstructor().newInstance());
            } catch (IllegalAccessException e) {
                System.out.println(e.getMessage());
            }
        }
        for (String p : new String[] {"java.class.path", "jdk.module.main", "jdk.module.main.class"}) {
            System.out.println(p + "=" + System.getProperty(p));
        }
        System.out.println(ModuleLayer.boot().modules().stream().map(Module::getName).filter(n -> !n.startsWith("jdk.")).sorted().collect(Collectors.joining(" ")));
        System.out.println(ModuleLayer.boot().findModule("java.sql").isPresent());
        System.out.println(Main.class.getProtectionDomain().getCodeSource().getLocation().getProtocol());
    }
}
