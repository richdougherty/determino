import java.util.List;
import java.util.stream.Collectors;

/** A program on the class path that uses modules on the module path, with options that say which modules there are. */
public class Uses {
    static void finds(String name) {
        try {
            Class<?> c = Class.forName(name);
            System.out.println(c + " of " + c.getModule() + " by " + c.getClassLoader().getName());
        } catch (ClassNotFoundException e) {
            System.out.println("no " + e.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        finds("lib.Greets");
        finds("lib.hidden.Greeter");
        finds("lib.Added");
        Module of = Uses.class.getModule();
        System.out.println(of.getName());
        var layer = ModuleLayer.boot().modules().stream().map(Module::getName);
        System.out.println(layer.filter(n -> !n.startsWith("jdk.")).sorted().collect(Collectors.joining(" ")));
        for (String p : List.of("limitmods", "upgrade.path", "patch.0", "addmods.0")) {
            System.out.println(p + "=" + System.getProperty("jdk.module." + p));
        }
        // Others, whose files are in this directory.
        if (args.length > 0) {
            String java = ProcessHandle.current().info().command().get();
            for (String[] o : new String[][] {{"--limit-modules", "java.logging"}, {"--limit-modules=lib", "-p", args[0], "--add-modules", "lib"}, {}}) {
                var words = new java.util.ArrayList<>(List.of(java, "-cp", args[0]));
                words.addAll(List.of(o));
                words.add("Uses");
                var p = new ProcessBuilder(words).redirectErrorStream(true).start();
                System.out.print("another: " + new String(p.getInputStream().readAllBytes()));
            }
        }
    }
}
