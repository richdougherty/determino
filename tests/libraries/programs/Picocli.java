import java.io.*;
import java.util.*;
import java.util.concurrent.Callable;
import picocli.*;
import picocli.CommandLine.*;

@Command(name = "tool", mixinStandardHelpOptions = true, version = "1.0", description = "Does it.", subcommands = Picocli.Sub.class)
public class Picocli implements Callable<Integer> {
    @Option(names = {"-n", "--number"}, description = "How many", defaultValue = "3") int n;
    @Parameters(arity = "0..*") List<File> files = List.of();
    @Override public Integer call() { System.out.println(n + " " + files); return 4; }

    @Command(name = "sub") static class Sub implements Runnable {
        @Option(names = "-m", split = ",") Map<String, Integer> m;
        @Override public void run() { System.out.println(new TreeMap<>(m)); }
    }

    public static void main(String[] a) {
        CommandLine c = new CommandLine(new Picocli()).setErr(new PrintWriter(System.out, true)).setColorScheme(Help.defaultColorScheme(Help.Ansi.OFF)).setUsageHelpWidth(80);
        for (String line : new String[] {"-n 5 a b", "", "sub -m a=1,b=2", "--help", "-n x", "--version"}) System.out.println("= " + c.execute(line.isEmpty() ? new String[0] : line.split(" ")));
    }
}
