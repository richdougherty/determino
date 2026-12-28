import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/** An agent that tells of each of the program's classes, and writes "Plain" where one says "plain". */
public class Teller {
    static Instrumentation in;

    public static void premain(String options, Instrumentation i) {
        begins("premain", options, i);
    }

    public static void agentmain(String options, Instrumentation i) {
        begins("agentmain", options, i);
    }

    private static void begins(String how, String options, Instrumentation i) {
        in = i;
        System.out.println(how + " " + options + " in " + Thread.currentThread().getName() + ", loader "
            + Teller.class.getClassLoader().getClass().getSimpleName());
        System.out.println("retransform " + i.isRetransformClassesSupported() + ", redefine " + i.isRedefineClassesSupported()
            + ", prefix " + i.isNativeMethodPrefixSupported());
        if ("throw".equals(options)) {
            throw new IllegalStateException("from " + how);
        }
        i.addTransformer(new Telling("again"), true);
        i.addTransformer(new Telling("once"), false);
    }

    record Telling(String name) implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader l, String n, Class<?> c, ProtectionDomain d, byte[] b) {
            if (n == null || !n.startsWith("Changing")) {
                return null;
            }
            System.out.println("  " + name + ": " + n + (c != null ? ", there already" : "") + (d == null ? ", no domain" : "")
                + " in " + Thread.currentThread().getName());
            if (n.endsWith("Wrong")) {
                throw new RuntimeException("nobody sees this");
            }
            byte[] out = b.clone();
            boolean found = false;
            byte[] word = (name.equals("again") ? "plain" : "words").getBytes();
            for (int k = 0; k + word.length < out.length; k++) {
                if (java.util.Arrays.equals(out, k, k + word.length, word, 0, word.length)) {
                    out[k] -= 32;
                    found = true;
                }
            }
            return found ? out : null;
        }
    }
}
