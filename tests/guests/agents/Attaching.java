import com.sun.tools.attach.AgentInitializationException;
import com.sun.tools.attach.VirtualMachine;
import java.nio.file.Path;

/** A program that gives itself an agent, and has another JVM give it one. */
public class Attaching {
    static class Said {
        static String say() {
            return "plain words";
        }
    }

    /** What the other JVM runs. */
    static class Attacher {
        public static void main(String[] args) throws Exception {
            attach(args[0], args[1], "from outside");
        }
    }

    static void attach(String to, String jar, String options) throws Exception {
        VirtualMachine v = VirtualMachine.attach(to);
        try {
            v.loadAgent(jar, options);
        } catch (AgentInitializationException e) {
            System.out.println(e.getMessage() + " " + e.returnValue());
        }
        v.detach();
    }

    static String said() {
        return Said.say();
    }

    static Class<?> teller() throws Exception {
        return Class.forName("Teller");
    }

    static java.lang.instrument.Instrumentation in() throws Exception {
        var field = teller().getDeclaredField("in");
        field.setAccessible(true);
        return (java.lang.instrument.Instrumentation) field.get(null);
    }

    public static void main(String[] args) throws Exception {
        String me = "" + ProcessHandle.current().pid();
        String jar = Path.of(args[0]).toString();
        try {
            teller();
        } catch (ClassNotFoundException e) {
            System.out.println("no agent yet");
        }
        System.out.println(said());
        attach(me, jar, "from inside");
        in().addTransformer(new java.lang.instrument.ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader l, String n, Class<?> c, java.security.ProtectionDomain d, byte[] b) {
                if (!"Attaching$Said".equals(n)) {
                    return null;
                }
                String text = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).replace("plain words", "other words");
                return text.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            }
        }, true);
        in().retransformClasses(Said.class, Object.class);
        System.out.println(said());
        attach(me, jar, "throw");
        System.out.flush();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process other = new ProcessBuilder(java, "-Xshare:off", "-cp", System.getProperty("java.class.path"), "Attaching$Attacher", me, jar).inheritIO().start();
        System.out.println("the other ended with " + other.waitFor());
    }
}
