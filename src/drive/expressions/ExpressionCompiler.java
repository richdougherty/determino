import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.internal.compiler.ClassFile;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.IErrorHandlingPolicy;
import org.eclipse.jdt.internal.compiler.IProblemFactory;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.LookupEnvironment;
import org.eclipse.jdt.internal.compiler.lookup.ModuleBinding;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

/**
 * The Eclipse compiler for Java, for expressions. It is told what to compile on standard input and answers on standard output,
 * one line at a time, and asks there for each class that it needs. So it is the same on any JVM: an emulated one, or a real one.
 *
 * <pre>
 * in   compile KIND VIEW VERSION NAME AROUND SOURCE
 *                                               which classes it is about, Java's version, the unit's name, the classes that
 *                                               depend on the place with commas between, its text in base64
 * out  class NAME                              wants a class file
 * in   HOW BASE64, or HOW -                    HOW: * for all views of this kind, = for this view, ! for this job
 * out  package NAME                            is there such a package?
 * in   HOW + or HOW -
 * out  error MESSAGE                           in base64, any number
 * out  file NAME BASE64                        a class file that it made, any number
 * out  done
 * in   forget KIND VIEW                        nothing more is to be compiled for it
 * </pre>
 *
 * What it was told for more than a job it doesn't ask again, but of the classes of AROUND and those within them, which differ
 * from job to job.
 */
