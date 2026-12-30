import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/** Its own agent. From JDK 25 on, hidden classes of the JDK's put texts together. The first loads the class above them, of which an agent is told. */
public class Hidden {
    public static void premain(String options, Instrumentation in) {
        in.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] bytes) {
                if (name != null && name.startsWith("java/lang/StringConcatHelper$")) {
                    System.out.println(name);
                }
                return null;
            }
        });
    }

    public static void main(String[] args) {
        System.out.println(args.length + " arguments, " + System.lineSeparator().length() + " more");
    }
}
