import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.OptionalDouble;

/** An agent is told of the JDK's own classes as they load, and changes some. */
public class OfTheJdks {
    /** Turns one word into another of the same length, wherever it is in the class file. */
    record Turns(String how, String from, String to) implements ClassFileTransformer {
        @Override
        public byte[] transform(Module m, ClassLoader l, String n, Class<?> c, ProtectionDomain d, byte[] b) {
            if (!n.startsWith("java/util/OptionalD") && !n.startsWith("java/util/JumboEnumS") && !n.startsWith("java/sql/SQLR")
                    && !n.startsWith("java/util/concurrent/ConcurrentLinkedD") && !n.equals("Kept")) {
                return null;
            }
            // What it loads here itself, it isn't told of.
            new java.util.concurrent.ConcurrentLinkedDeque<>().add(n);
            System.out.println("  " + how + ": " + n + " of " + (m.isNamed() ? m : "an unnamed module") + ", loader " + (l == null ? null : l.getClass().getSimpleName())
                + (c == null ? "" : ", there already") + (l == null && d == null ? ", no domain" : ""));
            String all = new String(b, StandardCharsets.ISO_8859_1);
            return all.contains(from) ? all.replace(from, to).getBytes(StandardCharsets.ISO_8859_1) : null;
        }
    }

    enum Many {
        A00, A01, A02, A03, A04, A05, A06, A07, A08, A09, A10, A11, A12, A13, A14, A15, A16, A17, A18, A19, A20, A21, A22, A23,
        A24, A25, A26, A27, A28, A29, A30, A31, A32, A33, A34, A35, A36, A37, A38, A39, A40, A41, A42, A43, A44, A45, A46, A47,
        A48, A49, A50, A51, A52, A53, A54, A55, A56, A57, A58, A59, A60, A61, A62, A63, A64
    }

    public static void main(String[] args) throws Exception {
        Instrumentation in = Teller.in;
        in.addTransformer(new Turns("again", "nothin", "NOTHIN"), true);
        in.addTransformer(new Turns("once", ".empty", "nothin"));
        System.out.println(OptionalDouble.empty());
        in.retransformClasses(OptionalDouble.class);
        System.out.println(OptionalDouble.empty());
        System.out.println(java.util.EnumSet.allOf(Many.class).size());
        System.out.println(Class.forName("java.sql.SQLRecoverableException").getSuperclass());
        System.out.println(new java.util.concurrent.ConcurrentLinkedDeque<>().size());
        // Its name is a text that no class file has.
        System.out.println(new ClassLoader() {
            Class<?> kept() throws java.io.IOException {
                byte[] b = OfTheJdks.class.getResourceAsStream("Kept.class").readAllBytes();
                return defineClass(new StringBuilder("tpeK").reverse().toString(), b, 0, b.length);
            }
        }.kept().getName());
    }
}