public final class ExpressionCompiler implements INameEnvironment, ICompilerRequestor, IErrorHandlingPolicy {
    private static final BufferedReader IN = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.ISO_8859_1));
    /** What was said for all views of a kind, for a view, and for this job. */
    private static final Map<String, Known> KINDS = new HashMap<>();
    private static final Map<String, Known> VIEWS = new HashMap<>();

    private record Known(Map<String, NameEnvironmentAnswer> classes, Map<String, Boolean> packages) {
        Known() {
            this(new HashMap<>(), new HashMap<>());
        }
    }

    private final Known[] known;
    /** The class that is being compiled, which nobody else has. */
    private String own;

    private String[] around;

    /** The messages are read once there is one to give: that takes longer than to compile an expression. */
    private static final class Messages implements IProblemFactory {
        private DefaultProblemFactory all;

        private DefaultProblemFactory all() {
            if (all == null) {
                all = new DefaultProblemFactory(Locale.ENGLISH);
            }
            return all;
        }

        @Override
        public CategorizedProblem createProblem(char[] file, int id, String[] of, String[] in, int severity, int from, int to, int line, int column) {
            return all().createProblem(file, id, of, in, severity, from, to, line, column);
        }

        @Override
        public CategorizedProblem createProblem(
                char[] file, int id, String[] of, int more, String[] in, int severity, int from, int to, int line, int column) {
            return all().createProblem(file, id, of, more, in, severity, from, to, line, column);
        }

        @Override
        public Locale getLocale() {
            return Locale.ENGLISH;
        }

        @Override
        public String getLocalizedMessage(int id, String[] of) {
            return all().getLocalizedMessage(id, of);
        }

        @Override
        public String getLocalizedMessage(int id, int more, String[] of) {
            return all().getLocalizedMessage(id, more, of);
        }
    }

    private record Unit(String name, char[] text) implements ICompilationUnit {
        @Override
        public char[] getContents() {
            return text;
        }

        @Override
        public char[] getFileName() {
            return (name + ".java").toCharArray();
        }

        @Override
        public char[] getMainTypeName() {
            return name.substring(name.lastIndexOf('/') + 1).toCharArray();
        }

        @Override
        public char[][] getPackageName() {
            return null;
        }

        @Override
        public ModuleBinding module(LookupEnvironment of) {
            return of.UnNamedModule;
        }
    }

    private ExpressionCompiler(Known... known) {
        this.known = known;
    }

    public static void main(String[] args) throws IOException {
        for (String line; (line = IN.readLine()) != null; ) {
            String[] job = line.split(" ");
            String view = job[1] + " " + job[2];
            if (job[0].equals("forget")) {
                VIEWS.remove(view);
                continue;
            }
            Known ofKind = KINDS.computeIfAbsent(job[1], k -> new Known());
            Known ofView = VIEWS.computeIfAbsent(view, v -> new Known());
            new ExpressionCompiler(ofKind, ofView, new Known()).compile(job[3], job[4], job[5], text(job[6]));
            say("done");
        }
    }

    private void compile(String version, String name, String around, String source) {
        this.around = around.split(",");
        Map<String, String> set = new HashMap<>();
        set.put(CompilerOptions.OPTION_Source, version);
        set.put(CompilerOptions.OPTION_Compliance, version);
        set.put(CompilerOptions.OPTION_TargetPlatform, version);
        set.put(CompilerOptions.OPTION_LocalVariableAttribute, CompilerOptions.GENERATE);
        set.put(CompilerOptions.OPTION_PreserveUnusedLocal, CompilerOptions.PRESERVE);
        Compiler c = new Compiler(this, this, new CompilerOptions(set), this, new Messages());
        // Threads of its own would only make the order of what it asks depend on more.
        c.useSingleThread = true;
        own = name;
        c.compile(new ICompilationUnit[] {new Unit(name, source.toCharArray())});
    }

    private static void say(String line) {
        System.out.print(line + "\n");
        System.out.flush();
    }

    private static String asks(String line) {
        say(line);
        try {
            return IN.readLine();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String text(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** Where an answer of this kind is kept. */
    private Known kept(String answer) {
        return known["*=!".indexOf(answer.charAt(0))];
    }

    private NameEnvironmentAnswer find(String name) {
        if (name.equals(own)) {
            return null;
        }
        boolean isAround = Arrays.stream(around).anyMatch(a -> name.equals(a) || name.startsWith(a + "$"));
        for (Known k : isAround ? new Known[] {known[2]} : known) {
            if (k.classes.containsKey(name)) {
                return k.classes.get(name);
            }
        }
        String found = asks("class " + name);
        NameEnvironmentAnswer answer = null;
        if (!found.endsWith("-")) {
            try {
                byte[] bytes = Base64.getDecoder().decode(found.substring(2));
                answer = new NameEnvironmentAnswer(new ClassFileReader(bytes, (name + ".class").toCharArray()), null);
            } catch (ClassFormatException e) {
                throw new IllegalStateException(name + ": " + e, e);
            }
        }
        kept(found).classes.put(name, answer);
        return answer;
    }

    private static String joined(char[][] parts, char[] last) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; parts != null && i < parts.length; i++) {
            s.append(parts[i]).append('/');
        }
        return s.append(last).toString();
    }

    @Override
    public NameEnvironmentAnswer findType(char[][] name) {
        return find(joined(java.util.Arrays.copyOf(name, name.length - 1), name[name.length - 1]));
    }

    @Override
    public NameEnvironmentAnswer findType(char[] name, char[][] of) {
        return find(joined(of, name));
    }

    @Override
    public boolean isPackage(char[][] of, char[] name) {
        String whole = joined(of, name);
        for (Known k : known) {
            Boolean is = k.packages.get(whole);
            if (is != null) {
                return is;
            }
        }
        String found = asks("package " + whole);
        kept(found).packages.put(whole, found.endsWith("+"));
        return found.endsWith("+");
    }

    @Override
    public void cleanup() {}

    @Override
    public boolean proceedOnErrors() {
        return false;
    }

    @Override
    public boolean stopOnFirstError() {
        return false;
    }

    @Override
    public boolean ignoreAllErrors() {
        return false;
    }

    @Override
    public void acceptResult(CompilationResult result) {
        if (result.hasErrors()) {
            for (CategorizedProblem p : result.getErrors()) {
                say("error " + base64(p.getMessage().getBytes(StandardCharsets.UTF_8)));
            }
            return;
        }
        for (ClassFile c : result.getClassFiles()) {
            say("file " + new String(c.fileName()) + " " + base64(c.getBytes()));
        }
    }
}
