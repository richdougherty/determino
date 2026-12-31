import java.io.*;
import java.net.*;
import java.nio.file.*;
import org.eclipse.jdt.internal.compiler.batch.Main;

/** Eclipse's compiler: a file with an error, a file without, and what it made is run. */
public class Ecj {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("ecj");
        Files.writeString(d.resolve("Good.java"), "import java.util.*;\npublic class Good { record P(int x) { } public static String run() { var l = new ArrayList<P>(); for (int i = 0; i < 3; i++) l.add(new P(i)); return l.stream().mapToInt(P::x).sum() + \" \" + l; } }\n");
        Files.writeString(d.resolve("Bad.java"), "class Bad { int f() { return \"x\"; } }\n");
        for (String f : new String[] {"Good", "Bad"}) {
            StringWriter out = new StringWriter(), err = new StringWriter();
            boolean ok = new Main(new PrintWriter(out), new PrintWriter(err), false, null, null).compile(new String[] {"-21", "-proc:none", "-d", d.resolve("out").toString(), d.resolve(f + ".java").toString()});
            System.out.println(ok + " " + err.toString().lines().filter(l -> l.contains("mismatch")).findFirst().orElse(""));
        }
        try (URLClassLoader l = new URLClassLoader(new URL[] {d.resolve("out").toUri().toURL()})) { System.out.println(l.loadClass("Good").getMethod("run").invoke(null)); }
    }
}
